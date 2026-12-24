package stapel.image.compose

import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.Fetcher
import stapel.runtime.application

// No blob: URLs outside a page: pickers answer file:// and content:// previews, which Coil reads itself.
internal actual fun platformFetchers(): List<Fetcher.Factory<Uri>> = emptyList()

internal actual fun coilContext(platform: stapel.runtime.PlatformContext): coil3.PlatformContext = platform.application

// The default directory is inside the app's own cache directory.
internal actual fun ImageLoader.Builder.appDiskCache(appId: String) {}
