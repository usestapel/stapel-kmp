package stapel.network.di

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import org.koin.core.module.Module
import org.koin.core.qualifier.Qualifier
import org.koin.core.scope.Scope
import org.koin.dsl.module
import org.koin.dsl.onClose
import stapel.config.Posture
import stapel.config.StapelEnvironment
import stapel.di.GraphCheck
import stapel.di.SessionRequirement
import stapel.di.StapelQualifiers
import stapel.di.contribute
import stapel.network.CredentialOrigins
import stapel.network.ExpectedAccountServices
import stapel.network.ExpectedAccountSupport
import stapel.network.HttpTransport
import stapel.network.NetworkConfig
import stapel.network.NetworkDependencies
import stapel.network.ActiveWorkspace
import stapel.network.NetworkPlugin
import stapel.network.WorkspaceHeaderPlugin
import stapel.network.RequestAuthenticator
import stapel.network.SessionMode
import stapel.network.SessionSupport
import stapel.network.platformImageClient
import stapel.network.ServiceVersions
import stapel.network.StapelTransport
import stapel.network.VerificationHandler
import stapel.network.platformTransport
import stapel.network.sessionWiringProblem
import stapel.runtime.Connectivity
import stapel.runtime.IdGenerator
import stapel.runtime.LocaleProvider
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.runtime.StapelTelemetry
import stapel.wire.ApiTransport
import kotlin.time.Clock

/** Qualifiers of `stapel-network` bindings. */
public object NetworkQualifiers {
    /** The bare [ApiTransport]: no authenticator, no verification, no plug-ins. What a token refresher uses. */
    public val Bare: Qualifier = StapelQualifiers.module("network.bare")

    /** The picture-loading `io.ktor.client.HttpClient` ([platformImageClient]): the app's pins, no session. */
    public val Images: Qualifier = StapelQualifiers.module("network.images")
}

/**
 * Binds [ApiTransport] (authenticated by the bound [RequestAuthenticator]; picks up a
 * [VerificationHandler] and every contributed [NetworkPlugin] when other modules provide them —
 * adding `captchaModule()` turns captcha on), the bare transport under [NetworkQualifiers.Bare] and the picture
 * client under [NetworkQualifiers.Images] (the same pins; in [SessionMode.HttpOnlyCookies] a browser's pictures
 * of the page's own origin keep the session cookie), and [ExpectedAccountServices], the switch of the expected-account
 * check per service and its state.
 * Needs `runtimeModule()` and a declared [SessionSupport]: `sessionModule()` (bearer auth and refresh)
 * or [noSessionsModule]. The platform transport follows the bound [SessionMode]: in
 * [SessionMode.HttpOnlyCookies] the browser sends the session cookies to every origin [environment] names
 * ([apiOrigins]) and to no other. Without either, `stapelKoin` fails at start naming the libraries that
 * declared a [SessionRequirement] (`requiresSession(...)`).
 */
public fun networkModule(environment: StapelEnvironment, config: NetworkConfig = NetworkConfig()): Module = module {
    single<StapelEnvironment> { environment }
    single<HttpTransport> {
        val mode = getOrNull<SessionMode>() ?: SessionMode.BearerTokens
        platformTransport(
            config.pins,
            if (mode == SessionMode.HttpOnlyCookies) apiOrigins(environment) else CredentialOrigins.None,
            config.connections,
            get<Clock>(),
        )
    } onClose { it?.close() }
    single<HttpClient>(NetworkQualifiers.Images) {
        platformImageClient(config.pins, sameOriginCookies = getOrNull<SessionMode>() == SessionMode.HttpOnlyCookies)
    } onClose { it?.close() }
    single<NetworkDependencies> {
        NetworkDependencies(
            environment = get(),
            clock = get<Clock>(),
            ids = get<IdGenerator>(),
            locale = getOrNull<LocaleProvider>(),
            connectivity = getOrNull<Connectivity>(),
            logger = getOrNull<StapelLogger>() ?: NoopLogger,
            telemetry = getOrNull<StapelTelemetry>() ?: StapelTelemetry.Noop,
        )
    }
    single<ExpectedAccountServices> {
        // Looked up with the first question: an app's own support may be built on the bare transport or the session, and both need this.
        val support = lazy { getOrNull<ExpectedAccountSupport>() ?: ServiceVersions(get()) }
        ExpectedAccountServices(
            config = config.expectedAccount,
            environment = get(),
            support = { service, url -> support.value.checks(service, url) },
            scope = get<CoroutineScope>(StapelQualifiers.AppScope),
            clock = get<Clock>(),
            logger = getOrNull<StapelLogger>() ?: NoopLogger,
        )
    }
    single<ApiTransport> {
        StapelTransport(
            deps = get(),
            config = config,
            authenticator = sessionAuthenticator("networkModule()"),
            verification = getOrNull<VerificationHandler>(),
            plugins = getAll<NetworkPlugin>(),
            transport = get(),
            expectedAccount = get(),
        )
    }
    single<ApiTransport>(NetworkQualifiers.Bare) { StapelTransport(deps = get(), config = config, transport = get(), expectedAccount = get()) }
    contribute<GraphCheck>("network.sessions") {
        GraphCheck { koin ->
            sessionWiringProblem(koin.getOrNull<SessionSupport>(), koin.getAll<SessionRequirement>())?.let { error(it) }
        }
    }
}

