@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.gdpr.di

import org.koin.core.module.Module
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import stapel.config.StapelEnvironment
import stapel.di.StapelQualifiers
import stapel.di.requiresSession
import stapel.gdpr.AccountClosure
import stapel.gdpr.ClosureOptions
import stapel.gdpr.api.GdprApi
import stapel.gdpr.api.GdprApiClient
import stapel.gdpr.internal.ClosureEngine
import stapel.gdpr.internal.ClosurePlace
import stapel.gdpr.internal.ClosureRecords
import stapel.gdpr.internal.ClosureWire
import stapel.gdpr.presentation.CloseAccountPresenter
import stapel.gdpr.presentation.SignInClosurePresenter
import stapel.mvi.PresenterContext
import stapel.network.crossOriginPage
import stapel.network.inBrowserPage
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.session.SessionManager
import stapel.session.SignInIdentifiers
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.session.vault.TokenVaultConfig
import stapel.session.vault.platformTokenVault
import stapel.wire.ApiTransport

/** Qualifiers of [gdprModule]. */
public object GdprQualifiers {
    /** The [TokenVault] that keeps the closures asked for on this device: the platform's secure storage, apart from the session's. */
    public val ClosureVault: Qualifier = named("stapel.gdpr.closureVault")
}

/**
 * The gdpr library's Koin module: [GdprApi], [AccountClosure] (started with the app) and its presenters (factories
 * taking a [PresenterContext]). An app without it closes no accounts.
 *
 * Needs `runtimeModule()`, `networkModule()`, `sessionModule()`, and [SignInIdentifiers] from the module that owns
 * sign-in: without it a closure asked for here is recognised only until the app is closed, not at a later sign-in.
 *
 * @param options how this app closes accounts.
 * @param vault the name of the storage and, on iOS, its Keychain group.
 */
public fun gdprModule(options: ClosureOptions = ClosureOptions(), vault: TokenVaultConfig = TokenVaultConfig(namespace = "stapel.gdpr.closure")): Module = module {
    single<GdprApi> { GdprApiClient(get<ApiTransport>()) }
    requiresSession("stapel-gdpr")
    // A browser has no storage that scripts cannot read: there the token lives as long as the page.
    single<TokenVault>(GdprQualifiers.ClosureVault) { if (inBrowserPage) InMemoryTokenVault() else platformTokenVault(get(), get(), vault) }
    single<AccountClosure>(createdAtStart = true) {
        val environment = get<StapelEnvironment>()
        val logger = getOrNull<StapelLogger>() ?: NoopLogger
        val withToken = listOf(options.addresses.cancel, options.addresses.status)
        ClosureEngine(
            api = get(),
            wire = ClosureWire(get<ApiTransport>(), options.addresses),
            records = ClosureRecords(get(GdprQualifiers.ClosureVault), logger),
            options = options,
            sessions = get<SessionManager>(),
            identifiers = getOrNull<SignInIdentifiers>(),
            place = ClosurePlace(inBrowserPage, crossOrigin = withToken.any { crossOriginPage(environment.url(it.module, it.path)) }),
            scope = get(StapelQualifiers.AppScope),
            clock = get(),
            logger = logger,
        )
    }
    factory { (ctx: PresenterContext) -> CloseAccountPresenter(get(), ctx) }
    factory { (ctx: PresenterContext) -> SignInClosurePresenter(get(), ctx) }
}
