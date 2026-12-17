package stapel.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.await
import org.khronos.webgl.toByteArray
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import stapel.image.ImageTranscoder
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The browser's system camera route on synthetic `File`s. The camera app cannot be opened headless: the route's
 * `<input type="file" capture>` is found in the page and handed a file through a `DataTransfer`, then its
 * `change` / `cancel` event is dispatched, which is what the camera app does when it returns.
 */
class BrowserCameraTest {
    @BeforeTest
    fun insideAGesture() = inAGesture()

    @AfterTest
    fun restore() = restoreFileDialogs()

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)

    @Test
    fun theBackCameraIsAFileInputWithEnvironmentCaptureForOnePicture() = runTest {
        val taken = CompletableDeferred<PickedImage?>()
        BrowserCaptureInput(available = true).open(PhotoCaptureRequest(), this) { taken.complete(it) }
        assertEquals("image/*|environment|false", cameraInputState())
        handCameraFiles(cameraFiles(cameraFile(jpeg, "image.jpg", "image/jpeg"), cameraFile(byteArrayOf(9), "b.jpg", "image/jpeg")))
        val picture = taken.await()!!
        assertEquals("image.jpg", picture.source.fileName)
        assertEquals("image/jpeg", picture.source.contentType)
        assertContentEquals(jpeg, Buffer().apply { picture.source.open().readAtMostTo(this, 1 shl 20) }.readByteArray())
        assertTrue(picture.preview!!.startsWith("blob:"))
        assertEquals(0, cameraInputCount(), "the input leaves the page")
    }

    @Test
    fun theFrontCameraAsksForTheUserFacingCaptureAndACancelAnswersNull() = runTest {
        val taken = CompletableDeferred<PickedImage?>()
        BrowserCaptureInput(available = true).open(PhotoCaptureRequest(CameraFacing.Front), this) { taken.complete(it) }
        assertEquals("image/*|user|false", cameraInputState())
        cancelCameraInput()
        assertNull(taken.await())
        assertEquals(0, cameraInputCount())
    }

    @Test
    fun aReencodedCapturesPreviewIsABlobOfThePreparedBytesAndTheTakenOneIsReleased() = runTest {
        val taken = cameraObjectUrl(cameraNewFile(cameraBytes(jpeg), "big.jpg", "image/jpeg"))
        val small = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 7, 7)
        val url = BlobPreview.of(stapel.image.ImageSource("image.jpg", "image/jpeg", 4) { Buffer().apply { write(small) } }, taken)!!
        assertTrue(url.startsWith("blob:") && url != taken)
        assertContentEquals(small, cameraFetchBytes(url).await<org.khronos.webgl.Int8Array>().toByteArray())
        assertFalse(cameraFetchOk(taken).await<JsBoolean>().toBoolean(), "the full-size original is revoked")
    }

    @Test
    fun captureWorksOnPhonesAndTabletsOnly() {
        val desktopChrome = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        val windows = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        val iphone = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Mobile/15E148 Safari/604.1"
        val ipadDesktopSite = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Safari/605.1.15"
        val androidTablet = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        assertFalse(captureWorks(false, desktopChrome, 0), "a desktop file dialog is not a camera")
        assertFalse(captureWorks(false, windows, 10), "a touch laptop's Chrome ignores capture")
        assertFalse(captureWorks(null, ipadDesktopSite.replace("Version/18.2 ", ""), 0), "a Mac Safari has no touch points")
        assertTrue(captureWorks(null, iphone, 5))
        assertTrue(captureWorks(null, ipadDesktopSite, 5), "an iPad asks for the desktop site as a Mac with touch")
        assertTrue(captureWorks(false, androidTablet, 10), "an Android tablet is not 'mobile' to Chromium but has the camera")
        assertTrue(captureWorks(true, "", 0), "Chromium's mobile hint")
    }

    @Test
    fun aDesktopBrowserWithoutAScreenOffersNoCamera() {
        assertFalse(BrowserCamera(ImageTranscoder.Passthrough, input = BrowserCaptureInput(available = false)).isCameraAvailable)
        assertTrue(BrowserCamera(ImageTranscoder.Passthrough, input = BrowserCaptureInput(available = true)).isCameraAvailable)
        assertEquals(browserCaptureWorks(), BrowserCaptureInput().available, "the default reads the browser")
    }
}

private fun cameraBytes(bytes: ByteArray): JsAny {
    val array = cameraInt8Array(bytes.size)
    bytes.forEachIndexed { i, b -> cameraSetByte(array, i, b) }
    return array
}

private fun cameraFile(bytes: ByteArray, name: String, type: String): JsAny = cameraNewFile(cameraBytes(bytes), name, type)

@JsFun("(f) => URL.createObjectURL(f)")
private external fun cameraObjectUrl(file: JsAny): String

@JsFun("(u) => fetch(u).then((r) => r.arrayBuffer()).then((b) => new Int8Array(b))")
private external fun cameraFetchBytes(url: String): kotlin.js.Promise<org.khronos.webgl.Int8Array>

@JsFun("(u) => fetch(u).then(() => true, () => false)")
private external fun cameraFetchOk(url: String): kotlin.js.Promise<JsBoolean>

private fun cameraFiles(vararg f: JsAny): JsAny {
    val list = cameraNewArray()
    f.forEach { cameraPush(list, it) }
    return cameraTransfer(list)
}

@JsFun("(n) => new Int8Array(n)")
private external fun cameraInt8Array(size: Int): JsAny

@JsFun("(a, i, b) => { a[i] = b; }")
private external fun cameraSetByte(array: JsAny, index: Int, value: Byte)

@JsFun("(bytes, name, type) => new File([bytes], name, { type: type })")
private external fun cameraNewFile(bytes: JsAny, name: String, type: String): JsAny

@JsFun("() => []")
private external fun cameraNewArray(): JsAny

@JsFun("(a, x) => { a.push(x); }")
private external fun cameraPush(array: JsAny, item: JsAny)

@JsFun("(list) => { const t = new DataTransfer(); list.forEach((f) => t.items.add(f)); return t; }")
private external fun cameraTransfer(list: JsAny): JsAny

@JsFun(
    """() => { const i = document.querySelector('input[data-stapel-image-picker]');
        return i.accept + '|' + i.getAttribute('capture') + '|' + i.multiple; }""",
)
private external fun cameraInputState(): String

@JsFun("() => document.querySelectorAll('input[data-stapel-image-picker]').length")
private external fun cameraInputCount(): Int

@JsFun(
    """(t) => { const i = document.querySelector('input[data-stapel-image-picker]'); i.files = t.files;
        i.dispatchEvent(new Event('change')); }""",
)
private external fun handCameraFiles(transfer: JsAny)

@JsFun("() => document.querySelector('input[data-stapel-image-picker]').dispatchEvent(new Event('cancel'))")
private external fun cancelCameraInput()
