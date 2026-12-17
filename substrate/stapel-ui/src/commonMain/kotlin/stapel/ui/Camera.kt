package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.ImageTranscoder
import stapel.image.KeepReason
import stapel.image.PrepareOutcome
import stapel.runtime.Analytics
import stapel.runtime.track

/** Which camera a capture asks for first. */
public enum class CameraFacing {
    /** The back (world-facing) camera: documents, things, places. */
    Back,

    /** The front (selfie) camera: avatars. A front capture is saved unmirrored (as others see the person). */
    Front,
}

/**
 * What a photo capture asks for.
 *
 * @property facing the camera to open first (a route may let the person switch).
 * @property policy how the picture is normalised on its way out ([normalizeCapture]): orientation applied,
 *   fitted into the policy's box, re-encoded as JPEG at its quality. [DownscalePolicy.Capture] (4096, JPEG 0.92)
 *   by default, which keeps a 12 MP phone photo at full size (~100 MB of decoded pixels at the peak in a browser's
 *   wasm heap, a 3–5 MB upload). For chat-like uploads pass [DownscalePolicy.FullHd] (1920 × 1080, decoded
 *   subsampled), or [DownscalePolicy.Avatar] for a profile picture.
 */
@Immutable
public class PhotoCaptureRequest(
    public val facing: CameraFacing = CameraFacing.Back,
    public val policy: DownscalePolicy = DownscalePolicy.Capture,
) {
    /** Debug form. */
    override fun toString(): String = "PhotoCaptureRequest($facing, $policy)"
}

/**
 * The camera seam, next to [StapelImagePicker]: a brick asks for a photo without knowing the platform, and
 * gets the picker's own [PickedImage] (so the upload code is the same for both). The app provides one through
 * [LocalStapelCamera]; the default, [None], offers nothing, and a caller then shows no camera control at all —
 * never a button that does nothing. In the browser `BrowserCamera` (wasmJs) is the implementation; on Android,
 * iOS and desktop the library provides none yet (an app plugs its own system camera in as a [CameraRoute] of a
 * [RoutedCamera], or implements this interface).
 */
@Stable
public interface StapelCamera {
    /** False: no camera can be offered here (hide the camera option; a file dialog is not a camera). */
    public val isCameraAvailable: Boolean

    /**
     * Remembers a launcher: calling it takes one photo as [request] asks; [onCaptured] receives the normalised
     * picture, or null when the person cancels. Call it from a click only, synchronously: a browser opens its
     * camera only inside the person's gesture (iOS Safari refuses a file input clicked after an `await`).
     */
    @Composable
    public fun rememberPhotoCapture(request: PhotoCaptureRequest, onCaptured: (PickedImage?) -> Unit): () -> Unit

    /** No camera: offers nothing. */
    public object None : StapelCamera {
        override val isCameraAvailable: Boolean get() = false

        @Composable
        override fun rememberPhotoCapture(request: PhotoCaptureRequest, onCaptured: (PickedImage?) -> Unit): () -> Unit = NOTHING
    }
}

private val NOTHING: () -> Unit = {}

/** The camera of the subtree; [StapelCamera.None] unless the app provides one. */
public val LocalStapelCamera: ProvidableCompositionLocal<StapelCamera> = staticCompositionLocalOf { StapelCamera.None }

/**
 * A launcher for one photo from [camera], or null when it offers none (hide the control). [onCaptured] gets the
 * normalised picture or null on cancel. Call the launcher from a click only (see [StapelCamera.rememberPhotoCapture]).
 */
@Composable
public fun rememberPhotoCapture(
    facing: CameraFacing = CameraFacing.Back,
    policy: DownscalePolicy = DownscalePolicy.Capture,
    camera: StapelCamera = LocalStapelCamera.current,
    onCaptured: (PickedImage?) -> Unit,
): (() -> Unit)? {
    val request = remember(facing, policy) { PhotoCaptureRequest(facing, policy) }
    val launch = camera.rememberPhotoCapture(request, onCaptured)
    return if (camera.isCameraAvailable) launch else null
}

/**
 * Why a [CameraRoute] handed the capture over to the next route.
 *
 * @property wire the analytics value (`reason` of [StapelUiEvents.CameraFellBack]).
 */
public enum class CameraFallbackReason(public val wire: String) {
    /** The platform has no camera API here (no `getUserMedia`, an insecure origin). */
    NoCamera("no_camera"),

    /** The person or a policy refused the camera. */
    Denied("denied"),

    /** The camera did not start in time. */
    TimedOut("timeout"),

