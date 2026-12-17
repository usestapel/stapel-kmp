package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toInt8Array
import stapel.image.ImageSource
import stapel.image.ImageTranscoder

/**
 * The browser's camera behind [StapelCamera]: what an app provides as [LocalStapelCamera] in its web build.
 * A [RoutedCamera] over [screen] (the in-app capture screen `stapel-camera` provides, when given) and then
 * [BrowserCaptureInput], the system camera through a file input. Without a screen, a phone browser gets its
 * native camera and a desktop browser gets no camera ([isCameraAvailable] false: there a file input only opens
 * a file dialog). With a screen, a desktop gets the webcam, and a phone falls back to the native camera when the
 * screen's `getUserMedia` is missing, refused or too slow.
 *
 * @param transcoder the app's codec (`PlatformImageTranscoder` of `stapel-image-codec`): every capture is
 *   normalised by it ([normalizeCapture]); a re-encoded capture's preview is a `blob:` URL of the prepared bytes
 *   and the taken picture's URL is revoked, so the page does not hold the full-size original.
 * @param screen the preferred route, or null.
 * @param input the system camera route (a test or an app may force its availability).
 */
public class BrowserCamera(
    transcoder: ImageTranscoder,
    screen: CameraRoute? = null,
    input: BrowserCaptureInput = BrowserCaptureInput(),
) : StapelCamera {
    private val routed = RoutedCamera(listOfNotNull(screen, input), transcoder, BlobPreview)

    override val isCameraAvailable: Boolean get() = routed.isCameraAvailable

    @Composable
    override fun rememberPhotoCapture(request: PhotoCaptureRequest, onCaptured: (PickedImage?) -> Unit): () -> Unit =
        routed.rememberPhotoCapture(request, onCaptured)
}

/**
 * The system camera of a phone browser: a hidden `<input type="file" capture="environment">` accepting pictures
 * (`capture="user"` for [CameraFacing.Front]) clicked inside the tap that launched it. iOS Safari and Android
 * browsers open their camera app; the picture comes back as a file (iOS hands a JPEG, an Android camera app its
 * own JPEG with EXIF). The file's metadata (EXIF, possibly GPS) arrives as the camera wrote it; the
 * [RoutedCamera]'s normalisation drops it with the re-encode.
 *
 * The launcher must run synchronously in the click handler: iOS opens a file input only during the gesture's
 * transient activation, so nothing may be awaited between the tap and the click (no permission check, no
 * coroutine hop). Launched outside a gesture it answers null at once and reports a canon violation instead of
 * leaving an input that never answers ([openFileDialog]). A desktop browser ignores `capture` and shows a file
 * dialog, so the route is [available] only where `capture` works.
 *
 * @param available whether `capture` opens a camera here; by default from the browser ([browserCaptureWorks]).
 */
public class BrowserCaptureInput(override val available: Boolean = browserCaptureWorks()) : CameraRoute {
    @Composable
    override fun rememberLauncher(request: PhotoCaptureRequest, fallback: CameraFallback?, onResult: (PickedImage?) -> Unit): () -> Unit {
        val latest by rememberUpdatedState(onResult)
        val scope = rememberCoroutineScope()
        return remember(request, scope) { { open(request, scope) { latest(it) } } }
    }

    /** Opens the camera input for [request]; [onResult] runs in [scope] once the file is read (null on cancel). */
    internal fun open(request: PhotoCaptureRequest, scope: CoroutineScope, onResult: (PickedImage?) -> Unit) {
        openFileDialog(ACCEPT, false, captureAttribute(request.facing)) { files ->
            scope.launch { onResult(readPicked(files).firstOrNull()) }
        }
    }
}

private const val ACCEPT = "image/*"

/** A `blob:` URL of the prepared bytes; revokes the taken picture's `blob:` URL. */
internal object BlobPreview : CapturePreview {
    override suspend fun of(prepared: ImageSource, taken: String?): String? {
        val buffer = Buffer()
        prepared.open().use { raw -> while (raw.readAtMostTo(buffer, 64L * 1024) >= 0) continue }
        val url = blobUrl(buffer.readByteArray().toInt8Array(), prepared.contentType ?: "image/jpeg")
        if (taken != null && taken.startsWith("blob:")) revokeUrl(taken)
        return url
    }
}

@JsFun("(bytes, type) => URL.createObjectURL(new Blob([bytes], { type: type }))")
private external fun blobUrl(bytes: Int8Array, type: String): String

@JsFun("(url) => URL.revokeObjectURL(url)")
private external fun revokeUrl(url: String)

/** The `capture` attribute for [facing]. */
internal fun captureAttribute(facing: CameraFacing): String = when (facing) {
    CameraFacing.Back -> "environment"
    CameraFacing.Front -> "user"
}

/** Whether this browser opens a camera for a file input with `capture`: a phone or tablet browser. */
public fun browserCaptureWorks(): Boolean = captureWorks(uaMobileHint(), userAgent(), maxTouchPoints())

/**
 * The rule behind [browserCaptureWorks]: `capture` is honoured by mobile browsers only. Chromium's
 * `navigator.userAgentData.mobile` says so for phones; an Android tablet still names Android in its user agent;
 * iOS and iPadOS browsers are WebKit (an iPad asks for the desktop site as "Macintosh" with touch points).
 */
internal fun captureWorks(mobileHint: Boolean?, userAgent: String, maxTouchPoints: Int): Boolean =
    mobileHint == true ||
        MOBILE_AGENT.containsMatchIn(userAgent) ||
        (userAgent.contains("Macintosh") && maxTouchPoints > 1)

private val MOBILE_AGENT = Regex("Android|iPhone|iPad|iPod", RegexOption.IGNORE_CASE)

@JsFun("() => { const d = navigator.userAgentData; return d && typeof d.mobile === 'boolean' ? (d.mobile ? 1 : 0) : -1; }")
private external fun uaMobileFlag(): Int

private fun uaMobileHint(): Boolean? = when (uaMobileFlag()) {
    1 -> true
    0 -> false
    else -> null
}

@JsFun("() => navigator.userAgent || ''")
private external fun userAgent(): String

@JsFun("() => navigator.maxTouchPoints || 0")
private external fun maxTouchPoints(): Int
