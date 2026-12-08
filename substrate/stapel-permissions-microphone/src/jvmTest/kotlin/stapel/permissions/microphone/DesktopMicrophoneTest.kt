package stapel.permissions.microphone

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
class DesktopMicrophoneTest {
    private val platform = platformPermissions(object : PlatformContext {})

    private fun desktopCapture(): PermissionStatus = PermissionStatus.Unsupported(
        if (System.getProperty("os.name").orEmpty().let { it.startsWith("Mac") || it.startsWith("Windows") }) UnsupportedReason.Undetectable else UnsupportedReason.NotNeeded,
    )

    @Test
    fun theKindAnswersWithoutAHandlerList() = runTest {
        assertEquals(desktopCapture(), platform.status(PermissionKind.Microphone, null))
        assertEquals(PermissionRequestResult(desktopCapture(), prompted = false), platform.request(PermissionKind.Microphone, null))
    }
}
