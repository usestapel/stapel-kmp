package stapel.permissions.calendar

import kotlinx.coroutines.test.runTest
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.platformPermissions
import stapel.runtime.PlatformContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * On the iOS simulator, in the bare test executable (no usage strings): the calendar names the usage key
 * of the running iOS version, for status and request, without a prompt. Answered by its own handler.
 */
class IosCalendarTest {
    private val platform = platformPermissions(object : PlatformContext {})

    @Test
    fun aMissingUsageStringIsANamedResultNotACrash() = runTest {
        val status = platform.status(PermissionKind.Calendar, null)
        assertTrue(
            status == PermissionStatus.Misconfigured(listOf("NSCalendarsFullAccessUsageDescription")) ||
                status == PermissionStatus.Misconfigured(listOf("NSCalendarsUsageDescription")),
            "calendar names the key of this iOS version: $status",
        )
        val result = platform.request(PermissionKind.Calendar, null)
        assertEquals(status, result.status)
        assertFalse(result.prompted)
    }
}
