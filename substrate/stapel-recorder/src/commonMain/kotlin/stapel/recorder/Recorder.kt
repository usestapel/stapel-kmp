package stapel.recorder

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** Things that happen around a long recording and change no state by themselves. */
public sealed interface RecorderEvent {
    /** The app left the foreground and recording goes on. */
    public data object EnteredBackground : RecorderEvent

    /** The screen went off and recording goes on. */
    public data object ScreenOff : RecorderEvent

    /** Room is running out. */
    public data class DiskLow(
        /** Bytes left. */
        val leftBytes: Long,
    ) : RecorderEvent

    /** A recording cut off by a crash was found at this start. */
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

/** One recording. Calls that the state does not allow ([reduceRecorder]) do nothing. */
public interface RecorderSession {
    /** The id the finished recording keeps. */
    public val id: String

    /** What was asked for. */
    public val spec: RecorderSpec

    /** Where it stands. */
    public val state: StateFlow<RecorderState>

    /** Pauses. */
    public suspend fun pause()

    /** Goes on. */
    public suspend fun resume()

    /** Finishes and keeps. */
    public suspend fun stop()

    /** Throws the recording away. */
    public suspend fun cancel()
}

/** Makes long recordings. The default is [UnavailableRecorder]. */
public interface Recorder {
    /** What works on this platform. */
    public suspend fun capabilities(): RecorderCapabilities

    /** Starts a session. */
    public suspend fun start(spec: RecorderSpec = RecorderSpec()): RecorderStart

    /** What happens around recordings. */
    public val events: Flow<RecorderEvent>
}

/** No recorder: every source is [SourceAvailability.NotBuiltYet] and every start is refused. */
public object UnavailableRecorder : Recorder {
    override suspend fun capabilities(): RecorderCapabilities = RecorderCapabilities()

    override suspend fun start(spec: RecorderSpec): RecorderStart = RecorderStart.Refused(RecorderFailure.NotBuiltYet)

    override val events: Flow<RecorderEvent> = emptyFlow()
}

/** Shows outside the app that a recording runs (an Android foreground notification, an iOS Live Activity). */
public interface RecordingPresence {
    /** A session is running or changed its state. */
    public fun show(sessionId: String, state: RecorderState) {}

    /** No session runs any more. */
    public fun hide(sessionId: String) {}

    /** Holder of [None]. */
    public companion object {
        /** Shows nothing. */
        public val None: RecordingPresence = object : RecordingPresence {}
    }
}
