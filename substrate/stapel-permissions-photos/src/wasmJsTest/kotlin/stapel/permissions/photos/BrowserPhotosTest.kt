package stapel.permissions.photos

import kotlinx.coroutines.test.runTest
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.UnsupportedReason
import stapel.permissions.platform.platformPermissions
import stapel.runtime.PlatformContext
import kotlin.test.Test
import kotlin.test.assertEquals

/** A page reads photos through a file picker and saves through a download: no permission either way. */
class BrowserPhotosTest {
    private val platform = platformPermissions(PlatformContext())
    private val notNeeded = PermissionStatus.Unsupported(UnsupportedReason.NotNeeded)

    @Test
    fun readingAndAddingNeedNoPermission() = runTest {
        for (kind in listOf(PermissionKind.PhotosRead, PermissionKind.PhotosAdd)) {
            assertEquals(notNeeded, platform.status(kind, null))
            assertEquals(PermissionRequestResult(notNeeded, prompted = false), platform.request(kind, null))
        }
    }
}
