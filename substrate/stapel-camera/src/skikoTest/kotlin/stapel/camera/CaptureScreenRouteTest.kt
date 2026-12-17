package stapel.camera

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.image.ImageTranscoder
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptState
import stapel.permissions.SystemAnswer
import stapel.permissions.camera.Camera
import stapel.permissions.ui.PermissionPromptTags
import stapel.ui.CameraFallback
import stapel.ui.CameraFallbackReason
import stapel.ui.CameraRoute
import stapel.ui.PhotoCaptureRequest
import stapel.ui.PickedImage
import stapel.ui.RoutedCamera
import stapel.ui.StapelTheme
import stapel.ui.rememberPhotoCapture
import stapel.ui.skin.FoundationSkin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The next route of the seam: records that it was opened. */
private class SystemInput : CameraRoute {
    var opened = 0

    override val available: Boolean get() = true

    @Composable
    override fun rememberLauncher(request: PhotoCaptureRequest, fallback: CameraFallback?, onResult: (PickedImage?) -> Unit): () -> Unit =
        { opened++ }
}

@OptIn(ExperimentalTestApi::class)
class CaptureScreenRouteTest {
    private val port = FakeCameraPort(permission = CameraPermission.Granted)
    private val system = SystemInput()
    private val picked = mutableListOf<PickedImage?>()

    @AfterTest
    fun forget() = CameraMemory.InPage.clear()

    private fun camera() = RoutedCamera(listOf(CaptureScreenRoute(port, promptStore = null), system), ImageTranscoder.Passthrough)

    @Test
    fun aPhotoReachesTheSeamAsAPickedJpeg() = runComposeUiTest {
        var launch: (() -> Unit)? = null
        setContent {
            StapelTheme(skin = FoundationSkin) {
                launch = rememberPhotoCapture(facing = stapel.ui.CameraFacing.Front, camera = camera()) { picked += it }
            }
        }
        waitForIdle()
        assertNotNull(launch).invoke()
        waitForIdle()
        assertEquals(CameraSelector.ByFacing(CameraFacing.Front), port.opens.single(), "the seam's facing is asked")
        onNodeWithTag(CameraCaptureTags.SHUTTER).performClick()
        waitForIdle()
        onNodeWithTag(CameraCaptureTags.USE).performClick()
        waitForIdle()
        val image = assertNotNull(picked.single())
        assertEquals("image/jpeg", image.source.contentType)
        assertEquals(48, image.width)
        assertEquals(0, system.opened)
        assertEquals(emptyList(), port.liveStreams)
    }

    @Test
    fun closingIsNull() = runComposeUiTest {
        var launch: (() -> Unit)? = null
        setContent { StapelTheme(skin = FoundationSkin) { launch = rememberPhotoCapture(camera = camera()) { picked += it } } }
        waitForIdle()
        assertNotNull(launch).invoke()
        waitForIdle()
        onNodeWithTag(CameraCaptureTags.CLOSE).performClick()
        waitForIdle()
        assertEquals(listOf<PickedImage?>(null), picked)
        assertEquals(0, system.opened)
    }

    @Test
    fun aRefusalHandsOverToTheSystemCameraFromThePanelsTap() = runComposeUiTest {
        port.permission = CameraPermission.Denied
        var launch: (() -> Unit)? = null
        setContent { StapelTheme(skin = FoundationSkin) { launch = rememberPhotoCapture(camera = camera()) { picked += it } } }
        waitForIdle()
        assertNotNull(launch).invoke()
        waitForIdle()
        assertEquals(0, system.opened, "the panel explains first")
        onNodeWithTag(CameraCaptureTags.FALLBACK).performClick()
        assertEquals(1, system.opened, "opened inside the tap")
        waitForIdle()
        assertEquals(emptyList(), picked)
    }

