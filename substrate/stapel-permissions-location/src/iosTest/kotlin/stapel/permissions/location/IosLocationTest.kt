package stapel.permissions.location

import kotlinx.coroutines.test.runTest
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.platformPermissions
import stapel.runtime.PlatformContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * On the iOS simulator, in the bare test executable: its bundle has no usage strings and no bundle id —
 * exactly the situation in which iOS would terminate an app that asks — so the kind answers the named
 * [PermissionStatus.Misconfigured] for status and request, never prompts and never crashes. It is
 * answered by its own handler: the platform gets no handler list.
 */
class IosLocationTest {
    private val platform = platformPermissions(object : PlatformContext {})

    private suspend fun assertMisconfigured(kind: PermissionKind, keys: List<String>) {
        assertEquals(PermissionStatus.Misconfigured(keys), platform.status(kind, null), "status of $kind")
        val result = platform.request(kind, null)
        assertEquals(PermissionStatus.Misconfigured(keys), result.status, "request of $kind")
        assertFalse(result.prompted, "$kind was not asked")
    }

    @Test
    fun aMissingUsageStringIsANamedResultNotACrash() = runTest {
        assertMisconfigured(PermissionKind.LocationWhenInUse, listOf("NSLocationWhenInUseUsageDescription"))
        assertMisconfigured(PermissionKind.LocationAlways, listOf("NSLocationWhenInUseUsageDescription", "NSLocationAlwaysAndWhenInUseUsageDescription"))
    }
}
