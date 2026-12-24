package stapel.image.compose

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.Uri
import coil3.fetch.Fetcher

/** Fetchers this platform adds for schemes Coil does not read itself (`blob:` in a page). */
internal expect fun platformFetchers(): List<Fetcher.Factory<Uri>>

/** Coil's platform handle for [platform]: the `Application` on Android, a singleton elsewhere. */
internal expect fun coilContext(platform: stapel.runtime.PlatformContext): PlatformContext

/** Gives the loader a disk cache of [appId]'s own where Coil's default directory is shared between apps. */
internal expect fun ImageLoader.Builder.appDiskCache(appId: String)