    @Test
    fun aCameraThePlatformCannotOfferIsSkipped() {
        port.unavailableReason = CaptureFailure.InsecureContext
        assertFalse(CaptureScreenRoute(port).available)
        assertTrue(CaptureScreenRoute(FakeCameraPort()).available)
    }

    @Test
    fun reasonsMapOntoTheSeams() {
        assertEquals(CameraFallbackReason.Denied, fallbackReasonOf(CaptureFailure.Denied))
        assertEquals(CameraFallbackReason.TimedOut, fallbackReasonOf(CaptureFailure.Timeout))
        assertEquals(CameraFallbackReason.NoCamera, fallbackReasonOf(CaptureFailure.NoCamera))
        assertEquals(CameraFallbackReason.Failed, fallbackReasonOf(CaptureFailure.InUse))
        assertNull(PhotoRequest().facing)
    }

    @Test
    fun notNowOnTheRationaleOpensTheSystemCameraInsideTheTap() = runComposeUiTest {
        port.permission = CameraPermission.Prompt
        var launch: (() -> Unit)? = null
        setContent { StapelTheme(skin = FoundationSkin) { launch = rememberPhotoCapture(camera = camera()) { picked += it } } }
        waitForIdle()
        assertNotNull(launch).invoke()
        waitForIdle()
        onNodeWithTag(PermissionPromptTags.SECONDARY).performClick()
        assertEquals(1, system.opened, "the system camera opened inside the tap, not a capture with no photo")
        waitForIdle()
        assertEquals(emptyList(), picked)
        assertEquals(emptyList(), port.opens, "our camera was never asked for")
    }

    @Test
    fun notNowWithoutASystemCameraIsAClose() = runComposeUiTest {
        port.permission = CameraPermission.Prompt
        var launch: (() -> Unit)? = null
        val alone = RoutedCamera(listOf(CaptureScreenRoute(port, promptStore = null)), ImageTranscoder.Passthrough)
        setContent { StapelTheme(skin = FoundationSkin) { launch = rememberPhotoCapture(camera = alone) { picked += it } } }
        waitForIdle()
        assertNotNull(launch).invoke()
        waitForIdle()
        onNodeWithTag(PermissionPromptTags.SECONDARY).performClick()
        waitForIdle()
        assertEquals(listOf<PickedImage?>(null), picked)
    }

    @Test
    fun theCamerasAnswerIsWrittenToTheGivenPermissionsStore() = runComposeUiTest {
        port.permission = CameraPermission.Prompt
        val store = InMemoryPermissionPromptStore(PermissionPromptState().withAnswer(PermissionKind.Camera, SystemAnswer.MayAskAgain))
        val withStore = RoutedCamera(listOf(CaptureScreenRoute(port, promptStore = store), system), ImageTranscoder.Passthrough)
        var launch: (() -> Unit)? = null
        setContent { StapelTheme(skin = FoundationSkin) { launch = rememberPhotoCapture(camera = withStore) { picked += it } } }
        waitForIdle()
        assertNotNull(launch).invoke()
        waitForIdle()
        onNodeWithTag(PermissionPromptTags.PRIMARY).performClick()
        waitForIdle()
        onNodeWithTag(CameraCaptureTags.SHUTTER).assertExists()
        assertNull(store.state.answers[PermissionKind.Camera.id], "the grant replaced the recorded refusal")
        onNodeWithTag(CameraCaptureTags.CLOSE).performClick()
        waitForIdle()
    }

    @Test
    fun theRationaleStillComesFirstThroughTheSeam() = runComposeUiTest {
        port.permission = CameraPermission.Prompt
        var launch: (() -> Unit)? = null
        setContent { StapelTheme(skin = FoundationSkin) { launch = rememberPhotoCapture(camera = camera()) { picked += it } } }
        waitForIdle()
        assertNotNull(launch).invoke()
        waitForIdle()
        onNodeWithTag(PermissionPromptTags.PROMPT).assertExists()
    }
}
