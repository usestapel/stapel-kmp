package stapel.recorder

import stapel.audio.AudioFailure
import stapel.audio.Interruption
import stapel.audio.MicPermission
import kotlin.time.Duration

/** Who paused. */
public enum class PausedBy {
    /** The person. */
    Person,

    /** The app. */
    App,
}

/** What took the recording away. */
public sealed interface RecordingInterruption {
    /** An incoming or outgoing call. */
    public data object Call : RecordingInterruption

    /** What stapel-audio reports (audio focus lost, the app left the foreground). */
    public data class Audio(
        /** The audio interruption. */
        val interruption: Interruption,
    ) : RecordingInterruption
}

/** Why a recording is being finished. */
public enum class FinalizeReason {
    /** Somebody stopped it. */
    Stopped,

    /** No room left: what exists is kept. */
    DiskFull,
}

/** Why there is no recording. */
public sealed interface RecorderFailure {
    /** This build has no recorder. */
    public data object NotBuiltYet : RecorderFailure

    /** Nobody is signed in: a recording has to have an owner from its first second. */
    public data object NoAccount : RecorderFailure

    /** Another recording is running. */
    public data object Busy : RecorderFailure

    /** A permission is missing. */
    public data class Permission(
        /** The microphone permission as it is. */
        val permission: MicPermission,
    ) : RecorderFailure

    /** The platform's audio failed. */
    public data class Audio(
        /** What failed. */
        val failure: AudioFailure,
    ) : RecorderFailure
}

/** The state of one recording session. */
public sealed interface RecorderState {
    /** Nothing is being recorded. */
    public data object Idle : RecorderState

    /** Sources are being opened. */
    public data object Preparing : RecorderState

    /** Sound is being recorded. */
    public data class Recording(
        /** Recorded time so far. */
        val elapsed: Duration = Duration.ZERO,
        /** The latest level of each source, 0..1. */
        val levels: Map<SourceKind, Float> = emptyMap(),
    ) : RecorderState

    /** Paused; nothing is recorded. */
    public data class Paused(
        /** Who paused. */
        val by: PausedBy,
        /** Recorded time so far. */
        val elapsed: Duration,
    ) : RecorderState

    /** Taken away; it goes on only when told to, once [canResume]. */
    public data class Interrupted(
        /** What took it. */
        val cause: RecordingInterruption,
        /** Recorded time so far. */
        val elapsed: Duration,
        /** Whether what interrupted it is over. */
        val canResume: Boolean = false,
    ) : RecorderState

    /** Files are being finished. */
    public data class Finalizing(
        /** Why. */
        val reason: FinalizeReason,
        /** Recorded time. */
        val elapsed: Duration,
    ) : RecorderState

    /** Done: the recording is in the outbox. */
    public data class Ready(
        /** The finished recording. */
        val recording: FinishedRecording,
    ) : RecorderState

    /** It did not work. */
    public data class Failed(
        /** Why. */
        val failure: RecorderFailure,
    ) : RecorderState
}

/** What moves a session from one [RecorderState] to another. */
public sealed interface RecorderInput {
    /** A recording was asked for. */
    public data object Start : RecorderInput

    /** The sources are open. */
    public data object Prepared : RecorderInput

    /** Time and levels moved on. */
    public data class Progress(
        /** Recorded time so far. */
        val elapsed: Duration,
        /** The latest level of each source. */
        val levels: Map<SourceKind, Float> = emptyMap(),
    ) : RecorderInput

    /** Pause. */
    public data class Pause(
        /** Who pauses. */
        val by: PausedBy,
    ) : RecorderInput

    /** Go on after a pause or an interruption. */
    public data object Resume : RecorderInput

    /** The recording was taken away. */
    public data class Interrupt(
        /** By what. */
        val cause: RecordingInterruption,
    ) : RecorderInput

    /** The interruption is over. */
    public data object CanResume : RecorderInput

    /** Finish and keep. */
    public data object Stop : RecorderInput

    /** No room left. */
    public data object DiskFull : RecorderInput

    /** The files are finished. */
    public data class Finalized(
        /** The result. */
        val recording: FinishedRecording,
    ) : RecorderInput

    /** It failed. */
    public data class Fail(
        /** Why. */
        val failure: RecorderFailure,
    ) : RecorderInput

    /** Throw the recording away. */
    public data object Cancel : RecorderInput

    /** Leave a finished or failed session. */
    public data object Reset : RecorderInput
}

/** What [reduceRecorder] did. */
public sealed interface RecorderTransition {
    /** The state afterwards. */
    public val state: RecorderState

    /** A legal move. */
    public data class Moved(override val state: RecorderState) : RecorderTransition

    /** Not allowed here; the state is unchanged. */
    public data class Refused(
        override val state: RecorderState,
        /** What was refused. */
        val input: RecorderInput,
    ) : RecorderTransition
}

/** The session state machine: every legal transition is a branch here, everything else is refused. */
public fun reduceRecorder(state: RecorderState, input: RecorderInput): RecorderTransition {
    val next: RecorderState? = when (state) {
        RecorderState.Idle -> if (input == RecorderInput.Start) RecorderState.Preparing else null
        RecorderState.Preparing -> when (input) {
            RecorderInput.Prepared -> RecorderState.Recording()
            is RecorderInput.Fail -> RecorderState.Failed(input.failure)
            RecorderInput.Cancel -> RecorderState.Idle
            else -> null
        }
        is RecorderState.Recording -> when (input) {
            is RecorderInput.Progress -> RecorderState.Recording(input.elapsed, input.levels)
            is RecorderInput.Pause -> RecorderState.Paused(input.by, state.elapsed)
            is RecorderInput.Interrupt -> RecorderState.Interrupted(input.cause, state.elapsed)
            else -> ending(input, state.elapsed)
        }
        is RecorderState.Paused -> when (input) {
            RecorderInput.Resume -> RecorderState.Recording(state.elapsed)
            is RecorderInput.Interrupt -> RecorderState.Interrupted(input.cause, state.elapsed)
            else -> ending(input, state.elapsed)
        }
        is RecorderState.Interrupted -> when (input) {
            RecorderInput.CanResume -> state.copy(canResume = true)
            RecorderInput.Resume -> if (state.canResume) RecorderState.Recording(state.elapsed) else null
            is RecorderInput.Interrupt -> RecorderState.Interrupted(input.cause, state.elapsed)
            else -> ending(input, state.elapsed)
        }
        is RecorderState.Finalizing -> when (input) {
            is RecorderInput.Finalized -> RecorderState.Ready(input.recording)
            is RecorderInput.Fail -> RecorderState.Failed(input.failure)
            else -> null
        }
        is RecorderState.Ready, is RecorderState.Failed -> if (input == RecorderInput.Reset) RecorderState.Idle else null
    }
    return if (next == null) RecorderTransition.Refused(state, input) else RecorderTransition.Moved(next)
}

/** The moves every running state shares. */
private fun ending(input: RecorderInput, elapsed: Duration): RecorderState? = when (input) {
    RecorderInput.Stop -> RecorderState.Finalizing(FinalizeReason.Stopped, elapsed)
    RecorderInput.DiskFull -> RecorderState.Finalizing(FinalizeReason.DiskFull, elapsed)
    is RecorderInput.Fail -> RecorderState.Failed(input.failure)
    RecorderInput.Cancel -> RecorderState.Idle
    else -> null
}
