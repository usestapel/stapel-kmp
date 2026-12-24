package stapel.image.compose.di

import coil3.ImageLoader
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.dsl.onClose
import stapel.config.StapelEnvironment
import stapel.image.compose.CoilStapelImages
import stapel.image.compose.ImageAuth
import stapel.image.compose.appDiskCache
import stapel.image.compose.clearCachesOnSessionEnd
import stapel.image.compose.coilContext
import stapel.image.compose.stapelImageLoader
import stapel.network.di.NetworkQualifiers
import stapel.network.di.apiOrigins
import stapel.runtime.PlatformContext
import stapel.session.SessionManager
import stapel.ui.StapelImages

/**
 * The app's image loader as Koin bindings, so an app installs one module and wires no HTTP client:
 * `stapelApp { modules(stapelImagesModule()) }`, and `StapelAppContent` draws the app's pictures through it.
 *
 * Binds one [ImageLoader] over `networkModule()`'s picture client (`NetworkQualifiers.Images`: the app's
 * certificate pins, no session) and [StapelImages] over that loader. With sessions the bearer goes to the
 * environment's own origins only ([ImageAuth] over `apiOrigins`) and the caches are cleared on every session end;
 * without sessions no request carries a token. Needs `runtimeModule()` and `networkModule()`.
 *
 * @param mediaModule the environment module whose endpoint host-relative picture URLs are resolved against; the
 *   default endpoint when the environment names none for it.
 * @param configure further Coil settings, applied last: a `diskCache` here replaces the module's (on desktop a
 *   temp directory named by the environment's `client.appId`).
 */
public fun stapelImagesModule(
    mediaModule: String = "cdn",
    configure: ImageLoader.Builder.() -> Unit = {},
): Module = module {
    single<ImageLoader> {
        val environment = get<StapelEnvironment>()
        val sessions = getOrNull<SessionManager>()
        val media = if (mediaModule in environment.modules) environment.endpoint(mediaModule) else environment.defaultEndpoint
        stapelImageLoader(
            context = coilContext(get<PlatformContext>()),
            httpClient = get(NetworkQualifiers.Images),
            auth = sessions?.let { ImageAuth(it.authenticator, apiOrigins(environment)) },
            baseUrl = media?.baseUrl,
        ) {
            appDiskCache(environment.client.appId)
            configure()
        }.also { loader -> sessions?.let { loader.clearCachesOnSessionEnd(it) } }
    } onClose { it?.shutdown() }
    single<StapelImages> { CoilStapelImages(get()) }
}
