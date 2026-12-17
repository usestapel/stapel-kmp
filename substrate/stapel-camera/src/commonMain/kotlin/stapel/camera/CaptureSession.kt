package stapel.camera

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptStore
import stapel.permissions.SystemAnswer
import stapel.permissions.camera.Camera
import stapel.runtime.Analytics
import stapel.runtime.track

/**
 * Where a capture stands. The screen draws one arm per state:
 *
 * Idle → Explaining (rationale) → Requesting (system prompt) → Starting → Live ⇄ Capturing → Preview
 * → Done; Cancelled from anywhere; Failed(reason) from any start or restart; Paused while the page is
 * hidden (the camera is off) and back to Starting when it shows again.
 */
public sealed interface CaptureState {
    /** Not started. */
    public data object Idle : CaptureState

    /** Our rationale is shown before the system prompt. */
    public data object Explaining : CaptureState

    /** The system prompt may be on screen: the camera is being asked for. */
    public data object Requesting : CaptureState

    /**
     * The camera is granted and starting (or switching).
     *
     * @property stream the stream when it arrived and waits for its first frame (draw its preview), else null.
     */
    public data class Starting(val stream: CameraStream?) : CaptureState

    /**
     * The live preview.
     *
     * @property devices the cameras the platform lists (the picker shows only when there are several).
     * @property selected the camera in use, when the platform says which.
     * @property facing which way it looks.
     * @property stream the live stream.
     */
    public data class Live(
        val devices: List<CameraDevice>,
        val selected: CameraDevice?,
        val facing: CameraFacing,
        val stream: CameraStream,
    ) : CaptureState {
        /** More than one camera: the picker is offered. */
        val canSwitch: Boolean get() = devices.size > 1

        /** The preview is mirrored for anything but a back camera (the photo never is). */
        val mirrored: Boolean get() = facing != CameraFacing.Back
    }

    /**
     * A frame is being taken.
     *
     * @property live the preview it is taken from.
     */
    public data class Capturing(val live: Live) : CaptureState

    /**
     * The photo is shown for "use" or "retake".
     *
     * @property photo the photo.
     * @property live the preview to return to on retake.
     */
    public data class Preview(val photo: CapturedPhoto, val live: Live) : CaptureState

    /** The page is hidden: the camera is off and starts again when it shows. */
    public data object Paused : CaptureState

    /**
     * The photo was used (terminal).
     *
     * @property photo the photo.
     */
    public data class Done(val photo: CapturedPhoto) : CaptureState

    /** Closed by the person (terminal). */
    public data object Cancelled : CaptureState

    /**
     * The in-app camera cannot be used; the screen explains [reason] and offers the system camera.
     *
     * @property reason why.
     */
    public data class Failed(val reason: CaptureFailure) : CaptureState
}

/**
 * One capture: the state machine behind the capture screen, over a [CameraPort]. Call [start] once, then
 * the intents ([proceed], [shoot], [use], …) from the controls; [result] becomes non-null exactly once.
 *
 * Lifecycle guarantees (each is a test in `CaptureSessionTest`): no stream outlives the session — [cancel],
 * [use], [close], a failure, a page hide and a timeout all stop every track; a stream that arrives after
 * its request was cancelled is stopped by the port; the camera is opened from the gesture that asked
 * (intents run undispatched until their first suspension).
 *
 * @param port the platform camera.
 * @param request what to take.
 * @param scope where the session's work runs (the screen's composition scope).
 * @param memory where the last chosen camera is kept.
 * @param analytics where the session's own events go (opened, the system prompt's answer, failures);
 *   the controls record their own.
 * @param onResult called once, synchronously, when [result] is set: inside the tap that ended the
 *   capture, so a fallback can open the system camera within the same user gesture.
 * @param promptStore the permissions layer's store: the camera's answer is written there once the camera opened
 *   or was refused (granted forgets a refusal, a refusal is final), so a later camera ask elsewhere in the app
 *   shows the right step. Null writes nothing.
 */