    /** The camera failed while starting or running. */
    Failed("error"),

    /** The person chose the system camera themselves (the route's "System camera" action). */
    Chosen("chosen"),
}

/**
 * The next route of a [RoutedCamera], as a route holds it. Only a [RoutedCamera] makes one: a route never
 * builds its own way out. Wire it to a control of the route's own UI with [onClick] ("Use the system camera
 * instead"), or call [open] synchronously inside such a click: the next route may be a browser file input,
 * which opens only inside the person's gesture. Opened outside a gesture, the browser's file input ends at once
 * with no picture and reports a canon violation (a test fails; an app logs one `stapel.canon` line).
 */
public class CameraFallback internal constructor(private val next: (CameraFallbackReason) -> Unit) {
    /** Opens the next route now, recording [reason]; call it only inside a click handler. */
    public fun open(reason: CameraFallbackReason) {
        next(reason)
    }

    /** The click handler of a control that opens the next route with [reason]: pass it as the control's `onClick`. */
    public fun onClick(reason: CameraFallbackReason): () -> Unit = { next(reason) }
}

/**
 * One way of taking a photo — the extension point of [RoutedCamera]. A route answers raw pictures; the
 * [RoutedCamera] normalises them. `stapel-camera` registers its in-app capture screen as the first route of the
 * browser camera (`BrowserCamera(transcoder, screen = …)`), the system camera input staying the fallback.
 */
@Stable
public interface CameraRoute {
    /**
     * Whether this route can run here at all, known synchronously (for example: `getUserMedia` exists on a secure
     * origin; a touch browser honours `capture`). A route that is not available is skipped without a gesture.
     */
    public val available: Boolean

    /**
     * Remembers the launcher of this route. [onResult] gets the picture as taken (null on cancel). [fallback] is
     * the next available route, or null when there is none: a route that fails after it started (denied, timed
     * out) shows its own action whose click opens it ([CameraFallback.onClick]), never automatically.
     */
    @Composable
    public fun rememberLauncher(request: PhotoCaptureRequest, fallback: CameraFallback?, onResult: (PickedImage?) -> Unit): () -> Unit
}

/**
 * A [StapelCamera] over [routes] in order of preference: the first available route launches; each route gets
 * the next available one as its [CameraFallback] (recorded as [StapelUiEvents.CameraFellBack]); every picture
 * goes through [normalizeCapture] with [transcoder] before it reaches the caller. [isCameraAvailable] is true
 * when any route is available. A transcoder that throws costs the photo, not the app: the caller gets null
 * ([StapelUiEvents.CameraNormalizeFailed]); a caller that leaves composition while a picture is normalised gets
 * nothing (the work is cancelled with its scope).
 *
 * @param transcoder the app's codec (`stapel-image-codec`'s `PlatformImageTranscoder`): applies the EXIF
 *   orientation, fits the request's policy box and re-encodes with no metadata. `ImageTranscoder.Passthrough`
 *   hands pictures over as taken.
 * @param previewOf makes a preview of a re-encoded capture ([CapturePreview]); null keeps the taken picture's.
 */
public class RoutedCamera(
    private val routes: List<CameraRoute>,
    private val transcoder: ImageTranscoder,
    private val previewOf: CapturePreview? = null,
) : StapelCamera {
    override val isCameraAvailable: Boolean get() = routes.any { it.available }

    /** The index of the route a launch opens first, or null when none is available. */
    internal fun firstRoute(): Int? = routes.indexOfFirst { it.available }.takeIf { it >= 0 }

    /** The index of the route after [index] a fallback opens, or null when there is none. */
    internal fun nextRoute(index: Int): Int? =
        (index + 1 until routes.size).firstOrNull { routes[it].available }

    @Composable
    override fun rememberPhotoCapture(request: PhotoCaptureRequest, onCaptured: (PickedImage?) -> Unit): () -> Unit {
        val latest by rememberUpdatedState(onCaptured)
        val scope = rememberCoroutineScope()
        val analytics = LocalStapelAnalytics.current
        val launchers = remember(routes) { arrayOfNulls<() -> Unit>(routes.size) }
        val onResult: (PickedImage?) -> Unit = remember(scope, request, analytics) {
            { picked ->
                if (picked == null) {
                    latest(null)
                } else {
                    // Runs in the composition's scope: when the caller leaves composition mid-normalisation the
                    // work is cancelled and nothing is delivered (the caller that asked is gone).
                    scope.launch { latest(normalizeOrNull(picked, request.policy, analytics)) }
                }
            }
        }
        routes.forEachIndexed { index, route ->
            val next = nextRoute(index)
            val fallback = if (next == null) {
                null
            } else {
                remember(next, analytics) {
                    CameraFallback { reason ->
                        analytics.track(StapelUiEvents.CameraFellBack.with("reason" to reason.wire))
                        launchers[next]?.invoke()
                    }
                }
            }
            launchers[index] = route.rememberLauncher(request, fallback, onResult)
        }
        return remember(launchers) { { firstRoute()?.let { launchers[it]?.invoke() } } }
    }

    /**
     * [picked] normalised, or null when the transcoder failed ([StapelUiEvents.CameraNormalizeFailed]: a photo
     * lost is reported as a cancel, never as a crash of the caller's scope). A picture kept as taken is counted
     * by [StapelUiEvents.CameraKept] with its reason.
     */
    internal suspend fun normalizeOrNull(picked: PickedImage, policy: DownscalePolicy, analytics: Analytics): PickedImage? {
        val outcome = try {
            normalizeCaptureOutcome(picked, transcoder, policy, alwaysReencode = true, previewOf = previewOf)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            analytics.track(StapelUiEvents.CameraNormalizeFailed)
            return null
        }
        outcome.kept?.let { analytics.track(StapelUiEvents.CameraKept.with("reason" to keptReasonWire(it))) }
        return outcome.picture
    }
}

