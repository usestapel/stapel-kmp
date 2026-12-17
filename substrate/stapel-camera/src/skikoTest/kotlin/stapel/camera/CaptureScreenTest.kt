package stapel.camera

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.i18n.StapelStrings
import stapel.permissions.ui.PermissionPromptTags
import stapel.runtime.Analytics
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelStrings
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

private class Events : Analytics {
    val names = mutableListOf<String>()

    override fun track(event: String, props: Map<String, String>) {
        names += if (props.isEmpty()) event else "$event{" + props.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" } + "}"
    }

    override fun page(name: String, props: Map<String, String>) = Unit

    override fun identify(userHash: String?) = Unit
}

@OptIn(ExperimentalTestApi::class)
class CaptureScreenTest {
    private val port = FakeCameraPort()
    private val events = Events()
    private val results = mutableListOf<PhotoCaptureResult>()

    @AfterTest
    fun forget() = CameraMemory.InPage.clear()

    private fun ComposeUiTest.show(request: PhotoRequest = PhotoRequest(), strings: StapelStrings? = null) {
        setContent {
            CompositionLocalProvider(LocalStapelAnalytics provides events) {
                val content = @androidx.compose.runtime.Composable {
                    StapelTheme(skin = FoundationSkin) {
                        PhotoCaptureScreen(onResult = { results += it }, request = request, port = port)
                    }
                }
                if (strings != null) CompositionLocalProvider(LocalStapelStrings provides strings) { content() } else content()
            }
        }
        waitForIdle()
    }

    @Test
    fun theRationaleComesFirstThenTheLivePreviewWithTheWhiteShutter() = runComposeUiTest {
        show()
        onNodeWithTag(PermissionPromptTags.PROMPT).assertExists()
        onNodeWithTag(CameraCaptureTags.SHUTTER).assertIsNotEnabled()
        onNodeWithTag(PermissionPromptTags.PRIMARY).performClick()
        waitForIdle()
        onNodeWithTag(CameraCaptureTags.VIEWFINDER).assertExists()
        onNodeWithTag(CameraCaptureTags.SHUTTER).assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Take photo")))
        onNodeWithTag(CameraCaptureTags.MODE_SLOT).assertExists()
        assertTrue("camera.capture.opened{mode=photo}" in events.names)
        assertTrue("camera.permission.answered{result=granted}" in events.names)
    }