public class CaptureSession(
    private val port: CameraPort,
    public val request: PhotoRequest,
    private val scope: CoroutineScope,
    private val memory: CameraMemory = CameraMemory.InPage,
    private val analytics: Analytics = Analytics.Noop,
    private val promptStore: PermissionPromptStore? = null,
    private val onResult: (PhotoCaptureResult) -> Unit = {},
) {
    private val current = MutableStateFlow<CaptureState>(CaptureState.Idle)
    private val outcome = MutableStateFlow<PhotoCaptureResult?>(null)
    private val constraints = CaptureConstraints(request.idealWidth, request.idealHeight, request.maxEdge, request.jpegQuality)
    private var stream: CameraStream? = null
    private var op: Job? = null
    private var watchers: Job? = null
    private var endedWatch: Job? = null
    private var reviewIdle: Job? = null
    private var lastLive: CaptureState.Live? = null

    /** The state to draw. */
    public val state: StateFlow<CaptureState> = current.asStateFlow()

    /** How it ended; null while it runs. */
    public val result: StateFlow<PhotoCaptureResult?> = outcome.asStateFlow()

    /** True once [result] is set. */
    public val finished: Boolean get() = outcome.value != null

    /**
     * Starts: a camera the platform cannot offer ends at once in [PhotoCaptureResult.Fallback] (nothing is
     * shown); a granted one starts without a rationale; a refused one fails with [CaptureFailure.Denied];
     * otherwise the rationale ([CaptureState.Explaining]), or the system prompt when the request has none.
     */
    public fun start() {
        if (current.value != CaptureState.Idle) return
        analytics.track(CameraEvents.Opened.with("mode" to "photo"))
        port.unavailable()?.let { reason ->
            current.value = CaptureState.Failed(reason)
            analytics.track(CameraEvents.Failed.with("reason" to reason.wire))
            finish(PhotoCaptureResult.Fallback(reason), CaptureState.Failed(reason))
            return
        }
        watchVisibility()
        launchOp {
            when (port.permission()) {
                CameraPermission.Granted -> startCamera(granted = true, selector = null)
                CameraPermission.Denied -> fail(CaptureFailure.Denied)
                CameraPermission.Prompt, CameraPermission.Unknown ->
                    if (request.explain) current.value = CaptureState.Explaining else startCamera(granted = false, selector = null)
            }
        }
    }

    /** "Continue" on the rationale: asks the system (from this gesture). */
    public fun proceed() {
        if (current.value != CaptureState.Explaining) return
        launchOp { startCamera(granted = false, selector = null) }
    }

    /** Takes the photo from the live preview. */
    public fun shoot() {
        val live = current.value as? CaptureState.Live ?: return
        current.value = CaptureState.Capturing(live)
        launchOp {
            val photo = live.stream.grab()
            if (current.value != CaptureState.Capturing(live)) return@launchOp
            if (photo == null) {
                analytics.track(CameraEvents.Failed.with("reason" to CaptureFailure.Error.wire))
                current.value = live
            } else {
                val preview = CaptureState.Preview(photo, live)
                current.value = preview
                stopWhenIdleIn(preview)
            }
        }
    }

    /** Back to the live preview from the photo. */
    public fun retake() {
        val preview = current.value as? CaptureState.Preview ?: return
        val live = preview.live
        if (stream === live.stream && live.stream.live) {
            current.value = live
        } else {
            launchOp { restart(live.selected?.let { CameraSelector.ById(it) } ?: CameraSelector.ByFacing(live.facing)) }
        }
    }

    /** Uses the photo: the camera stops and [result] is [PhotoCaptureResult.Captured]. */
    public fun use() {
        val preview = current.value as? CaptureState.Preview ?: return
        finish(PhotoCaptureResult.Captured(preview.photo), CaptureState.Done(preview.photo))
    }

    /** Switches to [device]: the current camera stops first (phones open one camera at a time). */
    public fun switchTo(device: CameraDevice) {
        val live = current.value as? CaptureState.Live ?: return
        if (live.selected?.id == device.id) return
        launchOp {
            stopStream()
            current.value = CaptureState.Starting(null)
            val failure = startCamera(granted = true, selector = CameraSelector.ById(device), failOnError = false)
            if (failure != null) {
                // Back to the camera that worked; only when that fails too is the capture over.
                val back = live.selected?.let { CameraSelector.ById(it) } ?: CameraSelector.ByFacing(live.facing)
                val again = startCamera(granted = true, selector = back, failOnError = false)
                if (again != null) fail(again)
            }
        }
    }

    /** "Use the system camera instead" on the failure panel: [result] is [PhotoCaptureResult.Fallback]. */
    public fun useSystemCamera() {
        val failed = current.value as? CaptureState.Failed ?: return
        finish(PhotoCaptureResult.Fallback(failed.reason), failed)
    }

    /**
     * "Not now" on the rationale: with [PhotoRequest.systemCameraOnDecline] the capture ends in
     * [PhotoCaptureResult.SystemCamera] (synchronously, so the system camera opens inside this tap), else it is
     * [cancel]led. Nothing was asked of the platform yet.
     */
    public fun declineRationale() {
        if (current.value != CaptureState.Explaining) return
        if (request.systemCameraOnDecline) finish(PhotoCaptureResult.SystemCamera, CaptureState.Cancelled) else cancel()
    }

    /** Closes the capture (close, Esc, back, "not now"): the camera stops, [result] is [PhotoCaptureResult.Cancelled]. */
    public fun cancel() {
        if (finished) return
        finish(PhotoCaptureResult.Cancelled, CaptureState.Cancelled)
    }

    /** The screen left: everything stops; a capture still running counts as cancelled. */
    public fun close() {
        cancel()
        stopStream()
        op?.cancel()
        watchers?.cancel()
        reviewIdle?.cancel()
    }

    /** The page became [visible] or hidden (the port's flow calls it; exposed for hosts with their own lifecycle). */
    public fun onVisibility(visible: Boolean) {
        if (finished) return
        val now = current.value
        if (!visible) {
            when (now) {
                is CaptureState.Starting, is CaptureState.Live, is CaptureState.Capturing -> {
                    op?.cancel()
                    stopStream()
                    current.value = CaptureState.Paused
                }
                // The photo stays; the camera goes off and comes back on retake.
                is CaptureState.Preview -> stopStream()
                else -> Unit
            }
        } else if (now == CaptureState.Paused) {
            val last = lastLive
            launchOp {
                restart(last?.selected?.let { CameraSelector.ById(it) } ?: CameraSelector.ByFacing(last?.facing ?: initialFacing()))
            }
        }
    }

    private suspend fun restart(selector: CameraSelector) {
        stopStream()
        current.value = CaptureState.Starting(null)
        val failure = startCamera(granted = true, selector = selector, failOnError = false)
        if (failure != null) fail(if (failure == CaptureFailure.Denied) failure else CaptureFailure.Interrupted)
    }

    /**
     * Opens the camera and runs it to [CaptureState.Live]. Returns null on success, else the failure (also
     * applied as [CaptureState.Failed] when [failOnError]).
     */
    private suspend fun startCamera(granted: Boolean, selector: CameraSelector?, failOnError: Boolean = true): CaptureFailure? {
        val chosen = selector ?: initialSelector(granted)
        current.value = if (granted) CaptureState.Starting(null) else CaptureState.Requesting
        val timeout = if (granted) request.startTimeout else request.promptTimeout
        var opened = withTimeoutOrNull(timeout) { port.open(chosen, constraints) }
        if (opened is OpenResult.Failed && opened.overconstrained && chosen is CameraSelector.ById) {
            // The remembered or picked device is gone: the platform's camera for that direction instead.
            opened = withTimeoutOrNull(timeout) { port.open(CameraSelector.ByFacing(chosen.device.facing), constraints) }
        }
        val failure: CaptureFailure? = when (opened) {
            null -> CaptureFailure.Timeout
            is OpenResult.Failed -> opened.failure
            is OpenResult.Opened -> null
        }
        if (!granted) {
            val answer = when {
                opened is OpenResult.Opened -> "granted"
                failure == CaptureFailure.Denied -> "denied"
                failure == CaptureFailure.Timeout -> "unanswered"
                else -> null
            }
            if (answer != null) analytics.track(CameraEvents.PermissionAnswered.with("result" to answer))
        }
        when {
            opened is OpenResult.Opened -> record(granted = true)
            failure == CaptureFailure.Denied -> record(granted = false)
        }
        if (opened !is OpenResult.Opened) return failure.also { if (failOnError && it != null) fail(it) }
        val s = opened.stream
        if (finished || !currentCoroutineContext().isActive) {
            s.stop()
            return null
        }
        stream = s
        current.value = CaptureState.Starting(s)
        val first = withTimeoutOrNull(request.startTimeout) { s.awaitFirstFrame() }
        if (first != true) {
            stopStream()
            val f = if (first == null) CaptureFailure.Timeout else CaptureFailure.Interrupted
            if (failOnError) fail(f)
            return f
        }
        val devices = port.devices()
        val reported = s.device
        val selected = reported?.let { r -> devices.firstOrNull { it.id == r.id } ?: r }
        val facing = selected?.facing?.takeIf { it != CameraFacing.Unknown } ?: facingOf(chosen)
        val live = CaptureState.Live(devices.ifEmpty { listOfNotNull(selected) }, selected, facing, s)
        lastLive = live
        memory.remember(RememberedCamera(facing, selected?.label.orEmpty()))
        current.value = live
        watchEnded(s)
        return null
    }

    private suspend fun initialSelector(granted: Boolean): CameraSelector {
        val remembered = memory.recall()
        // Labels are listed only after a grant: only then can a remembered camera be found by its label.
        if (granted && request.facing == null) {
            matchRemembered(port.devices(), remembered)?.let { return CameraSelector.ById(it) }
        }
        return CameraSelector.ByFacing(initialFacing())
    }

    private fun initialFacing(): CameraFacing =
        request.facing ?: memory.recall()?.facing?.takeIf { it != CameraFacing.Unknown } ?: CameraFacing.Back

    private fun facingOf(selector: CameraSelector): CameraFacing = when (selector) {
        is CameraSelector.ByFacing -> selector.facing
        is CameraSelector.ById -> selector.device.facing
    }

    /**
     * Writes the camera's answer to the permissions layer's store: a grant forgets a recorded refusal, a refusal is
     * final (a browser asks again only after the site settings change). Off the session's own work, so a slow
     * store never delays the preview; only a change is saved; a failing store is ignored.
     */
    private fun record(granted: Boolean) {
        val store = promptStore ?: return
        scope.launch {
            try {
                val before = store.load()
                val after = before.withAnswer(PermissionKind.Camera, if (granted) null else SystemAnswer.Final)
                if (after != before) store.save(after)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A store that cannot be written costs the record, never the capture.
            }
        }
    }

    /** Turns the camera off when [preview] stays on screen for [PhotoRequest.reviewIdleStop]; retake reopens it. */
    private fun stopWhenIdleIn(preview: CaptureState.Preview) {
        reviewIdle?.cancel()
        reviewIdle = scope.launch {
            delay(request.reviewIdleStop)
            if (current.value === preview) stopStream()
        }
    }

    private fun watchEnded(s: CameraStream) {
        endedWatch?.cancel()
        endedWatch = scope.launch {
            s.ended.collect {
                if (stream !== s || finished) return@collect
                when (val now = current.value) {
                    is CaptureState.Live, is CaptureState.Capturing -> {
                        val live = (now as? CaptureState.Live) ?: (now as CaptureState.Capturing).live
                        launchOp { restart(live.selected?.let { CameraSelector.ById(it) } ?: CameraSelector.ByFacing(live.facing)) }
                    }
                    is CaptureState.Preview -> stopStream()
                    else -> Unit
                }
            }
        }
    }

    private fun watchVisibility() {
        watchers = scope.launch {
            port.visible.distinctUntilChanged().collect { onVisibility(it) }
        }
    }

    private fun fail(reason: CaptureFailure) {
        stopStream()
        if (finished) return
        analytics.track(CameraEvents.Failed.with("reason" to reason.wire))
        current.value = CaptureState.Failed(reason)
    }

    private fun finish(result: PhotoCaptureResult, state: CaptureState) {
        if (finished) return
        stopStream()
        reviewIdle?.cancel()
        current.value = state
        outcome.value = result
        watchers?.cancel()
        onResult(result)
    }

    private fun stopStream() {
        endedWatch?.cancel()
        endedWatch = null
        val s = stream ?: return
        stream = null
        s.stop()
    }

    private fun launchOp(block: suspend CoroutineScope.() -> Unit) {
        if (finished) return
        op?.cancel()
        op = scope.launch(start = CoroutineStart.UNDISPATCHED, block = block)
    }
}
