@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import kotlinx.coroutines.test.runTest
import stapel.di.stapelKoin
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.SystemPermissions
import stapel.permissions.UnsupportedReason
import stapel.result.InternalStapelApi
import stapel.permissions.platform.di.permissionsModule
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class DesktopPermissionsTest {
    private val context = object : PlatformContext {}

    @Test
    fun theHandlersForTheKindArtifactsAnswerWithoutAPrompt() = runTest {
        val nfc = PermissionKind("acme.nfc")
        val platform = platformPermissions(context, listOf(DesktopPermissionHandlers.unsupported(nfc)))
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), platform.status(nfc, null))
        assertEquals(false, platform.request(nfc, null).prompted)
        val camera = DesktopPermissionHandlers.captureDevice(PermissionKind("camera"))
        assertEquals(desktopCaptureStatus(System.getProperty("os.name").orEmpty()), camera.status(null))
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
            desktopSettingsCommand("Mac OS X", PermissionKind("microphone")),
        )
        assertEquals(listOf("cmd", "/c", "start", "", "ms-settings:privacy-webcam"), desktopSettingsCommand("Windows 10", PermissionKind("camera")))
        assertNull(desktopSettingsCommand("Linux", PermissionKind("microphone")), "no common settings URL on Linux desktops")
    }

    @Test
    fun theKoinGraphResolves() = runTest {
        val app = stapelKoin(
            modules = listOf(runtimeModule(context), permissionsModule { listOf(DesktopPermissionHandlers.captureDevice(PermissionKind("microphone"))) }),
            global = false,
        )
        try {
            val koin = app.koin
            val permissions = koin.get<Permissions>()
            assertSame(koin.get<SystemPermissions>(), permissions.system)
            assertSame(koin.get<PermissionPlatform>(), permissions.system.platform)
            assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), permissions.status(PermissionKind("acme.nfc")), "a plain kind without a handler")
            assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded), permissions.status(PermissionKind.PhotosPick), "a platform kind without a list")
        } finally {
            app.close()
        }
    }
}
