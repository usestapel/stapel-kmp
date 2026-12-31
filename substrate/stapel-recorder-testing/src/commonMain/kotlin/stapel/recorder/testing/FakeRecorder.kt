package stapel.recorder.testing

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import stapel.audio.AudioFileFormat
import stapel.recorder.FileRef
import stapel.recorder.FinalizeReason
import stapel.recorder.FinishedRecording
import stapel.recorder.PausedBy
import stapel.recorder.RecordedTrack
import stapel.recorder.Recorder
import stapel.recorder.RecorderAccount
import stapel.recorder.RecorderCapabilities
import stapel.recorder.RecorderEvent
import stapel.recorder.RecorderFailure
import stapel.recorder.RecorderInput
import stapel.recorder.RecorderJournal
import stapel.recorder.RecorderSession
import stapel.recorder.RecorderSpec
import stapel.recorder.RecorderStart
import stapel.recorder.RecorderState
import stapel.recorder.RecorderTransition
import stapel.recorder.RecordingPresence
import stapel.recorder.SourceAvailability
import stapel.recorder.SourceKind
import stapel.recorder.TrackLayout
import stapel.recorder.reduceRecorder
import stapel.wire.sameAccount
import kotlin.time.Duration
import kotlin.time.Instant

/** A microphone that works, in separate tracks. */
public val FakeCapabilities: RecorderCapabilities = RecorderCapabilities(
    sources = mapOf(SourceKind.Microphone to SourceAvailability.Available),
    combinations = setOf(setOf(SourceKind.Microphone)),
    layouts = setOf(TrackLayout.SeparateTracks),
)

/**
 * A [Recorder] a test drives: a started session stands in [RecorderState.Preparing] until told otherwise. It follows
 * no account by itself: tell it with [follow].
 *
 * @param journal when given, sessions are noted in it and [FakeRecorderSession.finalized] fills its outbox.
 * @param presence told about the session's states.
 */
public class FakeRecorder(
    private val journal: RecorderJournal? = null,
    private val presence: RecordingPresence = RecordingPresence.None,
) : Recorder {
    /** What [capabilities] answers. */
    public var answer: RecorderCapabilities = FakeCapabilities

    /** When set, the next starts are refused with it. */
    public var refusal: RecorderFailure? = null

    private val mutableEvents = MutableSharedFlow<RecorderEvent>(extraBufferCapacity = 16)
    /** What [emit] publishes. */
    override val events: Flow<RecorderEvent> = mutableEvents

    private val mutableActive = MutableStateFlow<RecorderSession?>(null)
    /** The last session, until it is left. */
    override val active: StateFlow<RecorderSession?> = mutableActive.asStateFlow()

    /** Every session started, in order. */
    public val sessions: MutableList<FakeRecorderSession> = mutableListOf()

    /** The last session. */
    public val session: FakeRecorderSession get() = sessions.last()

    /** [answer]. */
    override suspend fun capabilities(): RecorderCapabilities = answer

    /** Starts a [FakeRecorderSession]; refused with [refusal], while another session runs, or without an account. */
    override suspend fun start(spec: RecorderSpec): RecorderStart {
        refusal?.let { return RecorderStart.Refused(it) }
        val live = sessions.lastOrNull()?.state?.value
        if (live != null && live !is RecorderState.Ready && live !is RecorderState.Failed && live != RecorderState.Idle) {
            return RecorderStart.Refused(RecorderFailure.Busy)
        }
        val id = "fake-${sessions.size + 1}"
        val opened = try {
            journal?.open(id, spec, Instant.fromEpochMilliseconds(0))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return RecorderStart.Refused(RecorderFailure.StorageUnavailable)
        }
        if (opened == false) return RecorderStart.Refused(RecorderFailure.NoAccount)
        val session = FakeRecorderSession(id, owner, spec, journal, presence) { left ->
            mutableActive.compareAndSet(left, null)
        }
        session.send(RecorderInput.Start)
        sessions += session
        mutableActive.value = session
        return RecorderStart.Started(session)
    }

    /** The owner of the next sessions, as the journal was told by its account. */
    public var owner: String = "fake"

    /**
     * The account is [account] now. [RecorderAccount.Unknown] only hides the session; its owner finds it again; anybody
     * else, or nobody, ends it with what it has.
     */
    public fun follow(account: RecorderAccount) {
        val last = sessions.lastOrNull() ?: return
        if (account is RecorderAccount.SignedIn && sameAccount(account.id, last.ownerAccountId)) {
            if (last.state.value != RecorderState.Idle) mutableActive.value = last
            return
        }
        mutableActive.value = null
        if (account != RecorderAccount.Unknown) last.send(RecorderInput.Finish(FinalizeReason.AccountChanged))
    }

    /** Nobody is signed in any more: [follow] with [RecorderAccount.SignedOut]. */
    public fun leave(): Unit = follow(RecorderAccount.SignedOut)

    /** Publishes [event]. */
    public fun emit(event: RecorderEvent) {
        mutableEvents.tryEmit(event)
    }
}

