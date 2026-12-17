package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.io.Buffer
import stapel.image.ImageSource
import stapel.image.ImageTranscoder
import stapel.runtime.Analytics
import stapel.tokens.ThemeMode
import stapel.ui.skin.FoundationSkin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The chooser over fake pickers and cameras, and a routed camera's fallback, in a composition. */
@OptIn(ExperimentalTestApi::class)
class ImageSourceChooserTest {
    private class Recorder : Analytics {
        val tracked = mutableListOf<Pair<String, Map<String, String>>>()
        override fun track(event: String, props: Map<String, String>) {
            tracked += event to props
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    private fun picture(name: String) = PickedImage(ImageSource(name, "image/jpeg", 1) { Buffer().apply { writeByte(1) } })

    private class FakePicker(override val available: Boolean, val log: MutableList<String>) : StapelImagePicker {
        @Composable
        override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit =
            { log += "gallery:$max"; onPicked(listOf(PickedImage(ImageSource("g.jpg", null, null) { Buffer() }))) }
    }

    /** A route that answers [answer] or, when [fails], opens its fallback as the screen's "system camera" action would. */
    private class FakeRoute(
        override val available: Boolean,
        val name: String,
        val log: MutableList<String>,
        val fails: Boolean = false,
        val answer: PickedImage? = null,
    ) : CameraRoute {
        @Composable
        override fun rememberLauncher(request: PhotoCaptureRequest, fallback: CameraFallback?, onResult: (PickedImage?) -> Unit): () -> Unit = {
            log += "$name:${request.facing}:fallback=${fallback != null}"
            if (fails) fallback?.onClick(CameraFallbackReason.Denied)?.invoke() else onResult(answer)
        }
    }

    @Test
    fun withBothSourcesTheAnchorOpensTheMenuAndTheCameraItemRecordsThenTakes() = runComposeUiTest {
        val log = mutableListOf<String>()
        val recorder = Recorder()
        val picked = mutableListOf<List<PickedImage>>()
        val camera = RoutedCamera(listOf(FakeRoute(true, "system", log, answer = picture("c.jpg"))), ImageTranscoder.Passthrough)
        var open: (() -> Unit)? = null
        setContent {
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light) {
                CompositionLocalProvider(LocalStapelAnalytics provides recorder) {
                    StapelImageSourceChooser(
                        onPicked = { picked += it },
                        facing = CameraFacing.Front,
                        picker = FakePicker(true, log),
                        camera = camera,
                    ) { open = it; StapelText("anchor", Modifier) }
                }
            }
        }
        onAllNodesWithTag(ImageSourceTags.MENU).assertCountEquals(0)
        runOnIdle { open!!.invoke() }
        onNodeWithText("Take a photo").assertExists()
        onNodeWithText("Choose from gallery").assertExists()
        onNodeWithTag(ImageSourceTags.CAMERA).performClick()
        waitForIdle()
        assertEquals(
            listOf("ui.image_source.chosen" to mapOf("source" to "camera"), "ui.camera.kept" to mapOf("reason" to "no_transcoder")),
            recorder.tracked,
            "a capture sent as taken (no codec installed) is counted",
        )
        assertEquals(listOf("system:Front:fallback=false"), log)
        assertEquals(listOf("c.jpg"), picked.single().map { it.source.fileName })
        onAllNodesWithTag(ImageSourceTags.MENU).assertCountEquals(0)
    }

    @Test
    fun withOneSourceTheAnchorLaunchesItDirectlyAndWithNoneItGetsNull() = runComposeUiTest {
        val log = mutableListOf<String>()
        var galleryOnly: (() -> Unit)? = null
        var nothing: (() -> Unit)? = {}
        setContent {
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light) {
                StapelImageSourceChooser(onPicked = {}, max = 3, picker = FakePicker(true, log), camera = StapelCamera.None) { galleryOnly = it }
                StapelImageSourceChooser(onPicked = {}, picker = StapelImagePicker.None, camera = StapelCamera.None) { nothing = it }
            }
        }
        runOnIdle { galleryOnly!!.invoke() }
        assertEquals(listOf("gallery:3"), log)
        onAllNodesWithTag(ImageSourceTags.MENU).assertCountEquals(0)
        assertNull(nothing, "nothing to offer: the caller hides its control")
    }

    @Test
    fun aRouteThatFailsOpensTheNextAvailableRouteAndRecordsWhy() = runComposeUiTest {
        val log = mutableListOf<String>()
        val recorder = Recorder()
        var taken: PickedImage? = null
        var launch: (() -> Unit)? = null
        val camera = RoutedCamera(
            listOf(
                FakeRoute(true, "screen", log, fails = true),
                FakeRoute(false, "absent", log),
                FakeRoute(true, "system", log, answer = picture("s.jpg")),
            ),
            ImageTranscoder.Passthrough,
        )
        setContent {
            CompositionLocalProvider(LocalStapelAnalytics provides recorder) {
                launch = rememberPhotoCapture(camera = camera) { taken = it }
            }
        }
        runOnIdle { launch!!.invoke() }
        waitForIdle()
        assertEquals(listOf("screen:Back:fallback=true", "system:Back:fallback=false"), log)
        assertEquals(
            listOf("ui.camera.fell_back" to mapOf("reason" to "denied"), "ui.camera.kept" to mapOf("reason" to "no_transcoder")),
            recorder.tracked,
        )
        assertEquals("s.jpg", taken?.source?.fileName)
    }

    @Test
    fun aCameraWithNoAvailableRouteGivesNoLauncher() = runComposeUiTest {
        var launch: (() -> Unit)? = {}
        setContent { launch = rememberPhotoCapture(camera = RoutedCamera(listOf(FakeRoute(false, "x", mutableListOf())), ImageTranscoder.Passthrough)) {} }
        runOnIdle { assertTrue(launch == null) }
    }
}
