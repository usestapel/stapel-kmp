package stapel.recorder

import stapel.audio.AudioFailure
import stapel.audio.Interruption
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import kotlin.jvm.JvmInline
import kotlin.time.Duration

/** Who paused. */
public enum class PausedBy {
    /** The person. */
    Person,

    /** The app. */
    App,
}

/**
 * What took the recording away. Open: a recorder or a later release adds its own, so a `when` over it needs an `else`.
 */
public interface RecordingInterruption {
    /** An incoming or outgoing call. */
    public data object Call : RecordingInterruption

    /** What stapel-audio reports (audio focus lost, the app left the foreground). */
    public data class Audio(
        /** The audio interruption. */
        val interruption: Interruption,
    ) : RecordingInterruption

    /** A source went away: a microphone was unplugged, a browser tab or an application was closed. */
    public data class SourceRemoved(
        /** Which source. */
        val source: SourceKind,
    ) : RecordingInterruption
}

/**
 * Why a recording is being finished. Open, like [SourceKind].
 *
 * @property id the stable name (`stopped`).
 */
@JvmInline
public value class FinalizeReason(public val id: String) {
    /** The predefined reasons. */
    public companion object {
        /** Somebody stopped it. */
        public val Stopped: FinalizeReason = FinalizeReason("stopped")

        /** No room left: what exists is kept. */
        public val DiskFull: FinalizeReason = FinalizeReason("disk-full")

        /** The account it belongs to is no longer signed in: it is kept for that account. */
        public val AccountChanged: FinalizeReason = FinalizeReason("account-changed")

        /** The source ended (the shared browser tab was closed) and will not come back. */
        public val SourceEnded: FinalizeReason = FinalizeReason("source-ended")
    }
}

/** Why there is no recording. Open: a recorder or a later release adds its own, so a `when` over it needs an `else`. */
public interface RecorderFailure {
    /** This build has no recorder. */
    public data object NotBuiltYet : RecorderFailure

    /** Nobody is signed in: a recording has to have an owner from its first second. */
    public data object NoAccount : RecorderFailure

    /** Another recording is running. */
    public data object Busy : RecorderFailure

    /** A permission is missing. */
    public data class Permission(
        /** Which one: a microphone's, a screen recording's. */
        val permission: PermissionKind,
        /** Where it stands; [PermissionStatus.Denied]: only the system settings help. */
        val status: PermissionStatus,
    ) : RecorderFailure

    /** The device has no room for a recording. */
    public data object StorageFull : RecorderFailure

    /** The recorder's own notes cannot be read or written now (an iPhone before its first unlock): try later. */
    public data object StorageUnavailable : RecorderFailure

    /** The person deleted the recording while it ran. */
    public data object Discarded : RecorderFailure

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
        /** Who had paused it before; once the interruption is over it is [Paused] again. */
        val pausedBy: PausedBy? = null,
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
        /** How much sound was recorded before and is kept on the device: the recorder finishes it later. */
        val kept: Duration = Duration.ZERO,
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

    /** The recorder finishes by itself and keeps what there is. */
    public data class Finish(
        /** Why. */
        val reason: FinalizeReason,
    ) : RecorderInput

    /** The files are finished. */
    public data class Finalized(
        /** The result. */
        val recording: FinishedRecording,
    ) : RecorderInput

    /** It failed. */
    public data class Fail(
        /** Why. */
        val failure: RecorderFailure,
        /** How much sound is kept; null: everything recorded so far. */
        val kept: Duration? = null,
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
            is RecorderInput.Fail -> failed(input, Duration.ZERO)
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
            is RecorderInput.Interrupt -> RecorderState.Interrupted(input.cause, state.elapsed, pausedBy = state.by)
            else -> ending(input, state.elapsed)
        }
        is RecorderState.Interrupted -> when (input) {
            RecorderInput.CanResume -> state.pausedBy?.let { RecorderState.Paused(it, state.elapsed) } ?: state.copy(canResume = true)
            RecorderInput.Resume -> if (state.canResume) RecorderState.Recording(state.elapsed) else null
            is RecorderInput.Interrupt -> state.copy(cause = input.cause, canResume = false)
            else -> ending(input, state.elapsed)
        }
        is RecorderState.Finalizing -> when (input) {
            is RecorderInput.Finalized -> RecorderState.Ready(input.recording)
            is RecorderInput.Fail -> failed(input, state.elapsed)
            else -> null
        }
        is RecorderState.Ready, is RecorderState.Failed -> if (input == RecorderInput.Reset) RecorderState.Idle else null
    }
    return if (next == null) RecorderTransition.Refused(state, input) else RecorderTransition.Moved(next)
}

/** Nothing is kept of what the person deleted. */
private fun failed(input: RecorderInput.Fail, elapsed: Duration) =
    RecorderState.Failed(input.failure, if (input.failure == RecorderFailure.Discarded) Duration.ZERO else input.kept ?: elapsed)

/** The moves every running state shares. */
private fun ending(input: RecorderInput, elapsed: Duration): RecorderState? = when (input) {
    RecorderInput.Stop -> RecorderState.Finalizing(FinalizeReason.Stopped, elapsed)
    is RecorderInput.Finish -> RecorderState.Finalizing(input.reason, elapsed)
    is RecorderInput.Fail -> failed(input, elapsed)
    RecorderInput.Cancel -> RecorderState.Idle
    else -> null
}
