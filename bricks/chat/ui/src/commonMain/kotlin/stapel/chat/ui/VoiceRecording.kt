package stapel.chat.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import stapel.audio.ActiveRecording
import stapel.audio.AudioRecorder
import stapel.audio.MicPermission
import stapel.audio.RecordedAudio
import stapel.audio.RecordingOutcome
import stapel.audio.RecordingState
import stapel.audio.StartOutcome
import stapel.permissions.PermissionOutcome
import stapel.permissions.PermissionScenario
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.allowsUse
import stapel.i18n.StringKey
import stapel.ui.Track
import stapel.ui.rememberTrack
import kotlin.time.Duration

/** Where the composer's voice control stands. */
public enum class VoicePhase {
    /** Nothing recording: the voice button waits for a press. */
    Idle,

    /** Pressed: the permission is checked and the microphone opened. */
    Starting,

    /** Recording while the finger holds the button: release sends, a slide toward the start cancels, a slide up locks. */
    Recording,

    /** Recording hands-free: the button sends, "Cancel" discards. */
    Locked,
}

/** A short line the composer shows about the voice button. */
public enum class VoiceHint {
    /** The press was too short to be a message: "Hold to record". */
    TooShort,

    /** The microphone was refused for good: an explanation and, when the app can, "Open settings". */
    NeedsSettings,

    /** The microphone could not be opened (busy in a call, no input device, a system that does not answer). */
    Unavailable,
}

/**
 * The composer's voice recording, hoisted like a scroll state: the phase, the elapsed time, the finger's
 * slide and the last hint. The screen drives it from the voice button's gesture; a story builds one in a
 * fixed phase with [preview].
 *
 * Rules: with the app's permissions layer ([ChatAudio.permissions]) every press requests the voice
 * scenario (essential: never suppressed). Already allowed, recording starts at once under the finger;
 * allowed through a prompt (the layer's, then the system's), recording starts locked (the finger left the
 * button for the prompt; the person sends or cancels); refused, the layer shows its refusal step (open
 * the settings, or not now) and nothing starts. Without the layer a press checks the recorder's permission
 * without prompting — granted starts at once; "can ask" shows the system prompt and does not start (the person
 * presses again).
 *
 * A press that ends without a recording says why, except after the person's own "not now": refused for good, and
 * settings that could not be opened, are [VoiceHint.NeedsSettings]; a microphone that is misconfigured, restricted,
 * busy or not given by the recorder, and a system that does not say where the permission stands (the next press asks
 * again), is [VoiceHint.Unavailable]. Releasing sends; a slide toward the start of [CANCEL_SLIDE] arms the cancel,
 * which stays armed (returning the finger does not undo it) and makes the release discard; a slide up of
 * [LOCK_SLIDE] locks. A recording that ends by itself (an interruption, the app going to the background, the
 * [ChatAudio.maxDuration] limit) becomes the composer's voice draft, never a silent send or a loss. A
 * recording still running when the composer leaves the screen is discarded.
 */
