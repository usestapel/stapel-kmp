package stapel.recorder

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import stapel.runtime.DeviceOnlyStore
import stapel.wire.sameAccount
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The durable [RecorderOutbox] and [RecorderJournal] over a [DeviceOnlyStore]. One instance per store: two would
 * write over each other.
 *
 * Everything is one text, replaced whole, so every change is made or not made. What cannot be read is never written
 * over: a damaged recording stays in the text as it is, and a text whose checksum is wrong stays under its key while
 * the ledger goes on under the next one ([unreadable] counts both). A store that cannot be read now (an iPhone
 * before its first unlock) and a text of a newer version of this library are neither: suspending calls throw,
 * [pending] and the counts stay silent and try again.
 *
 * @param store `deviceOnlyStore(…, "recorder")` on Android and iOS; a desktop or web app supplies its own.
 * @param files where the recordings' files are now.
 * @param account who is signed in, as it changes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public class RecorderLedger(
    private val store: DeviceOnlyStore,
    private val files: RecorderFiles,
    private val account: StateFlow<RecorderAccount>,
) : RecorderOutbox, RecorderJournal {
    private val mutex = Mutex()
    private val revision = MutableStateFlow(0L)

    /** Merges and deletions that are not stored yet, in their order: every use shows them done and tries to store them. */
    private val owed = MutableStateFlow(emptyList<Owed>())

    /** Sessions this instance opened: something may still be writing their files. */
    private val running = mutableSetOf<String>()

    private val mutableDiscarded = MutableStateFlow(emptySet<String>())
    override val discarded: StateFlow<Set<String>> = mutableDiscarded.asStateFlow()

    override val pending: Flow<List<FinishedRecording>> = watch(emptyList()) { page, who ->
        if (who !is RecorderAccount.SignedIn) return@watch emptyList()
        page.recordings(RowState.Finished) { sameAccount(it.owner, who.id) }.mapNotNull { it.finished() }.sortedBy { it.startedAt }
    }

    override val orphanedCount: Flow<Int> = watch(0) { page, who -> page.orphans(who).size }

    /**
     * How many recordings, whoever's, this version cannot read; a damaged ledger counts as one, however many
     * it holds. They are kept as they are and shown nowhere else: an app tells the person that something was not lost
     * and cannot be shown.
     */
    public val unreadable: Flow<Int> = watch(0) { page, _ -> page.damaged.size + page.rows.count { !it.showable } }

    override suspend fun accepted(id: String, ownerAccountId: String): Boolean = change { page ->
        val row = page.recordings(RowState.Finished) { it.id == id && it.belongedTo(ownerAccountId) }.firstOrNull() ?: return@change false
        page.rows -= row
        page.trash = page.trash.filterNot { old -> row.files.any { it.sameFile(old.file) } }
        true
    }

    override suspend fun discardOwn(accountId: String): Unit = mutex.withLock {
        // Before the store is read: also what cannot be read now is deleted once it can be.
        owed.update { it + Deletion { row -> sameAccount(row.owner, accountId) } }
        hideOwed()
        delete(load())
    }

    override suspend fun merged(from: String, into: String) {
        if (from.isEmpty() || into.isEmpty() || sameAccount(from, into)) return
        owed.update { it + Merge(from, into) }
        change { }
    }

    override suspend fun orphaned(): List<OrphanedRecording> = look { page ->
        page.orphans(account.value).map { row ->
            OrphanedRecording(
                Instant.fromEpochMilliseconds(row.startedAt),
                row.files.map {
                    OrphanedFile(files.resolve(it.ref()), checkNotNull(it.audioFormat), FileRole(it.role), it.durationMs?.milliseconds)
                },
            )
        }
    }

    override suspend fun discardOrphaned(): Unit = mutex.withLock {
        val page = load()
        val orphans = page.orphans(account.value).mapTo(HashSet()) { it.id }
        // Only as long as they are a guest's: a merge that comes first saves them.
        val deletion = Deletion { it.guest && it.id in orphans }
        owed.update { it + deletion }
        hideOwed()
        page.apply(deletion)
        page.owed += deletion
        delete(page)
    }

    override suspend fun open(id: String, spec: RecorderSpec, startedAt: Instant): Boolean {
        val asked = signedIn() ?: return false
        return change { page ->
            val me = signedIn()?.takeIf { sameAccount(it.id, asked.id) } ?: return@change false
            require(page.rows.none { it.id == id }) { "a recording with this id is already here" }
            page.rows += Row.of(
                RowDto(
                    id, me.id, me.guest, startedAt.toEpochMilliseconds(), spec.title,
                    spec.sources.map { it.kind.id }, spec.layout.name, RowState.Open.id,
                ),
            )
            running += id
            true
        }
    }

    override suspend fun segmentOpened(id: String, segment: RecordingSegment): Boolean = change { page ->
        page.addFile(id, segment.toDto())
    }

    override suspend fun segmentClosed(id: String, segment: RecordingSegment): Boolean = change { page ->
        if (page.addFile(id, segment.toDto())) return@change true
        if (page.row(id, RowState.Discarded) != null) page.trash += Trash.of(segment.toDto())
        false
    }

    override suspend fun finish(id: String, tracks: List<RecordedTrack>, duration: Duration): FinishedRecording? {
        require(tracks.isNotEmpty()) { "a recording without a file is dropped, not finished" }
        val kept = tracks.map { it.toDto() }
        val done = change { page ->
            page.row(id, RowState.Finished)?.let { return@change it.value?.finished() }
            page.row(id, RowState.Discarded)?.let { row ->
                page.trash += (row.files + kept).map(Trash::of)
                page.rows -= row
                page.deletes = true
                return@change null
            }
            val row = page.row(id, RowState.Open) ?: return@change null
            page.trash += row.files.filterNot { old -> kept.any { it.sameFile(old) } }.map(Trash::of)
            val finished = row.with(
                "state" to JsonPrimitive(RowState.Finished.id),
                "durationMs" to JsonPrimitive(duration.inWholeMilliseconds),
                "files" to JsonArray(kept.map { it.toJson() }),
            )
            page.replace(row, finished)
            finished.value?.finished()
        }
        ended(id)
        return done
    }

    override suspend fun drop(id: String): Unit = mutex.withLock {
        running -= id
        mutableDiscarded.update { it - id }
        owed.update { it + Deletion { row -> row.id == id && row.state == RowState.Open.id } }
        delete(load())
    }

    override suspend fun unfinished(): List<UnfinishedRecording> = look { page ->
        val me = signedIn() ?: return@look emptyList()
        page.recordings(RowState.Open) { sameAccount(it.owner, me.id) }.mapNotNull { it.unfinished(it.id in running) }
    }

    private fun signedIn(): RecorderAccount.SignedIn? = account.value as? RecorderAccount.SignedIn

    private suspend fun ended(id: String) {
        mutex.withLock { running -= id }
        mutableDiscarded.update { it - id }
    }

    /** What an account sees of the store. Nothing of one account is shown while another one's is being read. */
    private fun <T> watch(nothing: T, read: (Page, RecorderAccount) -> T): Flow<T> = flow {
        var shownTo: RecorderAccount? = null
        var shown = nothing
        emitAll(
            combine(account, revision) { who, _ -> who }.transformLatest { who ->
                if (shownTo != who && shown != nothing) {
                    shown = nothing
                    emit(nothing)
                }
                var wait = 1.seconds
                while (true) {
                    val value = try {
                        look { read(it, who) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Not "nothing here": it cannot be told now.
                        delay(wait)
                        wait = (wait * 2).coerceAtMost(30.seconds)
                        continue
                    }
                    if (account.value == who) {
                        shownTo = who
                        shown = value
                        emit(value)
                        break
                    }
                    // A change cancels this; one that was taken back at once does not, and is read again.
                    account.first { it == who }
                }
            },
        )
    }.distinctUntilChanged()

    /** Reads; what an earlier run left to do is done when it can be, and does not stop the reading. */
    private suspend fun <T> look(block: (Page) -> T): T = mutex.withLock {
        val page = load()
        try {
            save(page)
            tidy(page)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Stays to be done.
        }
        block(page)
    }

    private suspend fun <T> change(block: (Page) -> T): T = mutex.withLock {
        val page = load()
        val result = block(page)
        if (page.deletes) {
            delete(page)
        } else {
            save(page)
            tidy(page)
        }
        result
    }

    /** Lists are read again without what is to be deleted, whatever becomes of the write: also when it is cancelled. */
    private fun hideOwed() = revision.update { it + 1 }

    /** Stores a [page] with deletions in it, and deletes the files. Throws when the first could not be done. */
    private suspend fun delete(page: Page) {
        try {
            save(page)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Nobody is shown any more what is to be deleted.
            revision.update { it + 1 }
            // A full disk refuses the note too: the files go first and make room for it.
            deleteTrash(page)
            save(page)
        }
        tidy(page)
    }

    /** Marks what [deletion] names; a session that runs is remembered until its recorder ends it. */
    private fun Page.apply(deletion: Deletion) {
        val stopped = mutableSetOf<String>()
        for (row in rows) {
            if (row.value == null || row.value.state == RowState.Discarded.id || !deletion.names(row.value)) continue
            trash += row.files.map(Trash::of)
            if (row.value.state == RowState.Open.id && row.id in running) {
                stopped += row.value.id
                replace(row, Row.of(row.value.copy(state = RowState.Discarded.id, title = null)))
            } else {
                rows -= row
            }
        }
        // Heard at once: the microphone must not wait for the disk.
        mutableDiscarded.update { it + stopped }
    }

    private fun Page.apply(merge: Merge) = each { row, value ->
        if (!value.guest || !sameAccount(value.owner, merge.from)) return@each row
        row.with(
            "owner" to JsonPrimitive(merge.into),
            "guest" to JsonPrimitive(false),
            "from" to JsonArray((value.from + value.owner).map(::JsonPrimitive)),
        )
    }

    /** The ledger as it should be now; nothing is written here. */
    private suspend fun load(): Page {
        val page = readPage(store)
        val due = owed.value
        for (item in due) when (item) {
            is Merge -> page.apply(item)
            is Deletion -> page.apply(item)
        }
        page.owed = due
        // A guest that signed up keeps the id: what it recorded is no longer a guest's.
        val me = signedIn()
        if (me != null && !me.guest) {
            page.each { row, value -> if (value.guest && sameAccount(value.owner, me.id)) row.with("guest" to JsonPrimitive(false)) else row }
        }
        // Whatever recorded it is gone with its process.
        val over = page.rows.filter { it.value?.state == RowState.Discarded.id && it.value.id !in running }
        page.rows -= over.toSet()
        page.trash += over.flatMap { it.files }.map(Trash::of)
        return page
    }

    private suspend fun save(page: Page) {
        val text = page.changed()
        if (text != null) {
            store.write(page.key, text)
            page.saved()
            revision.update { it + 1 }
        }
        owed.update { it - page.owed.toSet() }
    }

    /** Deletes what is to be deleted; what stays is tried again at the next use. */
    private suspend fun tidy(page: Page) {
        if (page.trash.isEmpty()) return
        deleteTrash(page)
        try {
            save(page)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next use forgets them.
        }
    }

    private suspend fun deleteTrash(page: Page) {
        page.trash = page.trash.filterNot { item ->
            val file = item.file ?: return@filterNot false
            page.uses(file) || try {
                files.storage.delete(files.resolve(file.ref()))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
    }
}