/** The `reason` of [StapelUiEvents.CameraKept]: kinds only, never the codec's detail text. */
internal fun keptReasonWire(reason: KeepReason): String = when (reason) {
    is KeepReason.Undecodable -> "undecodable"
    KeepReason.Animated -> "animated"
    KeepReason.NoTranscoder -> "no_transcoder"
    else -> "other"
}

/**
 * Makes the preview of a re-encoded capture from its prepared bytes, so a phone holds the small prepared picture
 * instead of the full-size original (the browser camera makes a `blob:` URL and revokes the taken one).
 */
public fun interface CapturePreview {
    /** The preview source of [prepared], replacing [taken] (the taken picture's preview, which it may release); null keeps [taken]. */
    public suspend fun of(prepared: ImageSource, taken: String?): String?
}

/**
 * [picked] prepared by [transcoder] under [policy]: the picture the camera seam answers. With a platform codec it
 * is decoded, turned upright (the EXIF orientation applied, the tag gone), fitted into the box and re-encoded as
 * JPEG with no metadata at all — no location, no camera make, no capture time. [alwaysReencode] (true for every
 * capture) makes that hold even for an upright, fitting, location-free picture whose re-encode is not smaller,
 * which the shared upload rule would send as it is ([DownscalePolicy.alwaysReencode]). Only a picture the device
 * cannot decode (HEIC in a Chromium browser) or an animated one is kept, for the server. A decode that fails for
 * any other reason (a large photo under memory pressure) is kept too: that original still carries the camera's
 * EXIF, location included, and the server strips it. [RoutedCamera] counts every kept capture
 * ([StapelUiEvents.CameraKept]). The size is the prepared one when re-encoded; the preview comes from
 * [previewOf] then (the taken picture's otherwise).
 */
public suspend fun normalizeCapture(
    picked: PickedImage,
    transcoder: ImageTranscoder,
    policy: DownscalePolicy,
    alwaysReencode: Boolean = true,
    previewOf: CapturePreview? = null,
): PickedImage = normalizeCaptureOutcome(picked, transcoder, policy, alwaysReencode, previewOf).picture

/** A normalised capture and, when it was kept as taken, why. */
internal class NormalizedCapture(val picture: PickedImage, val kept: KeepReason?)

internal suspend fun normalizeCaptureOutcome(
    picked: PickedImage,
    transcoder: ImageTranscoder,
    policy: DownscalePolicy,
    alwaysReencode: Boolean,
    previewOf: CapturePreview?,
): NormalizedCapture {
    val prepared = transcoder.prepare(picked.source, if (alwaysReencode) policy.copy(alwaysReencode = true) else policy)
    val source = ImageSource(prepared.fileName, prepared.contentType, prepared.size, prepared.open)
    return when (val outcome = prepared.outcome) {
        is PrepareOutcome.Reencoded -> NormalizedCapture(
            PickedImage(source, previewOf?.of(source, picked.preview) ?: picked.preview, outcome.to.width, outcome.to.height),
            kept = null,
        )
        is PrepareOutcome.Kept -> NormalizedCapture(PickedImage(source, picked.preview, picked.width, picked.height), outcome.reason)
    }
}