/** A session of [FakeRecorder]. */
public class FakeRecorderSession internal constructor(
    /** `fake-1`, `fake-2` and so on. */
    override val id: String,
    /** [FakeRecorder.owner] at the start. */
    override val ownerAccountId: String,
    /** What the session was started with. */
    override val spec: RecorderSpec,
    private val journal: RecorderJournal?,
    private val presence: RecordingPresence,
    private val left: (RecorderSession) -> Unit,
) : RecorderSession {
    private val mutable = MutableStateFlow<RecorderState>(RecorderState.Idle)
    /** Changes through [send]. */
    override val state: StateFlow<RecorderState> = mutable.asStateFlow()

    /** Applies [input] as a platform recorder would. */
    public fun send(input: RecorderInput): RecorderTransition {
        val transition = reduceRecorder(mutable.value, input)
        mutable.value = transition.state
        if (transition is RecorderTransition.Moved && transition.state == RecorderState.Idle) left(this)
        when (transition.state) {
            is RecorderState.Recording, is RecorderState.Paused, is RecorderState.Interrupted, is RecorderState.Finalizing -> presence.show(id, transition.state)
            else -> presence.hide(id)
        }
        return transition
    }

    /** Pauses. */
    override suspend fun pause(by: PausedBy) {
        send(RecorderInput.Pause(by))
    }

    /** Goes on. */
    override suspend fun resume() {
        send(RecorderInput.Resume)
    }

    /** Stops; [finalized] completes the recording. */
    override suspend fun stop() {
        send(RecorderInput.Stop)
    }

    /** Cancels and drops the session from the journal. */
    override suspend fun cancel() {
        if (send(RecorderInput.Cancel) is RecorderTransition.Moved) journal?.drop(id)
    }

    /** Leaves an ended session. */
    override suspend fun close() {
        send(RecorderInput.Reset)
    }

    /** Finishes a [RecorderState.Finalizing] session with one track per source; one that was deleted meanwhile fails. */
    public suspend fun finalized() {
        val finalizing = state.value as? RecorderState.Finalizing ?: return
        val tracks = spec.sources.map { track(it.kind, finalizing.elapsed) }
        val recording = if (journal == null) {
            FinishedRecording(
                id, ownerAccountId, tracks, finalizing.elapsed, Instant.fromEpochMilliseconds(0), spec.title, spec.sources.map { it.kind },
            )
        } else {
            journal.finish(id, tracks, finalizing.elapsed) ?: run {
                send(RecorderInput.Fail(RecorderFailure.Discarded))
                return
            }
        }
        send(RecorderInput.Finalized(recording))
    }

    private fun track(source: SourceKind, duration: Duration) =
        RecordedTrack(source, FileRef("fake", "$id-${source.id}.wav"), AudioFileFormat.Wav, duration)
}
