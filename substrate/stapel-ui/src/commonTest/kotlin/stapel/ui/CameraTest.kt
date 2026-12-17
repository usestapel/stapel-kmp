package stapel.ui

import androidx.compose.runtime.Composable
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.ImageTranscoder
import stapel.image.KeepReason
import stapel.image.OutputFormat
import stapel.image.PixelSize
import stapel.image.PrepareOutcome
import stapel.image.PreparedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The camera seam's common rules: which route launches, which one a fallback opens, and the normalisation. */
class CameraTest {
    private class Route(override val available: Boolean) : CameraRoute {
        @Composable
        override fun rememberLauncher(request: PhotoCaptureRequest, fallback: CameraFallback?, onResult: (PickedImage?) -> Unit): () -> Unit = {}
    }

    private fun picked(name: String = "image.jpg") =
        PickedImage(ImageSource(name, "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } }, preview = "blob:taken", width = 4032, height = 3024)

    @Test
    fun theFirstAvailableRouteLaunchesAndTheNextAvailableOneIsItsFallback() {
        val camera = RoutedCamera(listOf(Route(false), Route(true), Route(false), Route(true)), ImageTranscoder.Passthrough)
        assertTrue(camera.isCameraAvailable)
        assertEquals(1, camera.firstRoute())
        assertEquals(3, camera.nextRoute(1), "an unavailable route is skipped")
        assertNull(camera.nextRoute(3), "the last route has no fallback")
    }

    @Test
    fun noAvailableRouteMeansNoCamera() {
        val camera = RoutedCamera(listOf(Route(false), Route(false)), ImageTranscoder.Passthrough)
        assertFalse(camera.isCameraAvailable)
        assertNull(camera.firstRoute())
        assertFalse(RoutedCamera(emptyList(), ImageTranscoder.Passthrough).isCameraAvailable)
        assertFalse(StapelCamera.None.isCameraAvailable)
    }

    @Test
    fun theCaptureDefaultsAreTheBackCameraAndTheGenerousCapturePolicy() {
        val request = PhotoCaptureRequest()
        assertEquals(CameraFacing.Back, request.facing)
        assertSame(DownscalePolicy.Capture, request.policy)
        assertEquals(listOf("no_camera", "denied", "timeout", "error", "chosen"), CameraFallbackReason.entries.map { it.wire })
    }

    @Test
    fun aReencodedCaptureCarriesThePreparedBytesAndSize() = runTest {
        var seen: DownscalePolicy? = null
        val transcoder = ImageTranscoder { source, policy ->
            seen = policy
            PreparedImage(
                "image.jpg", "image/jpeg", 2,
                PrepareOutcome.Reencoded(PixelSize(3024, 4032), PixelSize(1536, 2048), OutputFormat.Jpeg),
            ) { Buffer().apply { write(byteArrayOf(9, 9)) } }.also { check(source.fileName == "IMG_1.HEIC") }
        }
        val policy = DownscalePolicy(2048, 2048, 0.9f, 0)
        val out = normalizeCapture(picked("IMG_1.HEIC"), transcoder, policy, previewOf = { prepared, taken -> "small:${prepared.fileName}:$taken" })
        assertEquals(policy.copy(alwaysReencode = true), seen, "a capture always asks for a re-encode")
        assertEquals("image.jpg", out.source.fileName)
        assertEquals("image/jpeg", out.source.contentType)
        assertEquals(2L, out.source.size)
        assertEquals(1536, out.width)
        assertEquals(2048, out.height)
        assertEquals("small:image.jpg:blob:taken", out.preview, "the prepared picture is the preview")
    }

    @Test
    fun theSharedUploadRuleIsUsedOnlyWhenAskedAndNoPreviewHookKeepsTheTakenOne() = runTest {
        var seen: DownscalePolicy? = null
        val transcoder = ImageTranscoder { source, policy ->
            seen = policy
            PreparedImage("x.jpg", "image/jpeg", 1, PrepareOutcome.Reencoded(PixelSize(10, 10), PixelSize(10, 10), OutputFormat.Jpeg), source.open)
        }
        val out = normalizeCapture(picked(), transcoder, DownscalePolicy.FullHd, alwaysReencode = false)
        assertSame(DownscalePolicy.FullHd, seen)
        assertEquals(false, seen?.alwaysReencode)
        assertEquals("blob:taken", out.preview)
    }

    @Test
    fun aKeptCaptureKeepsItsSizeAndName() = runTest {
        val out = normalizeCapture(
            picked(),
            ImageTranscoder { s, _ -> PreparedImage.kept(s, KeepReason.Undecodable("heic")) },
            DownscalePolicy.Capture,
            previewOf = { _, _ -> error("a kept capture keeps its preview") },
        )
        assertEquals("blob:taken", out.preview)
        assertEquals("image.jpg", out.source.fileName)
        assertEquals(4032, out.width)
        assertEquals(3024, out.height)
    }
}