@Stable
public class ChatVoiceState internal constructor(
    phase: VoicePhase,
    elapsed: Duration,
    slide: Offset,
    cancelArmed: Boolean,
    hint: VoiceHint?,
    private val previewSlide: Dp? = null,
) {
    /** The current phase. */
    public var phase: VoicePhase by mutableStateOf(phase)
        private set

    /** How long the running recording has been going (zero when none). */
    public var elapsed: Duration by mutableStateOf(elapsed)
        private set

    /** Whether the slide toward the start has armed the cancel (the release then discards). */
    public var cancelArmed: Boolean by mutableStateOf(cancelArmed)
        private set

    /** The line shown about the voice button, or null. */
    public var hint: VoiceHint? by mutableStateOf(hint)
        private set

    /** From the press until the recording is over: the microphone is on, or about to be. */
    internal val active: Boolean get() = phase != VoicePhase.Idle

    /** The words of [hint] when they are not its usual ones. */
    internal var hintWords: StringKey? by mutableStateOf(null)
        private set

    /** Up with every hint: the same one shown again is on screen for its whole time again. */
    internal var hintTurn: Int by mutableStateOf(0)
        private set

    internal fun clearHint() {
        hint = null
        hintWords = null
    }

    private fun say(why: VoiceHint, words: StringKey? = null) {
        hintWords = words
        hint = why
        hintTurn++
    }

    /** The finger's slide in px: x toward the start (0..cancel), y up (negative, -lock..0). */
    internal val slide = Animatable(slide, Offset.VectorConverter)

    /** The slide toward the start in px at [density] (a preview's fixed slide, else the finger's). */
    internal fun slideX(density: androidx.compose.ui.unit.Density): Float = previewSlide?.let { with(density) { it.toPx() } } ?: slide.value.x

    private var recorder: AudioRecorder = AudioRecorder.None
    private var permissions: Permissions? = null
    private var scenario: PermissionScenario = ChatVoicePermission
    private var maxDuration: Duration = ChatAudio.DefaultMaxDuration
    private var onSend: (RecordedAudio) -> Unit = { discard(it) }
    private var onDraft: (RecordedAudio) -> Unit = { discard(it) }
    private var scope: CoroutineScope? = null
    private var track: Track = Track { _, _ -> }
    private var recording: ActiveRecording? = null
    private var watcher: Job? = null
    private var finishing = false
    private var pending: Pending? = null

    private enum class Pending { Send, Cancel, Lock }

    private fun discard(audio: RecordedAudio) {
        scope?.launch { audio.delete() }
    }

    /** Binds the recorder and what to do with finished recordings; [own] lives as long as the composer. */
    internal fun bind(
        own: CoroutineScope,
        recorder: AudioRecorder,
        maxDuration: Duration,
        onSend: (RecordedAudio) -> Unit,
        onDraft: (RecordedAudio) -> Unit,
        permissions: Permissions? = null,
        scenario: PermissionScenario = ChatVoicePermission,
        track: Track = Track { _, _ -> },
    ) {
        val before = scope
        if (before != null && before !== own) end(before)
        scope = own
        this.track = track
        this.recorder = recorder
        this.permissions = permissions
        this.scenario = scenario
        this.maxDuration = maxDuration
        this.onSend = onSend
        this.onDraft = onDraft
    }

    /** The finger went down on the voice button ([lockOnStart]: a click under a pointer records hands-free). */
    internal fun press(lockOnStart: Boolean) {
        if (phase != VoicePhase.Idle) return
        val own = scope ?: return say(VoiceHint.Unavailable)
        clearHint()
        cancelArmed = false
        pending = if (lockOnStart) Pending.Lock else null
        phase = VoicePhase.Starting
        own.launch { begin(own) }
    }

    private suspend fun begin(own: CoroutineScope) {
        val layer = permissions
        if (layer != null) return beginThrough(own, layer)
        when (recorder.permission()) {
            MicPermission.Granted -> start(own)
            MicPermission.CanAsk -> {
                reset()
                when (recorder.requestPermission()) {
                    // The next press records.
                    MicPermission.Granted -> Unit
                    MicPermission.CanAsk -> say(VoiceHint.Unavailable, ChatUiStrings.VoiceNotAllowed)
                    MicPermission.DeniedPermanently -> say(VoiceHint.NeedsSettings)
                    MicPermission.Unsupported -> say(VoiceHint.Unavailable)
                }
            }
            MicPermission.DeniedPermanently -> refuse(VoiceHint.NeedsSettings)
            MicPermission.Unsupported -> refuse(VoiceHint.Unavailable)
        }
    }

    private suspend fun beginThrough(own: CoroutineScope, layer: Permissions) {
        val status = layer.status(scenario.kind)
        // One wait, not two: the layer would ask the same silent system again.
        if (status == PermissionStatus.Unknown) return refuse(VoiceHint.Unavailable)
        val already = status.allowsUse
        when (val outcome = layer.request(scenario)) {
            is PermissionOutcome.Granted -> {
                // The prompt took the finger off the button: the recording runs hands-free.
                if (!already) pending = Pending.Lock
                start(own)
            }
            // Restricted, misconfigured, or a system that went silent after the prompt.
            is PermissionOutcome.Suppressed -> refuse(VoiceHint.Unavailable)
            is PermissionOutcome.Denied -> when (outcome.status) {
                PermissionStatus.Denied -> refuse(VoiceHint.NeedsSettings)
                PermissionStatus.CanAsk -> refuse(VoiceHint.Unavailable, ChatUiStrings.VoiceNotAllowed)
                PermissionStatus.Restricted, PermissionStatus.Unknown, is PermissionStatus.Misconfigured,
                is PermissionStatus.Granted, is PermissionStatus.Unsupported,
                -> refuse(VoiceHint.Unavailable)
            }
            // The person's own "not now".
            is PermissionOutcome.Dismissed -> reset()
            is PermissionOutcome.SettingsOpened ->
                if (outcome.opened) reset() else refuse(VoiceHint.NeedsSettings, ChatUiStrings.VoiceSettingsByHand)
        }
    }

    private suspend fun start(own: CoroutineScope) {
        val started = recorder.start()
        if (scope !== own) {
            // The composer left while the microphone was opening: nobody is there to end this recording.
            if (started is StartOutcome.Started) withContext(NonCancellable) { started.recording.cancel() }
            return
        }
        when (started) {
            is StartOutcome.Started -> {
                val rec = started.recording
                recording = rec
                finishing = false
                elapsed = Duration.ZERO
                phase = VoicePhase.Recording
                watcher = scope?.launch { watch(rec) }
                val queued = pending.also { pending = null }
                track(ChatUiEvents.VoiceRecordStarted, mapOf("mode" to if (queued == Pending.Lock) "locked" else "hold"))
                when (queued) {
                    Pending.Send -> finish(toDraft = false)
                    Pending.Cancel -> discard(via = "slide")
                    Pending.Lock -> phase = VoicePhase.Locked
                    null -> Unit
                }
            }
            is StartOutcome.NeedsPermission -> when (started.permission) {
                MicPermission.DeniedPermanently -> refuse(VoiceHint.NeedsSettings)
                else -> refuse(VoiceHint.Unavailable)
            }
            StartOutcome.Busy, is StartOutcome.Failed -> refuse(VoiceHint.Unavailable)
        }
    }

    private suspend fun watch(rec: ActiveRecording) {
        rec.state.collect { s ->
            when (s) {
                is RecordingState.Running -> {
                    elapsed = s.elapsed
                    if (s.elapsed >= maxDuration && !finishing) scope?.launch { finish(toDraft = true) }
                }
                // Ended by itself (an interruption, the recorder's own limit): kept as a draft, never sent unseen.
                is RecordingState.Ended -> if (!finishing && recording === rec) {
                    finishing = true
                    reset()
                    deliver(s.outcome, toDraft = true)
                }
            }
        }
    }

    private fun refuse(why: VoiceHint, words: StringKey? = null) {
        reset()
        say(why, words)
    }

    /** The slide moved: [startward] px toward the start (≥ 0), [up] px (≤ 0). */
    internal fun slideTo(startward: Float, up: Float) {
        scope?.launch { slide.snapTo(Offset(startward, up)) }
    }

    /** The slide reached the cancel distance: armed until the gesture ends. */
    internal fun armCancel() {
        if (phase == VoicePhase.Recording || phase == VoicePhase.Starting) cancelArmed = true
    }

    /** The slide reached the lock distance. */
    internal fun lock() {
        when (phase) {
            VoicePhase.Recording -> {
                phase = VoicePhase.Locked
                track(ChatUiEvents.VoiceRecordLocked)
            }
            VoicePhase.Starting -> pending = Pending.Lock
            else -> Unit
        }
    }

    /** The finger left the button without locking: discard when the cancel is armed, else send. */
    internal fun release() {
        val discard = cancelArmed
        when (phase) {
            VoicePhase.Starting -> pending = if (discard) Pending.Cancel else Pending.Send
            VoicePhase.Recording -> scope?.launch { if (discard) discard(via = "slide") else finish(toDraft = false) }
            else -> Unit
        }
    }

    /** The docked button of a locked recording: send it. */
    internal fun sendLocked() {
        if (phase == VoicePhase.Locked) scope?.launch { finish(toDraft = false) }
    }

    /** Something takes the recording's panel away: the microphone goes off and what was said becomes the draft. */
    internal fun keep() {
        if (recording == null || finishing) return
        // Hands-free: the held button leaving the screen discards nothing.
        phase = VoicePhase.Locked
        scope?.launch { finish(toDraft = true) }
    }

    /** "Cancel" of a locked recording: discard it. */
    internal fun cancelLocked() {
        if (phase == VoicePhase.Locked) scope?.launch { discard(via = "button") }
    }

    /** The gesture ended: the button springs back (at once under reduced motion). */
    internal fun settle(still: Boolean) {
        scope?.launch {
            if (still) slide.snapTo(Offset.Zero) else slide.animateTo(Offset.Zero, spring(stiffness = Spring.StiffnessMedium))
        }
    }

    private suspend fun finish(toDraft: Boolean) {
        val rec = recording ?: return
        if (finishing) return
        finishing = true
        val via = if (phase == VoicePhase.Locked) "locked" else "hold"
        // The panel stays until the recorder answers: only then is the microphone known to be off.
        val outcome = rec.stop()
        if (recording === rec) {
            reset()
        } else if (toDraft) {
            // The composer left meanwhile, and its end deletes the file.
            return
        }
        deliver(outcome, toDraft, via)
    }

    private suspend fun discard(via: String) {
        val rec = recording ?: return
        // Already being sent or kept: its file is taken.
        if (finishing) return
        finishing = true
        // As in [finish]; a new recording can start only once this one has ended.
        rec.cancel()
        if (recording === rec) reset()
        track(ChatUiEvents.VoiceRecordCancelled, mapOf("via" to via))
    }

    private fun deliver(outcome: RecordingOutcome, toDraft: Boolean, via: String = "hold") {
        when (outcome) {
            is RecordingOutcome.Recorded -> if (toDraft) {
                onDraft(outcome.audio)
            } else {
                track(ChatUiEvents.VoiceSent, mapOf("via" to via))
                onSend(outcome.audio)
            }
            is RecordingOutcome.TooShort -> say(VoiceHint.TooShort)
            is RecordingOutcome.Failed -> say(VoiceHint.Unavailable)
            RecordingOutcome.Discarded -> Unit
        }
    }

    private fun reset() {
        watcher?.cancel()
        watcher = null
        recording = null
        pending = null
        phase = VoicePhase.Idle
        cancelArmed = false
        elapsed = Duration.ZERO
    }

    /** The composer [own] was bound for left the screen; one bound since then keeps its binding. */
    internal fun dispose(own: CoroutineScope) {
        if (scope !== own) return
        end(own)
        scope = null
    }

    /** Ends what was started on [own]: a running recording is discarded. */
    private fun end(own: CoroutineScope) {
        val rec = recording
        reset()
        own.launch {
            try {
                rec?.cancel()
            } finally {
                own.cancel()
            }
        }
    }

    /** Constants and the story factory. */
    public companion object {
        /** The slide toward the start that arms the cancel. */
        public val CANCEL_SLIDE: Dp = 96.dp

        /** The slide up that locks the recording. */
        public val LOCK_SLIDE: Dp = 80.dp

        /**
         * A state fixed in [phase] for stories and previews: [elapsed] on the timer, the finger [slide]
         * toward the start, the cancel [cancelArmed], [hint] shown. Pressing it does nothing (no recording
         * stands behind it).
         */
        public fun preview(
            phase: VoicePhase = VoicePhase.Idle,
            elapsed: Duration = Duration.ZERO,
            slide: Dp = 0.dp,
            cancelArmed: Boolean = false,
            hint: VoiceHint? = null,
        ): ChatVoiceState = ChatVoiceState(phase, elapsed, Offset.Zero, cancelArmed, hint, slide)
    }
}

/** A fresh [ChatVoiceState] remembered by the composition. */
@Composable
public fun rememberChatVoiceState(): ChatVoiceState = remember { ChatVoiceState(VoicePhase.Idle, Duration.ZERO, Offset.Zero, false, null) }

/**
 * Binds [state] to the subtree's recorder and the two outcomes, on a scope that outlives the
 * composition by exactly one step: a recording running when the composer leaves is cancelled on it.
 */
@Composable
internal fun BindVoice(state: ChatVoiceState, audio: ChatAudio, onSend: (RecordedAudio) -> Unit, onDraft: (RecordedAudio) -> Unit) {
    val composition = rememberCoroutineScope()
    val own = remember(composition) { CoroutineScope(composition.coroutineContext.minusKey(Job) + SupervisorJob()) }
    val track = rememberTrack()
    SideEffect { state.bind(own, audio.recorder, audio.maxDuration, onSend, onDraft, audio.permissions, audio.voiceScenario, track) }
    DisposableEffect(state, own) {
        onDispose { state.dispose(own) }
    }
}
