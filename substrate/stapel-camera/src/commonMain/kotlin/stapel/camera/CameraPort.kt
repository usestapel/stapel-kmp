package stapel.camera

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.Flow

/** What the platform knows about the camera permission without asking. */
public enum class CameraPermission {
    /** Granted (or granted earlier in this page): open without a rationale. */
    Granted,

    /** Refused for good: opening fails at once, no prompt can appear. */
    Denied,

    /** Not decided: opening shows the system prompt. */
    Prompt,

    /** The platform does not say (Safari without the Permissions API answer): treat as [Prompt]. */
    Unknown,
}

/**
 * Which camera to open.
 *
 * - [ByFacing]: the platform's choice for a direction (`facingMode: {ideal}` in a browser); on an iPhone
 *   this is the default wide back camera, not the ultra wide or the telephoto.
 * - [ById]: exactly this device (after the picker or a remembered choice).
 */
public sealed interface CameraSelector {
    /**
     * The platform's camera looking this way.
     *
     * @property facing the direction; [CameraFacing.Unknown] asks for any camera.
     */
    public data class ByFacing(val facing: CameraFacing) : CameraSelector

    /**
     * Exactly this device.
     *
     * @property device the device.
     */
    public data class ById(val device: CameraDevice) : CameraSelector
}

/**
 * The stream size and photo encoding asked of the platform.
 *
 * @property idealWidth ideal stream width.
 * @property idealHeight ideal stream height.
 * @property maxEdge longest side of the photo.
 * @property jpegQuality JPEG quality, 0..1.
 */
public data class CaptureConstraints(val idealWidth: Int, val idealHeight: Int, val maxEdge: Int, val jpegQuality: Double)

/** The answer to [CameraPort.open]. */
public sealed interface OpenResult {
    /**
     * A live stream.
     *
     * @property stream the stream; the session stops it.
     */
    public class Opened(public val stream: CameraStream) : OpenResult

    /**
     * Not opened.
     *
     * @property failure why.
     * @property overconstrained the selector named a device that is not there (retry by facing).
     */
    public data class Failed(val failure: CaptureFailure, val overconstrained: Boolean = false) : OpenResult
}

/**
 * The platform half of the camera: small enough to fake in a unit test. The browser's is
 * `getUserMedia`; other targets answer [CaptureFailure.Unsupported] from [unavailable].
 *
 * Contract every implementation keeps:
 * - [open] is cancellable; a stream that arrives after its caller was cancelled is stopped at once, so a
 *   timeout never leaves a camera on;
 * - [CameraStream.stop] stops every track and is idempotent.
 */
public interface CameraPort {
    /** Null when the camera can be tried; else why not, known without asking (no API, insecure page). */
    public fun unavailable(): CaptureFailure?

    /** The permission as far as the platform tells without a prompt. */
    public suspend fun permission(): CameraPermission

    /**
     * Opens [selector] with [constraints]: the system prompt appears here when the permission is not
     * decided. Call it from the person's gesture (the session starts it undispatched).
     */
    public suspend fun open(selector: CameraSelector, constraints: CaptureConstraints): OpenResult

    /** The cameras, with labels when the camera was granted; empty when none or unknown. */
    public suspend fun devices(): List<CameraDevice>

    /** True while the page or app is visible; emits on every change (the browser's `visibilitychange`, `pagehide`). */
    public val visible: Flow<Boolean>
}

/** One open camera stream. */
public interface CameraStream {
    /** The device the platform opened, when it says. */
    public val device: CameraDevice?

    /** True while every track is live. */
    public val live: Boolean

    /** Waits for the first decoded frame; false when the stream ended first. */
    public suspend fun awaitFirstFrame(): Boolean

    /** Emits once when the stream ends without [stop] (unplugged, taken by a call). */
    public val ended: Flow<Unit>

    /** The current frame as a photo (scaled to the constraints' max edge, unmirrored), or null when it failed. */
    public suspend fun grab(): CapturedPhoto?

    /** Stops every track; safe to call twice. */
    public fun stop()

    /**
     * Draws the live picture filling [modifier]'s bounds (cropped to fill), mirrored when [mirrored];
     * [hidden] keeps it composed (and running) but invisible, for anything drawn in its place.
     */
    @Composable
    public fun Preview(mirrored: Boolean, hidden: Boolean, modifier: Modifier)
}

/** The camera of this platform: the browser's `getUserMedia` on the web; unsupported elsewhere. */
public expect fun platformCameraPort(): CameraPort

/** A port with no camera: [unavailable] is [CaptureFailure.Unsupported]. */
public object UnsupportedCameraPort : CameraPort {
    override fun unavailable(): CaptureFailure = CaptureFailure.Unsupported

    override suspend fun permission(): CameraPermission = CameraPermission.Unknown

    override suspend fun open(selector: CameraSelector, constraints: CaptureConstraints): OpenResult =
        OpenResult.Failed(CaptureFailure.Unsupported)

    override suspend fun devices(): List<CameraDevice> = emptyList()

    override val visible: Flow<Boolean> get() = kotlinx.coroutines.flow.flowOf(true)
}
