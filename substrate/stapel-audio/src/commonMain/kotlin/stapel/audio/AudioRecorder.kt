package stapel.audio

import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Records voice messages. One recording at a time; each [start] that succeeds hands out an
 * [ActiveRecording] the caller ends with exactly one of [ActiveRecording.stop] or
 * [ActiveRecording.cancel] (an interruption may end it first, see [EndCause.Interrupted]).
 *
 * The default, [None], is what an app without the platform module gets: [available] is false and the
 * voice button should not be offered.
 */
public interface AudioRecorder {
    /** Whether this app can record at all; false for [None]. */
    public val available: Boolean

    /** The format recordings are written in, or null when [available] is false. */
    public val format: AudioFileFormat?

    /** The microphone permission now, without prompting. */
    public suspend fun permission(): MicPermission

    /**
     * Shows the system prompt when the answer is [MicPermission.CanAsk] and there is a screen to show it
     * on; otherwise answers [permission]. Never opens the settings (the app does, on
     * [MicPermission.DeniedPermanently]).
     */
    public suspend fun requestPermission(): MicPermission

    /**
     * Starts recording into a new file: checks the permission (never prompts), takes the audio session
     * (pausing any sounding player), opens the microphone. A caller cancelled meanwhile leaves no recording behind.
     * While the app is in the background the microphone stays closed: the recording handed out has already ended,
     * [RecordingOutcome.Discarded] by [Interruption.Background]; so does one the app leaves while the microphone opens.
     */
    public suspend fun start(): StartOutcome

    /**
     * [start], the recording being written into [storage], a part of the recorder's own storage ([AudioStorage.folder]) or a
     * storage that wraps one. A recorder that chooses its place itself ignores it, as the default does.
     */
    public suspend fun startIn(storage: AudioStorage): StartOutcome = start()

    /** Holder of [None]. */
    public companion object {
        /** No recorder: [available] false, permission [MicPermission.Unsupported], every start fails. */
        public val None: AudioRecorder = NoRecorder
    }
}

/** What [AudioRecorder.start] did. */
public sealed interface StartOutcome {
    /** Recording runs; end it through [recording]. */
    public class Started(
        /** The running recording. */
        public val recording: ActiveRecording,
    ) : StartOutcome

    /** The permission is not [MicPermission.Granted]; nothing was opened. Render [permission]. */
    public data class NeedsPermission(
        /** The permission as it is. */
        val permission: MicPermission,
    ) : StartOutcome

    /** Another recording is running. */
    public data object Busy : StartOutcome

    /** The session or the microphone could not be opened. */
    public data class Failed(
        /** Why. */
        val failure: AudioFailure,
    ) : StartOutcome
}

/**
 * A recording in progress. [state] ticks every [RecorderConfig.sampleInterval] while it runs and turns
 * [RecordingState.Ended] once, whatever ended it.
 */
public interface ActiveRecording {
    /** Running (elapsed, latest level) or ended (outcome and cause). */
    public val state: StateFlow<RecordingState>

    /**
     * Finishes and keeps the file: [RecordingOutcome.Recorded], or [RecordingOutcome.TooShort] (file
     * deleted) under [RecorderConfig.minDuration]. When an interruption or the time limit ended the
     * recording first, returns that outcome.
     */
    public suspend fun stop(): RecordingOutcome

    /** Discards: stops the microphone and deletes the file, also one an interruption already kept. */
    public suspend fun cancel()
}

/** The observable state of an [ActiveRecording]. */
public sealed interface RecordingState {
    /**
     * Recording.
     *
     * @property elapsed time since the start.
     * @property level the latest amplitude sample, 0..1 (0 before the first sample).
     * @property samples how many samples have been taken; distinguishes two equal consecutive levels.
     */
    public data class Running(val elapsed: Duration, val level: Float, val samples: Int) : RecordingState

    /** Ended with [outcome] because of [cause]. */
    public data class Ended(
        /** The result. */
        val outcome: RecordingOutcome,
        /** What ended it. */
        val cause: EndCause,
    ) : RecordingState
}

/** The result of a recording. */
public sealed interface RecordingOutcome {
    /** A file to send ([RecordedAudio.asFilePart]) or keep as a draft. */
    public class Recorded(
        /** The file, its duration and level trace. */
        public val audio: RecordedAudio,
    ) : RecordingOutcome {
        /** Debug form. */
        override fun toString(): String = "Recorded($audio)"
    }

    /** Shorter than [RecorderConfig.minDuration]: an accidental tap, not a message. No file is left. */
    public data class TooShort(
        /** How long it ran. */
        val duration: Duration,
    ) : RecordingOutcome

    /** Cancelled, or interrupted by the background before it began; no file is left. */
    public data object Discarded : RecordingOutcome

    /** The platform could not finish the file; no file is left. */
    public data class Failed(
        /** Why. */
        val failure: AudioFailure,
    ) : RecordingOutcome
}

/** What ended a recording. */
public sealed interface EndCause {
    /** [ActiveRecording.stop]. */
    public data object Stopped : EndCause

    /** [ActiveRecording.cancel]. */
    public data object Cancelled : EndCause

    /** [RecorderConfig.maxDuration] was reached; the recording is kept as by [ActiveRecording.stop]. */
    public data object MaxDuration : EndCause

    /**
     * The audio was taken away ([interruption]); the recording is finished and kept exactly as by
     * [ActiveRecording.stop] (too short is still too short). The UI decides whether to send it or show
     * it as a draft.
     */
    public data class Interrupted(
        /** What took the audio. */
        val interruption: Interruption,
    ) : EndCause
}

/**
 * Recording rules.
 *
 * @property minDuration a recording shorter than this is [RecordingOutcome.TooShort].
 * @property maxDuration the recording ends itself ([EndCause.MaxDuration]) after this; null = no limit.
 * @property sampleInterval how often the level is sampled (and [RecordingState.Running] ticks).
 * @property levelCapacity the most values the level trace holds; a longer recording halves the
 *   trace's resolution (each value the peak of two) instead of growing it. Even, at least 2.
 */
public data class RecorderConfig(
    val minDuration: Duration = 300.milliseconds,
    val maxDuration: Duration? = 15.minutes,
    val sampleInterval: Duration = 100.milliseconds,
    val levelCapacity: Int = 1024,
) {
    init {
        require(sampleInterval.isPositive()) { "sampleInterval must be positive, got $sampleInterval" }
        require(levelCapacity >= 2 && levelCapacity % 2 == 0) { "levelCapacity must be even and at least 2, got $levelCapacity" }
        require(maxDuration == null || maxDuration > minDuration) { "maxDuration must exceed minDuration" }
    }
}

private object NoRecorder : AudioRecorder {
    override val available: Boolean get() = false
    override val format: AudioFileFormat? get() = null

    override suspend fun permission(): MicPermission = MicPermission.Unsupported

    override suspend fun requestPermission(): MicPermission = MicPermission.Unsupported

    override suspend fun start(): StartOutcome = StartOutcome.Failed(AudioFailure.Unsupported("no audio recorder in this app"))
}
