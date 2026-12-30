package stapel.recorder

import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Finished recordings waiting to be taken over, per account. It has no retry, progress or network. Whoever takes a
 * recording stores it first and then calls [accepted]; a crash in between offers it again under the same id.
 */
public interface RecorderOutbox {
    /** The signed-in account's recordings, oldest first; empty for anybody else. */
    public val pending: Flow<List<FinishedRecording>>

    /** The files of [id] are somebody else's now: forgets it, deletes nothing. A second call does nothing. */
    public suspend fun accepted(id: String)

    /**
     * Deletes the signed-in account's recordings, unfinished ones included, files too. Only for a person who chose
     * "delete" at sign-out: nothing else calls it.
     */
    public suspend fun discardOwn()

    /**
     * Ownership moves from the guest [from] to the account [into]. Only for the session's explicit "merged" change,
     * never for an account switch. Once it has returned, or has failed after being noted, the next call of any kind
     * finishes it.
     */
    public suspend fun merged(from: String, into: String)

    /** How many recordings of lost guest sessions are here; 0 unless [RecorderAccount.SignedOut]. */
    public val orphanedCount: Flow<Int>

    /** The orphaned recordings, to save their files; empty unless [RecorderAccount.SignedOut]. Removes nothing. */
    public suspend fun orphaned(): List<OrphanedRecording>

    /** Deletes exactly the orphaned recordings; does nothing unless [RecorderAccount.SignedOut]. */
    public suspend fun discardOrphaned()
}

/**
 * What a recorder writes while it records, so that a crash loses the open segment at most. Calls name the session,
 * not the signed-in account: a recording is finished for its owner whoever is signed in by then.
 */
public interface RecorderJournal {
    /** Notes a new session and its owner, the account signed in now; false (nothing noted) when nobody is. */
    public suspend fun open(id: String, spec: RecorderSpec, startedAt: Instant): Boolean

    /** Notes a closed segment. */
    public suspend fun segmentClosed(id: String, segment: RecordingSegment)

    /**
     * Moves the session into the outbox with its finished [tracks] and deletes the segment files not among them.
     * A second call returns the same recording; null for a session that is not there.
     */
    public suspend fun finish(id: String, tracks: List<RecordedTrack>, duration: Duration): FinishedRecording?

    /** The session was cancelled: forgets it and deletes its files. */
    public suspend fun drop(id: String)

    /** The signed-in account's unfinished sessions (after a crash: what to recover). */
    public suspend fun unfinished(): List<UnfinishedRecording>
}
