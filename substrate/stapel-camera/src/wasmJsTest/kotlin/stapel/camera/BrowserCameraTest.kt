package stapel.camera

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.await
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toInt8Array
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// Every stream getUserMedia hands out is recorded, so a test can prove each one ended; `mode` scripts a
// failure (a DOMException name), a delay before the real stream, or the real call.
@JsFun(
    """() => {
    if (globalThis.__camTest) return;
    const md = navigator.mediaDevices;
    const real = md.getUserMedia.bind(md);
    const t = { streams: [], mode: '', delayMs: 0, calls: [] };
    md.getUserMedia = (c) => {
        t.calls.push(JSON.stringify(c));
        if (t.mode === 'canvas') {
            // A camera whose picture is red on its left half and blue on its right half.
            const canvas = document.createElement('canvas');
            canvas.width = 320;
            canvas.height = 240;
            const stream = canvas.captureStream(30);
            const draw = () => {
                if (stream.getTracks().every((k) => k.readyState === 'ended')) { clearInterval(timer); return; }
                const g = canvas.getContext('2d');
                g.fillStyle = '#ff0000'; g.fillRect(0, 0, 160, 240);
                g.fillStyle = '#0000ff'; g.fillRect(160, 0, 160, 240);
            };
            const timer = setInterval(draw, 40);
            draw();
            t.streams.push(stream);
            return Promise.resolve(stream);
        }
        if (t.mode && t.mode !== 'delay') return Promise.reject(new DOMException('scripted', t.mode));
        const p = real(c).then((s) => { t.streams.push(s); return s; });
        if (t.mode === 'delay') return new Promise((ok, no) => setTimeout(() => p.then(ok, no), t.delayMs));
        return p;
    };
    globalThis.__camTest = t;
}""",
)
private external fun instrument()

@JsFun("(mode, delayMs) => { __camTest.mode = mode; __camTest.delayMs = delayMs; }")
private external fun script(mode: String, delayMs: Int)

@JsFun("() => { __camTest.mode = ''; __camTest.calls = []; }")
private external fun resetScript()

@JsFun("() => __camTest.streams.length")
private external fun streamCount(): Int

@JsFun("() => __camTest.streams.filter((s) => s.getTracks().some((t) => t.readyState !== 'ended')).length")
private external fun liveStreamCount(): Int

@JsFun("() => __camTest.calls.join('\\n')")
private external fun calls(): String

@JsFun("(bytes) => createImageBitmap(new Blob([bytes], { type: 'image/jpeg' })).then((b) => b.width + 'x' + b.height, () => 'undecodable')")
private external fun decodedSize(bytes: Int8Array): Promise<JsString>

// The colour at a quarter and three quarters of the width, mid-height: "r,g,b|r,g,b".
@JsFun(
    """(bytes) => createImageBitmap(new Blob([bytes], { type: 'image/jpeg' })).then((b) => {
    const c = new OffscreenCanvas(b.width, b.height);
    const g = c.getContext('2d');
    g.drawImage(b, 0, 0);
    const px = (x, y) => Array.from(g.getImageData(x, y, 1, 1).data.slice(0, 3)).join(',');
    return px(Math.floor(b.width / 4), Math.floor(b.height / 2)) + '|' + px(Math.floor(3 * b.width / 4), Math.floor(b.height / 2));
})""",
)
private external fun halves(bytes: Int8Array): Promise<JsString>

@JsFun("(v) => v.videoWidth + 'x' + v.videoHeight")
private external fun videoSize(video: org.w3c.dom.HTMLElement): String

@JsFun("(v) => v.style.transform")
private external fun transformOf(video: org.w3c.dom.HTMLElement): String

@JsFun("(v) => (v.playsInline ? 'playsinline ' : '') + (v.muted ? 'muted ' : '') + (v.autoplay ? 'autoplay' : '')")
private external fun videoFlags(video: org.w3c.dom.HTMLElement): String

