package stapel.image.compose

import coil3.ImageLoader
import coil3.Uri
import coil3.disk.DiskCache
import coil3.fetch.Fetcher
import okio.FileSystem
import java.util.concurrent.ConcurrentHashMap

// No blob: URLs outside a page: pickers answer file:// and content:// previews, which Coil reads itself.
internal actual fun platformFetchers(): List<Fetcher.Factory<Uri>> = emptyList()

internal actual fun coilContext(platform: stapel.runtime.PlatformContext): coil3.PlatformContext = coil3.PlatformContext.INSTANCE

// Coil's default is one directory in the machine's temp dir. One instance per directory: two would corrupt it.
private val diskCaches = ConcurrentHashMap<String, DiskCache>()

internal actual fun ImageLoader.Builder.appDiskCache(appId: String) {
    diskCache {
        val name = "coil3_disk_cache-" + appId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        diskCaches.computeIfAbsent(name) { DiskCache.Builder().directory(FileSystem.SYSTEM_TEMPORARY_DIRECTORY / it).build() }
    }
}
