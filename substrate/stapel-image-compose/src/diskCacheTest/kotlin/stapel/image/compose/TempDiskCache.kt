package stapel.image.compose

import coil3.disk.DiskCache
import okio.FileSystem
import kotlin.random.Random

/** A disk cache in a directory of its own, deleted after [block]: no test reads what another stored. */
internal suspend fun <T> withTempDiskCache(block: suspend (DiskCache) -> T): T {
    val dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "stapel-image-cache-${Random.nextLong().toULong()}"
    val cache = DiskCache.Builder().directory(dir).maxSizeBytes(1_000_000).build()
    return try {
        block(cache)
    } finally {
        cache.shutdown()
        FileSystem.SYSTEM.deleteRecursively(dir)
    }
}
