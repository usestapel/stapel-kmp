package stapel.session.di

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.core.module.Module
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import stapel.config.StapelEnvironment
import stapel.di.GraphCheck
import stapel.di.SessionScopeHandle
import stapel.di.StapelQualifiers
import stapel.di.bindSessionScope
import stapel.di.contribute
import stapel.network.RequestAuthenticator
import stapel.network.SessionMode
import stapel.network.SessionSupport
import stapel.runtime.AppLifecycle
import stapel.runtime.Connectivity
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.IdGenerator
import stapel.runtime.NoopLogger
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.StapelLogger
import stapel.runtime.StapelTelemetry
import stapel.runtime.randomIdGenerator
import stapel.runtime.warn
import stapel.session.LogoutHook
import stapel.session.OtherTabs
import stapel.session.OwedSignOutVaults
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionHint
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenRefresher
import stapel.session.inBrowser
import stapel.session.moveEarlierInstallationIds
import stapel.session.platformSessionHint
import stapel.session.platformOtherTabs
import stapel.session.platformOwedSignOutVaults
import stapel.session.platformSignOutMarks
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.PlatformVault
import stapel.session.vault.TokenVault
import stapel.session.vault.TokenVaultConfig
import stapel.session.vault.platformTokenVault
import stapel.wire.ActiveAccount
import stapel.wire.CallAccount
import kotlin.time.Clock

/** Qualifiers of [sessionModule]. */
public object SessionQualifiers {
    /**
     * An app that kept a token pair in the browser before it lived on cookies binds that [TokenVault] here; the
     * first cookie start reads and empties it ([SessionDependencies.legacyVault]).
     */
    public val LegacyVault: Qualifier = named("stapel.session.legacyVault")

    /** A [DeviceOnlyStore] of the app's own for [SessionDependencies.signOutMarks]; without one [platformSignOutMarks]. */
    public val SignOutMarks: Qualifier = named("stapel.session.signOutMarks")

    /**
     * An [OwedSignOutVaults] of the app's own for [SessionDependencies.owedSignOuts]. An app that binds its own [TokenVault] binds this
     * too: the platform's storage is not used beside a vault that was chosen instead of it, and a sign-out made offline is
     * then repeated only while the process runs.
     */
    public val OwedSignOuts: Qualifier = named("stapel.session.owedSignOuts")

    /** An [OtherTabs] for [SessionDependencies.otherTabs] instead of [platformOtherTabs]; [OtherTabs.None] switches it off. */
    public val OtherTabs: Qualifier = named("stapel.session.otherTabs")
}

/**
 * In a browser the default is cookies; bearer only by explicit choice ([SessionConfig.mode] + a [TokenVault] of your own).
 *
 * Binds the graph's [SessionMode] ([SessionConfig.mode], else the platform's: [SessionMode.HttpOnlyCookies]
 * in a browser, whatever the environment says and without one, and for a `ClientPlatform.Web` environment;
 * [SessionMode.BearerTokens] elsewhere; `networkModule()` builds the
 * transport for it), the platform [SessionHint], [SessionManager] (with every contributed [LogoutHook] registered), the [RequestAuthenticator]
 * that turns bearer auth on in `networkModule()` (declared as [SessionSupport.Sessions]), the [ActiveAccount], the platform
 * [TokenVault] and the Koin [SessionScopeHandle] (a session scope per generation, closed when the
 * session ends). Sign-outs are marked in [platformSignOutMarks], or in the store bound as [SessionQualifiers.SignOutMarks]; those the server
 * has not heard of are kept in [platformOwedSignOutVaults] beside the platform's vault, or in [SessionQualifiers.OwedSignOuts].
 * At start it takes the installation id an earlier build left in iOS's `NSUserDefaults` out of device backups. Needs `runtimeModule()` and a [TokenRefresher] binding (the authenticating brick's
 * module provides it); without one, `stapelKoin` fails at start saying so.
 */
