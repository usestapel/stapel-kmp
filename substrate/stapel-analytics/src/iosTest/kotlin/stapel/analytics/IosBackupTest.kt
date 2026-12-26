package stapel.analytics

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import kotlin.test.Test
import kotlin.test.assertTrue

class IosBackupTest {
    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun theQueueIsInNoBackup() {
        platformAnalyticsStorage(PlatformContext(), defaultDispatchers())
        val root = NSURL.fileURLWithPath("${NSHomeDirectory()}/Library/Application Support/stapel-analytics")
        val marks = root.resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)
        assertTrue(marks?.get(NSURLIsExcludedFromBackupKey) == true, "the directory is in the device backup: $marks")
    }
}
