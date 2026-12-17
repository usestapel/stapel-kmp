package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.io.Buffer
import stapel.image.ImageSource
import stapel.image.ImageTranscoder
import stapel.image.KeepReason
import stapel.image.PreparedImage
import stapel.runtime.Analytics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** What a [RoutedCamera] hands its caller when normalising a picture fails, keeps it as taken, or outlives the caller. */
@OptIn(ExperimentalTestApi::class)
class RoutedCameraTest {
    private class Recorder : Analytics {
        val tracked = mutableListOf<Pair<String, Map<String, String>>>()
        override fun track(event: String, props: Map<String, String>) {
            tracked += event to props
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    private class Answering(val answer: PickedImage) : CameraRoute {
        override val available: Boolean get() = true

        @Composable
        override fun rememberLauncher(request: PhotoCaptureRequest, fallback: CameraFallback?, onResult: (PickedImage?) -> Unit): () -> Unit =
            { onResult(answer) }
    }

    private val taken = PickedImage(ImageSource("IMG_1.jpg", "image/jpeg", 1) { Buffer().apply { writeByte(1) } }, "blob:taken", 4032, 3024)

    @Test
    fun aTranscoderThatThrowsCostsThePhotoNotTheApp() = runComposeUiTest {
        val recorder = Recorder()
        val answers = mutableListOf<PickedImage?>()
        val camera = RoutedCamera(listOf(Answering(taken)), ImageTranscoder { _, _ -> throw IllegalStateException("out of memory") })
        var launch: (() -> Unit)? = null
        setContent {
            CompositionLocalProvider(LocalStapelAnalytics provides recorder) {
                launch = rememberPhotoCapture(camera = camera) { answers += it }
            }
        }
        runOnIdle { launch!!.invoke() }
        waitForIdle()
        assertEquals(listOf<PickedImage?>(null), answers, "the caller hears the capture ended with no photo")
        assertEquals(listOf("ui.camera.normalize_failed" to emptyMap<String, String>()), recorder.tracked)
    }

    @Test
    fun aCaptureKeptAsTakenIsCountedWithItsReason() = runComposeUiTest {
        val recorder = Recorder()
        var answer: PickedImage? = null
        val camera = RoutedCamera(
            listOf(Answering(taken)),
            ImageTranscoder { s, _ -> PreparedImage.kept(s, KeepReason.Undecodable("jpeg decode failed")) },
        )
        var launch: (() -> Unit)? = null
        setContent {
            CompositionLocalProvider(LocalStapelAnalytics provides recorder) {
                launch = rememberPhotoCapture(camera = camera) { answer = it }
            }
        }
        runOnIdle { launch!!.invoke() }
        waitForIdle()
        assertEquals("IMG_1.jpg", answer?.source?.fileName, "the original goes to the server")
        assertEquals(listOf("ui.camera.kept" to mapOf("reason" to "undecodable")), recorder.tracked, "the detail text never leaves")
    }

    @Test
    fun aCallerThatLeftWhileThePictureWasPreparedGetsNothing() = runComposeUiTest {
        val gate = CompletableDeferred<Unit>()
        var answered = false
        val camera = RoutedCamera(
            listOf(Answering(taken)),
            ImageTranscoder { s, _ -> gate.await(); PreparedImage.kept(s, KeepReason.NoTranscoder) },
        )
        var shown by mutableStateOf(true)
        var launch: (() -> Unit)? = null
        setContent {
            if (shown) launch = rememberPhotoCapture(camera = camera) { answered = true }
        }
        runOnIdle { launch!!.invoke() }
        runOnIdle { shown = false }
        waitForIdle()
        gate.complete(Unit)
        waitForIdle()
        assertFalse(answered, "the work went with the caller's composition")
    }

    @Test
    fun keptReasonsAreKindsOnly() {
        assertEquals("undecodable", keptReasonWire(KeepReason.Undecodable("HEIC is not decodable on this device")))
        assertEquals("animated", keptReasonWire(KeepReason.Animated))
        assertEquals("no_transcoder", keptReasonWire(KeepReason.NoTranscoder))
        assertEquals("other", keptReasonWire(KeepReason.AlreadyCompliant))
    }
}