public fun sessionModule(config: SessionConfig = SessionConfig(), vault: TokenVaultConfig = TokenVaultConfig()): Module = module {
    single<SessionMode> {
        config.mode
            ?: SessionMode.HttpOnlyCookies.takeIf { inBrowser }
            ?: getOrNull<StapelEnvironment>()?.client?.platform?.let(SessionMode::defaultFor)
            ?: SessionMode.BearerTokens
    }
    single<SessionHint> { platformSessionHint() }
    single<TokenVault> { platformTokenVault(get(), get(), vault) }
    single<SessionManager> {
        SessionManager(
            SessionDependencies(
                vault = get(),
                scope = get<CoroutineScope>(StapelQualifiers.AppScope),
                clock = get<Clock>(),
                connectivity = getOrNull<Connectivity>(),
                logger = getOrNull<StapelLogger>() ?: NoopLogger,
                telemetry = getOrNull<StapelTelemetry>() ?: StapelTelemetry.Noop,
                hint = get(),
                lifecycle = getOrNull<AppLifecycle>(),
                legacyVault = getOrNull<TokenVault>(SessionQualifiers.LegacyVault),
                otherTabs = getOrNull<OtherTabs>(SessionQualifiers.OtherTabs) ?: platformOtherTabs(vault.namespace),
                ids = getOrNull<IdGenerator>() ?: randomIdGenerator(),
                signOutMarks = getOrNull<DeviceOnlyStore>(SessionQualifiers.SignOutMarks) ?: run {
                    val platform = getOrNull<PlatformContext>()
                    val dispatchers = getOrNull<StapelDispatchers>()
                    // Only what outlives the process needs a mark: not a vault in memory, not the cookie jar of a desktop app.
                    val outlives = if (get<SessionMode>() == SessionMode.HttpOnlyCookies) inBrowser else get<TokenVault>() !is InMemoryTokenVault
                    if (outlives && platform != null && dispatchers != null) platformSignOutMarks(platform, dispatchers, vault.namespace) else null
                },
                owedSignOuts = getOrNull<OwedSignOutVaults>(SessionQualifiers.OwedSignOuts) ?: run {
                    val platform = getOrNull<PlatformContext>()
                    val dispatchers = getOrNull<StapelDispatchers>()
                    val kept = get<SessionMode>() == SessionMode.BearerTokens && get<TokenVault>() is PlatformVault
                    if (kept && platform != null && dispatchers != null) platformOwedSignOutVaults(platform, dispatchers, vault) else null
                },
            ),
            refresher = getOrNull<TokenRefresher>() ?: error(NO_REFRESHER),
            config = config.copy(mode = get<SessionMode>()),
        ).also { manager -> getAll<LogoutHook>().forEach { manager.registerLogoutHook(it) } }
    }
    single(createdAtStart = true) {
        InstallationIdMove().also {
            val platform = getOrNull<PlatformContext>()
            val dispatchers = getOrNull<StapelDispatchers>()
            val logger = getOrNull<StapelLogger>() ?: NoopLogger
            if (platform != null && dispatchers != null) {
                get<CoroutineScope>(StapelQualifiers.AppScope).launch { moveInstallationIds(platform, dispatchers, logger) }
            }
        }
    }
    single<RequestAuthenticator> { get<SessionManager>().authenticator }
    single<ActiveAccount> {
        val sessions = get<SessionManager>()
        ActiveAccount {
            when (val now = sessions.state.value) {
                is SessionState.Authenticated -> CallAccount(now.accountId)
                is SessionState.Anonymous -> CallAccount(now.accountId)
                is SessionState.Unauthenticated, SessionState.Initializing, SessionState.Undetermined -> null
            }
        }
    }
    single<SessionSupport> { SessionSupport.Sessions }
    contribute<GraphCheck>("session.refresher") {
        GraphCheck { koin -> if (koin.getOrNull<TokenRefresher>() == null) error(NO_REFRESHER) }
    }
    single<SessionScopeHandle> {
        val generations = get<SessionManager>().state.map { state ->
            when (state) {
                is SessionState.Authenticated -> state.generation
                is SessionState.Anonymous -> state.generation
                is SessionState.Unauthenticated, SessionState.Initializing, SessionState.Undetermined -> null
            }
        }
        getKoin().bindSessionScope(generations, get(StapelQualifiers.AppScope))
    }
}

/** Marks that the move of the installation ids was started. */
private class InstallationIdMove

private suspend fun moveInstallationIds(platform: PlatformContext, dispatchers: StapelDispatchers, logger: StapelLogger) {
    try {
        moveEarlierInstallationIds(platform, dispatchers)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Before the first unlock the store is unreadable: the first deviceId() after it, or the next start, moves the id.
        logger.warn("stapel.session", e) { "installation id not moved yet" }
    }
}

private const val NO_REFRESHER =
    "sessionModule(): no TokenRefresher is bound, so an expired access token could never be renewed. Install the brick that " +
        "owns sign-in (AuthBrick / authModule()), or declare an app without sessions (stapelApp { withoutSessions() } / " +
        "noSessionsModule() instead of sessionModule())."
