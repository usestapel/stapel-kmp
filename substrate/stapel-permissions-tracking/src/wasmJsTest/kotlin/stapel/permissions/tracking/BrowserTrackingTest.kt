package stapel.permissions.tracking

import kotlinx.coroutines.test.runTest
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.UnsupportedReason
import stapel.permissions.platform.platformPermissions
import stapel.runtime.PlatformContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** In a browser the kind has no counterpart: it says so as data, never asks, never opens settings. */
class BrowserTrackingTest {
    private val platform = platformPermissions(PlatformContext())
    private val none = PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission)

    @Test
    fun theKindAnswersUnsupportedWithoutAPrompt() = runTest {
        assertEquals(none, platform.status(PermissionKind.Tracking, null))
        assertEquals(PermissionRequestResult(none, prompted = false), platform.request(PermissionKind.Tracking, null))
        assertFalse(platform.openSettings(PermissionKind.Tracking))
    }
}
