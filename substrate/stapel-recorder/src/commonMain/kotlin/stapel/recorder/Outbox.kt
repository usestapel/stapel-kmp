package stapel.recorder

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Finished recordings waiting to be taken over, per account. It has no retry, progress or network. Whoever takes a
 * recording stores it first and then calls [accepted]; a crash in between offers it again under the same id.
 */
public interface RecorderOutbox {
    /** The signed-in account's recordings, oldest first; empty for anybody else. */
    public val pending: Flow<List<FinishedRecording>>

    /**
     * The files of [id] are somebody else's now: forgets it, deletes nothing. Works whoever is signed in.
     *
     * @param ownerAccountId [FinishedRecording.ownerAccountId] as it was taken; a guest's id still counts after a merge.
     * @return false when no such recording waits here: it was accepted before, or it was deleted and its files with it.
     */
    public suspend fun accepted(id: String, ownerAccountId: String): Boolean

    /**
     * Deletes every recording of [accountId], unfinished ones included, files too. Only for a person who chose
     * "delete" at sign-out, and with the id of the account that person was looking at: whoever is signed in by the
     * time this runs loses nothing. A session that is still running learns it from [RecorderJournal.discarded].
     *
     * When it throws, the deletion is not finished: tell the person so. It is not taken back either: this instance
     * shows and offers none of these recordings any more and finishes the deletion at its next use that can. Their
     * sound is deleted first where the ledger itself cannot be written. After a restart only a new call goes on; what
     * was not deleted by then is listed again.
     */
    public suspend fun discardOwn(accountId: String)

    /**
     * What the guest [from] recorded belongs to the account [into] from now on; recordings of an account that is no
     * guest never move. Only for the session's explicit "merged" change, never for an account switch. When it throws,
     * nothing has moved: the next call of any kind on the same instance moves them, after a restart only this call
     * does, so repeat it until it returns.
     */
    public suspend fun merged(from: String, into: String)

    /** How many recordings of lost guest sessions are here; 0 unless [RecorderAccount.SignedOut]. */
    public val orphanedCount: Flow<Int>

    /** The orphaned recordings, to save their files; empty unless [RecorderAccount.SignedOut]. Removes nothing. */
    public suspend fun orphaned(): List<OrphanedRecording>

    /** Deletes exactly the orphaned recordings; does nothing unless [RecorderAccount.SignedOut]. Throws as [discardOwn]. */
    public suspend fun discardOrphaned()
}

/**
 * What a recorder writes while it records, so that a crash loses the open segment at most. Calls name the session,
 * not the signed-in account: a recording is finished for its owner whoever is signed in by then.
 *
 * Every call throws when the store cannot be read or written now, and then nothing has changed; [drop], and [finish] of
 * a session that was deleted, are deletions: what they could do is done, and the next use of any kind does the rest.
 */
public interface RecorderJournal {
    /**
     * Notes a new session and its owner, the account signed in when this is called; false (nothing noted) when nobody
     * is, or when somebody else is by the time it is noted. An [id] that is here already throws.
     */
    public suspend fun open(id: String, spec: RecorderSpec, startedAt: Instant): Boolean

    /**
     * Notes the file of [segment] before anything is written to it, so that it can always be found and deleted; the
     * files of the finished tracks too, with [FileRole.Track]. False when the session is not open (it was deleted): write nothing.
     */
    public suspend fun segmentOpened(id: String, segment: RecordingSegment): Boolean

    /**
     * Notes a closed segment. False when the session is not open; the file of a session that was deleted is deleted
     * then, any other file is left alone.
     */
    public suspend fun segmentClosed(id: String, segment: RecordingSegment): Boolean

    /**
     * Moves the session into the outbox with its finished [tracks] (at least one) and deletes the noted files not
     * among them. A second call returns the same recording. Null for a session that is not there; when it was
     * deleted meanwhile, the files of [tracks] are deleted too.
     */
    public suspend fun finish(id: String, tracks: List<RecordedTrack>, duration: Duration): FinishedRecording?

    /**
     * The session was cancelled: forgets it and deletes its files, also when the disk is full. A finished recording
     * stays. When it throws, something of it is still here: this instance shows it nowhere and finishes at its next
     * use that can; after a restart what is left is [unfinished] again.
     */
    public suspend fun drop(id: String)

    /**
     * The signed-in account's unfinished sessions; empty while nobody is signed in. What to recover: ask each time an
     * account becomes known, not only when the app starts, and after a [RecorderState.Failed] that kept sound. The
     * recorder's own session is among them, marked [UnfinishedRecording.running]: leave it alone while it records.
     */
    public suspend fun unfinished(): List<UnfinishedRecording>

    /**
     * Sessions of this process whose recording was deleted while they ran. A recorder stops capturing at once and
     * ends such a session with [drop] or [finish], which takes it off this set.
     */
    public val discarded: StateFlow<Set<String>>
}
