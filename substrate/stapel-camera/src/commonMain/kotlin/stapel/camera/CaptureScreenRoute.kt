package stapel.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import stapel.permissions.PermissionPromptStore
import stapel.ui.CameraFallback
import stapel.ui.CameraFallbackReason
import stapel.ui.CameraRoute
import stapel.ui.PhotoCaptureRequest
import stapel.ui.PickedImage

/**
 * The capture screen as a route of `stapel-ui`'s camera seam: the preferred way to take a photo in a
 * browser, before the system camera input. In the app: `LocalStapelCamera provides
 * BrowserCamera(transcoder, screen = CaptureScreenRoute())`.
 *
 * - [available] is synchronous: the platform can try a camera ([CameraPort.unavailable] is null).
 * - A photo reaches the seam as a [PickedImage] (JPEG, a `blob:` preview in the browser); the seam's
 *   `RoutedCamera` normalises it to the request's policy. Close is null.
 * - A failure the screen explained ends with the person's tap on "Use the system camera instead", which
 *   opens the next route through [CameraFallback] inside that tap; without a next route it is null.
 * - "Not now" on our rationale does not end with no photo: with a next route it opens the system camera inside
 *   that tap ([CameraFallbackReason.Chosen]); without one it is a close (null).
 *
 * @param port the platform camera.
 * @param memory where the last chosen camera is kept.
 * @param request the capture's stream and photo settings; its facing is replaced by the seam request's.
 * @param promptStore the permissions layer's store, where the camera's answer is written once `getUserMedia`
 *   settles (so a later camera ask elsewhere shows the right step). Pass the app's single store instance (the one
 *   its `Permissions` / `SystemPermissions` use); the default is the platform's store (the browser's
 *   `localStorage` record, which another store instance reads on its next load), null writes nothing.
 */
@Stable
public class CaptureScreenRoute(
    private val port: CameraPort = platformCameraPort(),
    private val memory: CameraMemory = CameraMemory.InPage,
    private val request: PhotoRequest = PhotoRequest(),
    private val promptStore: PermissionPromptStore? = platformCameraPromptStore(),
) : CameraRoute {
    /** True when the platform can try a camera here ([CameraPort.unavailable] is null), known without asking. */
    override val available: Boolean get() = port.unavailable() == null

    /**
     * The launcher of the capture screen for [request] (its facing first): a photo goes to [onResult] as a
     * [PickedImage], a close as null, and the failure panel's tap opens [fallback] (null without one: [onResult]
     * gets null).
     */
    @Composable
    override fun rememberLauncher(request: PhotoCaptureRequest, fallback: CameraFallback?, onResult: (PickedImage?) -> Unit): () -> Unit {
        val latestFallback by rememberUpdatedState(fallback)
        val latestResult by rememberUpdatedState(onResult)
        val hasFallback = fallback != null
        val photoRequest = remember(request, hasFallback) {
            this.request.copy(facing = facingOf(request.facing), systemCameraOnDecline = hasFallback)
        }
        return rememberCaptureScreen(photoRequest, port, memory, promptStore) { result ->
            when (result) {
                is PhotoCaptureResult.Captured -> latestResult(result.photo.toPickedImage())
                PhotoCaptureResult.Cancelled -> latestResult(null)
                is PhotoCaptureResult.Fallback -> latestFallback?.open(fallbackReasonOf(result.reason)) ?: latestResult(null)
                PhotoCaptureResult.SystemCamera -> latestFallback?.open(CameraFallbackReason.Chosen) ?: latestResult(null)
            }
        }
    }
}

/** The permissions layer's store of this platform: the browser's `localStorage` record; null elsewhere. */
internal expect fun platformCameraPromptStore(): PermissionPromptStore?

/** The seam's facing as this module's. */
internal fun facingOf(facing: stapel.ui.CameraFacing): CameraFacing = when (facing) {
    stapel.ui.CameraFacing.Back -> CameraFacing.Back
    stapel.ui.CameraFacing.Front -> CameraFacing.Front
}

/** The seam's fallback reason of a [CaptureFailure]. */
internal fun fallbackReasonOf(failure: CaptureFailure): CameraFallbackReason = when (failure) {
    CaptureFailure.Unsupported, CaptureFailure.InsecureContext, CaptureFailure.NoCamera -> CameraFallbackReason.NoCamera
    CaptureFailure.Denied -> CameraFallbackReason.Denied
    CaptureFailure.Timeout -> CameraFallbackReason.TimedOut
    CaptureFailure.InUse, CaptureFailure.Interrupted, CaptureFailure.Error -> CameraFallbackReason.Failed
}

/** The photo as the picker seam's picture: the JPEG source, a preview the image loader draws at once. */
public fun CapturedPhoto.toPickedImage(): PickedImage = PickedImage(toImageSource(), previewUrlOf(this), width, height)

/** A source the app's image loader draws at once (a `blob:` URL in the browser), or null. */
internal expect fun previewUrlOf(photo: CapturedPhoto): String?
