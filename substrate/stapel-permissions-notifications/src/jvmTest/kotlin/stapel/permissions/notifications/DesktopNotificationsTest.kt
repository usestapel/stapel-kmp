package stapel.permissions.notifications

import kotlinx.coroutines.test.runTest
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.UnsupportedReason
import stapel.permissions.platform.platformPermissions
import stapel.runtime.PlatformContext
import kotlin.test.Test
import kotlin.test.assertEquals

/** On the desktop JVM the kind answers without a prompt, through its own handler (no handler list). */
class DesktopNotificationsTest {
    private val platform = platformPermissions(object : PlatformContext {})

    @Test
    fun theKindAnswersWithoutAHandlerList() = runTest {
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), platform.status(PermissionKind.Notifications, null))
        assertEquals(PermissionRequestResult(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), prompted = false), platform.request(PermissionKind.Notifications, null))
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), platform.status(PermissionKind.NotificationsProvisional, null))
        assertEquals(PermissionRequestResult(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), prompted = false), platform.request(PermissionKind.NotificationsProvisional, null))
    }
}
