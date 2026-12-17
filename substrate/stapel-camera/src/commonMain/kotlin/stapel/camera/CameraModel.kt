package stapel.camera

import androidx.compose.runtime.Immutable
import kotlinx.io.Buffer
import stapel.image.ImageSource
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionScenario
import stapel.permissions.ScenarioPurpose
import stapel.permissions.camera.Camera
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Which way a camera looks. */
public enum class CameraFacing {
    /** At the person (selfie camera); its preview is mirrored, its photo is not. */
    Front,

    /** Away from the person (the main camera of a phone). */
    Back,

    /** Not reported (most desktop webcams, external cameras). */
    Unknown,

    ;

    /** Lower-case wire name (`front`, `back`, `unknown`): analytics props and stored choices. */
    public val wire: String get() = name.lowercase()
}

/**
 * One camera as the platform lists it. Labels and ids exist only after the camera was granted (the
 * browser hides them before), may be localised, and ids may change between visits (Safari): never
 * persist an id; a remembered choice is the [label] plus [facing] ([CameraMemory]).
 *
 * @property id the platform's device id, stable for this page or process only.
 * @property label the name the platform gives it ("Back Ultra Wide Camera"), possibly empty.
 * @property facing which way it looks, as reported or derived from the label.
 */
@Immutable
public data class CameraDevice(val id: String, val label: String, val facing: CameraFacing)

/**
 * Why the in-app camera cannot be used. Every value means the same thing to a caller: use the system
 * camera instead (`<input type=file capture>` on the web). The capture screen has already explained it
 * to the person, so the caller shows no error of its own.
 */
public enum class CaptureFailure {
    /** The platform has no camera API (no `navigator.mediaDevices.getUserMedia`, a non-browser target). */
    Unsupported,

    /** The page is not a secure context (http on a non-local host): browsers refuse camera access. */
    InsecureContext,

    /** The person, the browser's site settings or a policy refused the camera. */
    Denied,

    /** No camera is connected, or none matches. */
    NoCamera,

    /** The camera is in use by another app or failed in its driver. */
    InUse,

    /** The system prompt or the camera did not answer in time. */
    Timeout,

    /** The camera stopped while in use (unplugged, taken by a call) and could not be started again. */
    Interrupted,

    /** Anything else the platform reported. */
    Error,

    ;

    /** Lower-case wire name (`denied`, `no_camera`, …): the analytics prop and the string key. */
    public val wire: String
        get() = when (this) {
            Unsupported -> "unsupported"
            InsecureContext -> "insecure_context"
            Denied -> "denied"
            NoCamera -> "no_camera"
            InUse -> "in_use"
            Timeout -> "timeout"
            Interrupted -> "interrupted"
            Error -> "error"
        }
}

/** What a capture is for. Only [Photo] exists; video is a later, additive mode. */
public enum class CaptureMode {
    /** A still photo: the white shutter. */
    Photo,
}

/** The permission scenarios of the in-app camera (their prompt copy defaults to the camera kind's). */
public object CameraScenarios {
    /** Taking a photo in the app: essential (the person pressed a camera button). */
    public val Photo: PermissionScenario = PermissionScenario("camera.capture.photo", PermissionKind.Camera, ScenarioPurpose.Essential)
}

/**
 * One photo request.
 *
 * @property facing the camera to start with; null: the one chosen last time ([CameraMemory]), else [CameraFacing.Back].
 * @property maxEdge the longest side of the saved photo in pixels; a larger frame is scaled down.
 * @property jpegQuality the JPEG quality, 0..1.
 * @property idealWidth the stream width asked of the camera (an ideal, not a demand).
 * @property idealHeight the stream height asked of the camera.
 * @property scenario the permission scenario whose copy the rationale shows.
 * @property explain false: no rationale before the system prompt.
 * @property promptTimeout how long the system prompt may stay unanswered.
 * @property startTimeout how long a granted camera may take to deliver its first frame.
 * @property reviewIdleStop how long the photo under review may stay on screen before the camera behind it is
 *   turned off (the indicator goes out; "Retake" opens it again).
 * @property systemCameraOnDecline true: "Not now" on the rationale ends in [PhotoCaptureResult.SystemCamera] (the
 *   caller opens the system camera inside that tap) instead of a cancel. `CaptureScreenRoute` sets it when the
 *   camera seam has a next route.
 */
@Immutable
public data class PhotoRequest(
    val facing: CameraFacing? = null,
    val maxEdge: Int = 1920,
    val jpegQuality: Double = 0.92,
    val idealWidth: Int = 1920,
    val idealHeight: Int = 1080,
    val scenario: PermissionScenario = CameraScenarios.Photo,
    val explain: Boolean = true,
    val promptTimeout: Duration = 60.seconds,
    val startTimeout: Duration = 10.seconds,
    val reviewIdleStop: Duration = REVIEW_IDLE_STOP,
    val systemCameraOnDecline: Boolean = false,
) {
    init {
        require(maxEdge > 0) { "maxEdge must be positive, got $maxEdge" }
        require(jpegQuality in 0.0..1.0) { "jpegQuality must be within 0..1, got $jpegQuality" }
    }

    /** Defaults. */
    public companion object {
        /** The camera behind a photo under review is turned off after this long: 15 s. */
        public val REVIEW_IDLE_STOP: Duration = 15.seconds
    }
}

/**
 * A photo taken in the app: JPEG bytes, upright as the person saw the scene (orientation is in the
 * pixels; no EXIF, so no location), never mirrored (a front-camera preview is mirrored, the photo is not).
 *
 * @property bytes the JPEG file.
 * @property width pixel width.
 * @property height pixel height.
 * @property facing the camera it came from.
 * @property mimeType always `image/jpeg`.
 */
@Immutable
public class CapturedPhoto(
    public val bytes: ByteArray,
    public val width: Int,
    public val height: Int,
    public val facing: CameraFacing,
    public val mimeType: String = JPEG,
) {
    /** The photo as an upload source (`stapel-image`), named `camera-<w>x<h>.jpg`. */
    public fun toImageSource(): ImageSource =
        ImageSource("camera-${width}x$height.jpg", mimeType, bytes.size.toLong()) { Buffer().apply { write(bytes) } }

    /** Debug form. */
    override fun toString(): String = "CapturedPhoto(${width}x$height, ${bytes.size} bytes, $facing)"

    /** Constants. */
    public companion object {
        /** The photo's media type. */
        public const val JPEG: String = "image/jpeg"
    }
}

/** How a photo capture ended. */
public sealed interface PhotoCaptureResult {
    /**
     * The person took a photo and chose to use it.
     *
     * @property photo the photo.
     */
    public data class Captured(val photo: CapturedPhoto) : PhotoCaptureResult

    /** The person closed the camera (close button, Esc, back, "not now" on the rationale without a system camera). */
    public data object Cancelled : PhotoCaptureResult

    /**
     * The person chose the system camera over the in-app one ("Not now" on the rationale with
     * [PhotoRequest.systemCameraOnDecline]): open it now, inside this tap. Nothing was asked of the platform.
     */
    public data object SystemCamera : PhotoCaptureResult

    /**
     * The in-app camera cannot be used: open the system camera instead, without an error of your own
     * (the screen explained it, or nothing was shown when [reason] was known before it opened).
     *
     * @property reason why.
     */
    public data class Fallback(val reason: CaptureFailure) : PhotoCaptureResult
}
