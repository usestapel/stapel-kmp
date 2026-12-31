package stapel.recorder

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Things that happen around a long recording and change no state by themselves. Open: a recorder or a later release
 * adds its own, so a `when` over it needs an `else`.
 */
public interface RecorderEvent {
    /** The app left the foreground and recording goes on. */
    public data object EnteredBackground : RecorderEvent

    /** The screen went off and recording goes on. */
    public data object ScreenOff : RecorderEvent

    /** Room is running out. */
    public data class DiskLow(
        /** Bytes left. */
        val leftBytes: Long,
    ) : RecorderEvent

    /** A recording that was cut off was found, once its owner was signed in ([RecorderJournal.unfinished]). */
    public data class Recovered(
        /** Its session id. */
        val sessionId: String,
    ) : RecorderEvent

    /** A source now comes from another device. */
    public data class SourceChanged(
        /** Which source. */
        val source: SourceKind,
    ) : RecorderEvent
}

/** What [Recorder.start] did. */
public sealed interface RecorderStart {
    /** A session runs. */
    public class Started(
        /** The session. */
        public val session: RecorderSession,
    ) : RecorderStart

    /** Nothing was opened. */
    public data class Refused(
        /** Why. */
        val failure: RecorderFailure,
    ) : RecorderStart
}

/**
 * One recording. Calls that the state does not allow ([reduceRecorder]) do nothing. The session lives in its
 * [Recorder], not in the screen that shows it: [Recorder.active] finds it again.
 */
public interface RecorderSession {
    /** The id the finished recording keeps. */
    public val id: String

    /** Whose recording it is: show it to nobody else. */
    public val ownerAccountId: String

    /** What was asked for. */
    public val spec: RecorderSpec

    /** Where it stands. */
    public val state: StateFlow<RecorderState>

    /** Pauses. */
    public suspend fun pause(by: PausedBy = PausedBy.Person)

    /** Goes on. */
    public suspend fun resume()

    /** Finishes and keeps. */
    public suspend fun stop()

    /** Throws the recording away; throws when something of it stayed for now ([RecorderJournal.drop]). */
    public suspend fun cancel()

    /** Leaves a finished or failed session, which deletes nothing; does nothing while it runs. */
    public suspend fun close()
}

/** Makes long recordings. The default is [UnavailableRecorder]. */
public interface Recorder {
    /** What works on this platform. */
    public suspend fun capabilities(): RecorderCapabilities

    /**
     * The session that was started and not left yet ([RecorderSession.close], or a cancel), running or ended; null
     * when there is none. A screen that is made again (a rotation, a way back) goes on with it. Set before [start]
     * returns; null while its owner is not the one signed in. [RecorderAccount.Unknown] only hides it: recording goes on,
     * and it is back when the same account is. On [RecorderAccount.SignedOut] or another account the recording is
     * finished and kept for its owner ([FinalizeReason.AccountChanged]).
     */
    public val active: StateFlow<RecorderSession?>

    /**
     * Starts a session, in place of one that has ended. It shows no permission prompt: without a permission the
     * answer is [RecorderFailure.Permission], and asking comes before (stapel-permissions). Only a choice that the
     * platform ties to the recording itself, such as the browser's list of tabs, is part of a start.
     */
    public suspend fun start(spec: RecorderSpec = RecorderSpec()): RecorderStart

    /** What happens around recordings. */
    public val events: Flow<RecorderEvent>
}

/** No recorder: every source is [SourceAvailability.NotBuiltYet] and every start is refused. */
public object UnavailableRecorder : Recorder {
    override suspend fun capabilities(): RecorderCapabilities = RecorderCapabilities()

    override suspend fun start(spec: RecorderSpec): RecorderStart = RecorderStart.Refused(RecorderFailure.NotBuiltYet)

    override val active: StateFlow<RecorderSession?> = MutableStateFlow(null)

    override val events: Flow<RecorderEvent> = emptyFlow()
}

/** Shows outside the app that a recording runs (an Android foreground notification, an iOS Live Activity). */
public interface RecordingPresence {
    /** A session is running or being finished ([RecorderState.Finalizing]: the app must stay alive), or changed its state. */
    public fun show(sessionId: String, state: RecorderState) {}

    /** No session runs any more. */
    public fun hide(sessionId: String) {}

    /** Holder of [None]. */
    public companion object {
        /** Shows nothing. */
        public val None: RecordingPresence = object : RecordingPresence {}
    }
}
