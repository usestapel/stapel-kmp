package stapel.cache.room

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertTrue

class IosBackupTest {
    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun theCacheIsInNoBackup() {
        RoomCacheStoreFactory(RoomCacheOptions(EmptyCoroutineContext))
        val root = NSURL.fileURLWithPath("${NSHomeDirectory()}/Library/Application Support/stapel-cache")
        val marks = root.resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)
        assertTrue(marks?.get(NSURLIsExcludedFromBackupKey) == true, "the directory is in the device backup: $marks")
    }
}
