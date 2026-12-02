package stapel.permissions.platform

import kotlinx.coroutines.test.runTest
import stapel.di.stapelKoin
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.SystemPermissions
import stapel.permissions.UnsupportedReason
import stapel.permissions.platform.di.permissionsModule
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DesktopPermissionsTest {
    private val context = object : PlatformContext {}

    @Test
    fun everyKindAnswersWithoutAPromptAndAllowsUse() = runTest {
        val platform = platformPermissions(context, PermissionHandlers.all(context))
        for (kind in PermissionKind.Predefined) {
            val status = platform.status(kind, null)
            assertTrue(status is PermissionStatus.Unsupported, "$kind: $status")
            val result = platform.request(kind, null)
            assertEquals(status, result.status)
            assertEquals(false, result.prompted)
        }
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded), platform.status(PermissionKind.PhotosPick, null))
    }

    @Test
    fun captureDevicesAreUndetectableWhereTheOsGatesThem() {
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.Undetectable), desktopCaptureStatus("Mac OS X"))
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.Undetectable), desktopCaptureStatus("Windows 11"))
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded), desktopCaptureStatus("Linux"))
    }

    @Test
    fun settingsUrlsAreTheDocumentedOnes() {
        assertEquals(
            listOf("open", "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone"),
            desktopSettingsCommand("Mac OS X", PermissionKind.Microphone),
        )
        assertEquals(listOf("cmd", "/c", "start", "", "ms-settings:privacy-webcam"), desktopSettingsCommand("Windows 10", PermissionKind.Camera))
        assertNull(desktopSettingsCommand("Linux", PermissionKind.Microphone), "no common settings URL on Linux desktops")
    }

    @Test
    fun theKoinGraphResolves() = runTest {
        val app = stapelKoin(
            modules = listOf(runtimeModule(context), permissionsModule { listOf(PermissionHandlers.microphone(it)) }),
            global = false,
        )
        try {
            val koin = app.koin
            val permissions = koin.get<Permissions>()
            assertSame(koin.get<SystemPermissions>(), permissions.system)
            assertSame(koin.get<PermissionPlatform>(), permissions.system.platform)
            assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), permissions.status(PermissionKind.Camera), "only the listed kinds")
        } finally {
            app.close()
        }
    }
}