@JsFun(
    """(hidden) => {
    Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => (hidden ? 'hidden' : 'visible') });
    document.dispatchEvent(new Event('visibilitychange'));
}""",
)
private external fun setHidden(hidden: Boolean)

@JsFun("() => { delete document.visibilityState; }")
private external fun restoreVisibility()

class BrowserCameraTest {
    private val port = BrowserCameraPort
    private val constraints = CaptureConstraints(1280, 720, 1920, 0.9)
    private lateinit var scope: CoroutineScope
    private val sessions = mutableListOf<CaptureSession>()

    @BeforeTest
    fun setUp() {
        instrument()
        resetScript()
        CameraMemory.InPage.clear()
        scope = CoroutineScope(Dispatchers.Default + Job())
    }

    @AfterTest
    fun tearDown() {
        sessions.forEach { it.close() }
        sessions.clear()
        scope.cancel()
        resetScript()
        restoreVisibility()
    }

    private suspend fun wait(ms: Long) = withContext(Dispatchers.Default) { delay(ms) }

    /** Waits (real time) until [ok], at most [ms]. */
    private suspend fun until(ms: Long = 10_000, ok: () -> Boolean): Boolean = withContext(Dispatchers.Default) {
        var waited = 0L
        while (!ok() && waited < ms) {
            delay(50)
            waited += 50
        }
        ok()
    }

    private fun session(request: PhotoRequest = PhotoRequest(explain = false), results: MutableList<PhotoCaptureResult> = mutableListOf()) =
        CaptureSession(port, request, scope) { results += it }.also { sessions += it }

    @Test
    fun theTestPageCanUseTheCamera() {
        assertEquals(null, port.unavailable(), "localhost is a secure context with getUserMedia")
    }

    @Test
    fun openStreamsListAndStop() = runTest(timeout = 60.seconds) {
        val opened = assertIs<OpenResult.Opened>(port.open(CameraSelector.ByFacing(CameraFacing.Back), constraints))
        val stream = opened.stream
        assertTrue(stream.awaitFirstFrame())
        assertTrue(stream.live)
        val devices = port.devices()
        assertEquals(2, devices.size, "two synthetic cameras: $devices")
        assertTrue(devices.all { it.label.isNotBlank() }, "labels are listed after the grant: $devices")
        assertEquals(CameraPermission.Granted, port.permission(), "the page's grant holds")
        assertNotNull(stream.device)
        assertEquals("playsinline muted autoplay", videoFlags((stream as BrowserCameraStream).element))
        assertTrue("environment" in calls(), "the back camera is asked by facingMode: ${calls()}")
        stream.stop()
        stream.stop()
        assertFalse(stream.live)
        assertEquals(0, liveStreamCount())
    }

    @Test
    fun aPhotoIsADecodableJpegOfTheFramesSizeAndOrientation() = runTest(timeout = 60.seconds) {
        val small = CaptureConstraints(1280, 720, maxEdge = 320, jpegQuality = 0.8)
        val stream = assertIs<OpenResult.Opened>(port.open(CameraSelector.ByFacing(CameraFacing.Unknown), small)).stream
        assertTrue(stream.awaitFirstFrame())
        val (vw, vh) = videoSize((stream as BrowserCameraStream).element).split('x').map { it.toInt() }
        val photo = assertNotNull(stream.grab())
        stream.stop()
        assertEquals(CapturedPhoto.JPEG, photo.mimeType)
        assertEquals(listOf<Byte>(-1, -40), photo.bytes.take(2), "JPEG magic FF D8")
        val scale = minOf(1.0, 320.0 / maxOf(vw, vh))
        assertEquals(kotlin.math.round(vw * scale).toInt(), photo.width, "frame ${vw}x$vh")
        assertEquals(kotlin.math.round(vh * scale).toInt(), photo.height, "frame ${vw}x$vh")
        assertEquals(vw > vh, photo.width > photo.height, "the photo keeps the frame's orientation")
        assertEquals("${photo.width}x${photo.height}", decodedSize(photo.bytes.toInt8Array()).await<JsString>().toString())
    }