/**
 * Declares an app without sessions: [RequestAuthenticator.None] (no request carries a token, nothing
 * refreshes) and [SessionSupport.NoSessions]. A library that declared a [SessionRequirement] then
 * fails the start by name. Never together with `sessionModule()`.
 */
public fun noSessionsModule(): Module = module {
    single<SessionSupport> { SessionSupport.NoSessions }
    single<RequestAuthenticator> { RequestAuthenticator.None }
}

/**
 * The bound [RequestAuthenticator] for [requiredBy] (the module asking, for the message). Fails with
 * the fix spelled out when the graph declares no session wiring — never a silent
 * [RequestAuthenticator.None].
 */
public fun Scope.sessionAuthenticator(requiredBy: String): RequestAuthenticator =
    getOrNull<RequestAuthenticator>() ?: error(
        "$requiredBy: no RequestAuthenticator is bound. Add sessionModule() (stapel-session) for an app with sign-in, " +
            "or noSessionsModule() (stapel-network) to declare an app without sessions.",
    )

/**
 * The origins that receive the session's credentials: the endpoints of [environment], the app's own backend, and
 * nothing else unless named.
 *
 * @param modules limits the set to these modules' endpoints; null = every endpoint, the default one included.
 * @param extraOrigins further origins the app owns (`https://media.example.com`): a media or realtime host the
 *   environment names no module for.
 * @throws IllegalArgumentException for an extra origin that is not one, or is cleartext to a host that is not
 *   local or outside [Posture.Prototype].
 */
public fun apiOrigins(
    environment: StapelEnvironment,
    modules: Set<String>? = null,
    extraOrigins: Set<String> = emptySet(),
): CredentialOrigins {
    val endpoints = modules?.map(environment::endpoint)
        ?: (environment.modules.map(environment::endpoint) + listOfNotNull(environment.defaultEndpoint))
    return CredentialOrigins(endpoints.map { it.origin }.toSet() + extraOrigins, allowCleartext = environment.posture == Posture.Prototype)
}

/**
 * Opt-in: sends the selected workspace on every request as [headerName] (default `X-Workspace-Id`), from the
 * [ActiveWorkspace] the app binds (`single<ActiveWorkspace> { … }`). Needs [networkModule]; a call that sets the
 * header itself keeps its value, and no selection sends no header. The header goes only to the environment's own
 * endpoints ([apiOrigins]) and to [extraOrigins]: a call to any other host never carries it. Without a bound
 * [ActiveWorkspace] the transport fails at first use naming this function.
 */
public fun workspaceHeaderModule(
    @Suppress("StapelCredentialHeader") // the name only; the plugin asks the origins before sending it
    headerName: String = WorkspaceHeaderPlugin.DEFAULT_HEADER,
    extraOrigins: Set<String> = emptySet(),
): Module = module {
    contribute<NetworkPlugin>("workspace") {
        WorkspaceHeaderPlugin(
            getOrNull<ActiveWorkspace>() ?: error("workspaceHeaderModule(): no ActiveWorkspace is bound; add single<ActiveWorkspace> { … }"),
            apiOrigins(get<StapelEnvironment>(), extraOrigins = extraOrigins),
            headerName,
        )
    }
}