    @Test
    fun notNowOnTheRationaleCancels() = runComposeUiTest {
        show()
        onNodeWithTag(PermissionPromptTags.SECONDARY).performClick()
        waitForIdle()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Cancelled), results)
        assertTrue("camera.capture.cancelled{via=rationale}" in events.names)
        assertEquals(emptyList(), port.opens)
    }

    @Test
    fun shootRetakeShootAndUse() = runComposeUiTest {
        port.permission = CameraPermission.Granted
        show()
        onNodeWithTag(CameraCaptureTags.SHUTTER).performClick()
        waitForIdle()
        onNodeWithTag(CameraCaptureTags.PHOTO).assertExists()
        onNodeWithTag(CameraCaptureTags.RETAKE).performClick()
        waitForIdle()
        onNodeWithTag(CameraCaptureTags.SHUTTER).performClick()
        waitForIdle()
        onNodeWithTag(CameraCaptureTags.USE).performClick()
        waitForIdle()
        assertIs<PhotoCaptureResult.Captured>(results.single())
        assertEquals(emptyList(), port.liveStreams)
        val controls = events.names.filter { !it.startsWith("camera.capture.opened") }
        assertEquals(
            listOf("camera.photo.taken{via=button}", "camera.photo.retaken", "camera.photo.taken{via=button}", "camera.photo.used"),
            controls,
        )
    }

    @Test
    fun thePickerListsTheCamerasAndSwitches() = runComposeUiTest {
        port.permission = CameraPermission.Granted
        show()
        onNodeWithTag(CameraCaptureTags.SWITCH).performClick()
        waitForIdle()
        onNodeWithTag(CameraCaptureTags.PICKER).assertExists()
        onNodeWithText("Front Camera").assertExists()
        onNodeWithTag(CameraCaptureTags.DEVICE_PREFIX + 1).performClick()
        waitForIdle()
        onAllNodesWithTag(CameraCaptureTags.PICKER).assertCountEquals(0)
        assertEquals(CameraSelector.ById(FakeCameraPort.FRONT), port.opens.last())
        assertTrue("camera.picker.opened{count=2}" in events.names)
        assertTrue("camera.device.switched{count=2,facing=front}" in events.names)
    }

    @Test
    fun oneCameraHasNoPicker() = runComposeUiTest {
        port.permission = CameraPermission.Granted
        port.cameras = listOf(FakeCameraPort.BACK)
        show()
        onNodeWithTag(CameraCaptureTags.SHUTTER).assertIsEnabled()
        onAllNodesWithTag(CameraCaptureTags.SWITCH).assertCountEquals(0)
    }

    @Test
    fun spaceShootsAndEscapeCloses() = runComposeUiTest {
        port.permission = CameraPermission.Granted
        show()
        onNodeWithTag(CameraCaptureTags.SCREEN).performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        onNodeWithTag(CameraCaptureTags.PHOTO).assertExists()
        onNodeWithTag(CameraCaptureTags.SCREEN).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Cancelled), results)
        assertTrue("camera.photo.taken{via=key}" in events.names)
        assertTrue("camera.capture.cancelled{via=key}" in events.names)
        assertEquals(emptyList(), port.liveStreams)
    }

    @Test
    fun closeButtonCancelsAndStopsTheCamera() = runComposeUiTest {
        port.permission = CameraPermission.Granted
        show()
        onNodeWithTag(CameraCaptureTags.CLOSE).performClick()
        waitForIdle()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Cancelled), results)
        assertTrue("camera.capture.cancelled{via=button}" in events.names)
        assertEquals(emptyList(), port.liveStreams)
    }

    @Test
    fun aDeniedCameraExplainsAndOffersTheSystemCamera() = runComposeUiTest {
        port.permission = CameraPermission.Denied
        show()
        onNodeWithTag(CameraCaptureTags.FAILURE).assertExists()
        onNodeWithText("The camera is blocked").assertExists()
        assertEquals(emptyList(), results, "nothing reported while the panel explains")
        onNodeWithTag(CameraCaptureTags.FALLBACK).performClick()
        waitForIdle()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Fallback(CaptureFailure.Denied)), results)
        assertTrue("camera.capture.failed{reason=denied}" in events.names)
        assertTrue("camera.fallback.chosen{reason=denied}" in events.names)
    }

    @Test
    fun anUnavailableCameraAnswersAtOnce() = runComposeUiTest {
        port.unavailableReason = CaptureFailure.InsecureContext
        show()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Fallback(CaptureFailure.InsecureContext)), results)
    }

    @Test
    fun leavingTheScreenStopsTheCamera() = runComposeUiTest {
        port.permission = CameraPermission.Granted
        val shown = androidx.compose.runtime.mutableStateOf(true)
        setContent {
            StapelTheme(skin = FoundationSkin) {
                if (shown.value) PhotoCaptureScreen(onResult = { results += it }, port = port)
            }
        }
        waitForIdle()
        assertEquals(1, port.liveStreams.size)
        shown.value = false
        waitForIdle()
        assertEquals(emptyList(), port.liveStreams)
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Cancelled), results)
    }

    @Test
    fun theLauncherAnswersAnUnavailableCameraInsideTheClick() = runComposeUiTest {
        port.unavailableReason = CaptureFailure.Unsupported
        var launch: () -> Unit = {}
        setContent {
            StapelTheme(skin = FoundationSkin) {
                launch = rememberCaptureScreen(port = port) { results += it }
            }
        }
        waitForIdle()
        launch()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Fallback(CaptureFailure.Unsupported)), results, "synchronously")
    }

    @Test
    fun russianCopy() = runComposeUiTest {
        port.permission = CameraPermission.Denied
        val strings = StapelStrings { initialLocale = "ru"; register(CameraUiBundle) }
        show(strings = strings)
        onNodeWithText("Доступ к камере запрещён").assertExists()
        onNodeWithText("Снять системной камерой").assertExists()
    }
}