    @Test
    fun aDeviceIsOpenedExactlyById() = runTest(timeout = 60.seconds) {
        val first = assertIs<OpenResult.Opened>(port.open(CameraSelector.ByFacing(CameraFacing.Back), constraints)).stream
        val devices = port.devices()
        first.stop()
        val other = devices.first { it.id != first.device?.id }
        val second = assertIs<OpenResult.Opened>(port.open(CameraSelector.ById(other), constraints)).stream
        assertEquals(other.id, second.device?.id)
        second.stop()
        val gone = port.open(CameraSelector.ById(other.copy(id = "no-such-camera")), constraints)
        assertEquals(OpenResult.Failed(CaptureFailure.NoCamera, overconstrained = true), gone)
    }

    @Test
    fun browserErrorsAreTypedReasons() = runTest(timeout = 60.seconds) {
        val expected = mapOf(
            "NotAllowedError" to CaptureFailure.Denied,
            "SecurityError" to CaptureFailure.Denied,
            "NotFoundError" to CaptureFailure.NoCamera,
            "OverconstrainedError" to CaptureFailure.NoCamera,
            "NotReadableError" to CaptureFailure.InUse,
            "AbortError" to CaptureFailure.InUse,
            "TypeError" to CaptureFailure.Error,
        )
        for ((name, reason) in expected) {
            script(name, 0)
            assertEquals(OpenResult.Failed(reason), port.open(CameraSelector.ByFacing(CameraFacing.Back), constraints), name)
        }
    }

