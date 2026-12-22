package stapel.push.di

import kotlinx.coroutines.CoroutineScope
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.config.StapelEnvironment
import stapel.di.StapelQualifiers
import stapel.permissions.SystemPermissions
import stapel.push.PushController
import stapel.push.PushDependencies
import stapel.push.PushDeviceRegistry
import stapel.push.PushOfferStore
import stapel.push.PushOffers
import stapel.push.PushOpenListener
import stapel.push.PushOptions
import stapel.push.PushProvider
import stapel.push.PushRationale
import stapel.push.PushStore
import stapel.push.platformPushOfferStore
import stapel.push.platformPushStore
import stapel.push.runsInBrowser
import stapel.pwa.StapelPwa
import stapel.pwa.platformPwa
import stapel.push.withPermissions
import stapel.runtime.AppLifecycle
import stapel.runtime.IdGenerator
import stapel.runtime.LocaleProvider
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.StapelLogger
import stapel.runtime.TimeZoneProvider
import stapel.session.InstallationIdentity
import stapel.session.SessionManager
import stapel.session.platformInstallationIdentity
import kotlin.time.Clock

/**
 * Binds [PushController] (created at start, so registration follows the session from the first
 * frame), the platform [PushStore], and [PushOffers] (the install-then-push flow `StapelPushOfferHost`
 * draws; the page's `StapelPwa` when one is bound, else `platformPwa()`).
 *
 * Reads from the graph: the [PushProvider]s (a provider artifact's module binds one; none = push
 * reports unsupported), [PushDeviceRegistry] (the notifications brick's adapter), [PushRationale],
 * every [PushOpenListener], [SessionManager], [InstallationIdentity] (the auth brick's, so the
 * registry sees the same `device_id` as sign-in; a push-only one when absent), and the runtime. When a
 * `SystemPermissions` is bound (`permissionsModule()`), the provider's notification permission is the
 * permissions layer's ([withPermissions]). The device report reads [TimeZoneProvider] and [LocaleProvider]
 * (`runtimeModule()`), and the app version from [PushOptions.appVersion] or, when that is null, the bound
 * `StapelEnvironment`'s client info (`<appVersion> (<build>)`).
 * Two transactional providers are a wiring error, reported when the graph starts.
 */
public fun pushModule(options: PushOptions = PushOptions()): Module = module {
    single<PushStore> { platformPushStore(get<PlatformContext>(), get<StapelDispatchers>()) }
    single<PushOfferStore> { platformPushOfferStore(get<PlatformContext>(), get<StapelDispatchers>()) }
    single<PushOffers> {
        PushOffers(
            controller = get<PushController>(),
            pwa = getOrNull<StapelPwa>() ?: platformPwa(),
            sessions = get<SessionManager>(),
            store = get<PushOfferStore>(),
            clock = get<Clock>(),
            scope = get<CoroutineScope>(StapelQualifiers.AppScope),
            web = runsInBrowser,
            rationaleBound = getOrNull<PushRationale>() != null,
        )
    }
    single<PushController>(createdAtStart = true) {
        val providers = getAll<PushProvider>()
        val transactional = providers.filter { it.transactional }
        check(transactional.size <= 1) {
            "pushModule: more than one transactional push provider (${transactional.joinToString { it.id }}); install one"
        }
        val permissions = getOrNull<SystemPermissions>()
        val provider = transactional.singleOrNull() ?: providers.firstOrNull()
        PushController(
            PushDependencies(
                provider = if (permissions != null) provider?.withPermissions(permissions) else provider,
                registry = getOrNull<PushDeviceRegistry>(),
                sessions = get<SessionManager>(),
                identity = getOrNull<InstallationIdentity>() ?: platformInstallationIdentity(
                    get<PlatformContext>(), get<StapelDispatchers>(), get<IdGenerator>(), namespace = "stapel.push",
                ),
                store = get<PushStore>(),
                scope = get<CoroutineScope>(StapelQualifiers.AppScope),
                lifecycle = getOrNull<AppLifecycle>(),
                rationale = getOrNull<PushRationale>(),
                openListeners = getAll<PushOpenListener>(),
                logger = get<StapelLogger>(),
                timeZone = getOrNull<TimeZoneProvider>(),
                locale = getOrNull<LocaleProvider>(),
                clock = get<Clock>(),
            ),
            options.withAppVersion(getOrNull<StapelEnvironment>()?.client?.let { "${it.appVersion} (${it.build})" }),
        )
    }
}

private fun PushOptions.withAppVersion(fallback: String?): PushOptions =
    if (appVersion != null || fallback == null) {
        this
    } else {
        PushOptions(ask, foreground, routing, fallback, retryBackoff, foregroundRefresh)
    }