    @Test
    fun aDeniedCameraIsTheDeniedPanelThenTheFallback() = runTest(timeout = 60.seconds) {
        script("NotAllowedError", 0)
        val results = mutableListOf<PhotoCaptureResult>()
        val s = session(results = results)
        s.start()
        assertTrue(until { s.state.value is CaptureState.Failed })
        assertEquals(CaptureState.Failed(CaptureFailure.Denied), s.state.value)
        s.useSystemCamera()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Fallback(CaptureFailure.Denied)), results)
    }

    @Test
    fun liveSwitchShootUseAndNothingStaysOn() = runTest(timeout = 60.seconds) {
        val results = mutableListOf<PhotoCaptureResult>()
        val s = session(results = results)
        s.start()
        assertTrue(until { s.state.value is CaptureState.Live }, "live: ${s.state.value}")
        val live = s.state.value as CaptureState.Live
        assertTrue(live.canSwitch, "two cameras: ${live.devices}")
        val other = live.devices.first { it.id != live.selected?.id }
        s.switchTo(other)
        assertTrue(until { (s.state.value as? CaptureState.Live)?.selected?.id == other.id }, "switched: ${s.state.value}")
        assertEquals(1, liveStreamCount(), "the first camera stopped")
        s.shoot()
        assertTrue(until { s.state.value is CaptureState.Preview })
        s.use()
        val captured = assertIs<PhotoCaptureResult.Captured>(results.single())
        assertTrue(captured.photo.bytes.size > 100)
        assertEquals(0, liveStreamCount(), "the camera is off after use")
    }

    @Test
    fun cancelStopsTheCamera() = runTest(timeout = 60.seconds) {
        val s = session()
        s.start()
        assertTrue(until { s.state.value is CaptureState.Live })
        assertEquals(1, liveStreamCount())
        s.cancel()
        assertEquals(0, liveStreamCount(), "stopped synchronously")
        assertEquals(PhotoCaptureResult.Cancelled, s.result.value)
    }

    @Test
    fun aStreamArrivingAfterTheTimeoutIsStopped() = runTest(timeout = 60.seconds) {
        script("delay", 1500)
        val s = session(PhotoRequest(explain = false, promptTimeout = 300.milliseconds, startTimeout = 300.milliseconds))
        s.start()
        assertTrue(until { s.state.value is CaptureState.Failed })
        assertEquals(CaptureState.Failed(CaptureFailure.Timeout), s.state.value)
        assertTrue(until { streamCount() >= 1 }, "the browser produced the stream")
        // It reaches the page 1.5 s after the call: by then the request was abandoned.
        wait(1_800)
        assertEquals(0, liveStreamCount(), "and was stopped on arrival")
    }

    @Test
    fun hidingThePageTurnsTheCameraOffAndShowingItTurnsItBackOn() = runTest(timeout = 60.seconds) {
        val s = session()
        s.start()
        assertTrue(until { s.state.value is CaptureState.Live })
        setHidden(true)
        assertTrue(until { s.state.value == CaptureState.Paused })
        assertEquals(0, liveStreamCount(), "no camera while hidden")
        setHidden(false)
        assertTrue(until { s.state.value is CaptureState.Live }, "back: ${s.state.value}")
        s.close()
        assertEquals(0, liveStreamCount())
    }

    @Test
    fun theFrontPreviewIsMirroredOnlyOnScreen() = runTest(timeout = 60.seconds) {
        val stream = assertIs<OpenResult.Opened>(port.open(CameraSelector.ByFacing(CameraFacing.Front), constraints)).stream as BrowserCameraStream
        assertTrue(stream.awaitFirstFrame())
        mirror(stream.element, true)
        assertEquals("scaleX(-1)", transformOf(stream.element))
        stream.stop()
    }

    @Test
    fun theScreenIsThePreferredRouteOfTheBrowserCamera() = runTest(timeout = 60.seconds) {
        val camera = stapel.ui.BrowserCamera(stapel.image.ImageTranscoder.Passthrough, screen = CaptureScreenRoute())
        assertTrue(camera.isCameraAvailable, "a desktop browser with getUserMedia has a camera through the screen")
        val stream = assertIs<OpenResult.Opened>(port.open(CameraSelector.ByFacing(CameraFacing.Back), constraints)).stream
        assertTrue(stream.awaitFirstFrame())
        val picked = assertNotNull(stream.grab()).toPickedImage()
        stream.stop()
        assertTrue(picked.preview.orEmpty().startsWith("blob:"), "preview: ${picked.preview}")
        assertEquals(CapturedPhoto.JPEG, picked.source.contentType)
    }

    @Test
    fun aFrontCameraPhotoIsSavedUnmirroredAndItsCanvasReleased() = runTest(timeout = 60.seconds) {
        script("canvas", 0)
        val stream = assertIs<OpenResult.Opened>(port.open(CameraSelector.ByFacing(CameraFacing.Front), constraints)).stream as BrowserCameraStream
        assertTrue(stream.awaitFirstFrame())
        mirror(stream.element, true)
        assertEquals("scaleX(-1)", transformOf(stream.element), "the preview is mirrored, as the screen shows a front camera")
        val photo = assertNotNull(stream.grab())
        assertEquals("0x0", stream.grabCanvasSize, "the grab's canvas gives its pixels back")
        stream.stop()
        val (left, right) = halves(photo.bytes.toInt8Array()).await<JsString>().toString().split('|').map { it.split(',').map(String::toInt) }
        assertTrue(left[0] > 200 && left[1] < 60 && left[2] < 60, "red stays on the left of the saved photo: $left")
        assertTrue(right[2] > 200 && right[0] < 60 && right[1] < 60, "blue stays on the right: $right")
    }

    @Test
    fun deviceJsonIsParsedTolerantly() {
        assertEquals(
            listOf(CameraDevice("a", "Back Camera", CameraFacing.Back), CameraDevice("b", "", CameraFacing.Unknown)),
            parseDevices("""[{"id":"a","label":"Back Camera","facing":"back"},{"id":"b","label":"","facing":""},{"label":"no id"}]"""),
        )
        assertEquals(emptyList(), parseDevices("not json"))
    }
}
