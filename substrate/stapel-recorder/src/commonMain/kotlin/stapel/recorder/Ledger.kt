package stapel.recorder

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import stapel.audio.AudioFileFormat
import stapel.runtime.DeviceOnlyStore
import stapel.wire.sameAccount
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * The durable [RecorderOutbox] and [RecorderJournal] over a [DeviceOnlyStore]. One instance per store: two would
 * write over each other. What the store cannot read is thrown, never overwritten.
 *
 * @param store `deviceOnlyStore(…, "recorder")` on Android and iOS; a desktop or web app supplies its own.
 * @param files where the recordings' files are now.
 * @param account who is signed in, as it changes.
 */
public class RecorderLedger(
    private val store: DeviceOnlyStore,
    private val files: RecorderFiles,
    private val account: StateFlow<RecorderAccount>,
) : RecorderOutbox, RecorderJournal {
    private val mutex = Mutex()
    private val revision = MutableStateFlow(0L)

    override val pending: Flow<List<FinishedRecording>> = combine(account, revision) { _, _ -> }
        .map { locked { own(it).map { entry -> entry.toPublic() } } }
        .distinctUntilChanged()

    override val orphanedCount: Flow<Int> = combine(account, revision) { _, _ -> }
        .map { locked { orphans(it).size } }
        .distinctUntilChanged()

    override suspend fun accepted(id: String): Unit = change { docs ->
        val me = signedIn() ?: return@change
        docs.outbox = docs.outbox.copy(items = docs.outbox.items.filterNot { it.id == id && sameAccount(it.owner, me.id) })
    }

    override suspend fun discardOwn(): Unit = change { docs ->
        val me = signedIn() ?: return@change
        val ids = docs.outbox.items.filter { sameAccount(it.owner, me.id) }.map { it.id } +
            docs.journal.sessions.filter { sameAccount(it.owner, me.id) }.map { it.id }
        discard(docs, ids)
    }

    override suspend fun merged(from: String, into: String) {
        if (from.isEmpty() || into.isEmpty() || sameAccount(from, into)) return
        change { docs ->
            docs.intent = docs.intent.copy(merges = docs.intent.merges + MergeDto(from, into))
            docs.saveIntent()
            docs.runIntent()
        }
    }

    override suspend fun orphaned(): List<OrphanedRecording> = locked { docs ->
        orphans(docs).map { entry ->
            OrphanedRecording(
                Instant.fromEpochMilliseconds(entry.startedAt),
                entry.files.map { OrphanedFile(files.resolve(it.ref()), AudioFileFormat.valueOf(it.format)) },
            )
        }
    }

    override suspend fun discardOrphaned(): Unit = change { docs -> discard(docs, orphans(docs).map { it.id }) }

    override suspend fun open(id: String, spec: RecorderSpec, startedAt: Instant): Boolean = change { docs ->
        val me = signedIn() ?: return@change false
        val session = SessionDto(
            id, me.id, me.guest, startedAt.toEpochMilliseconds(), spec.title,
            spec.sources.map { it.kind.id }, spec.layout.name,
        )
        docs.journal = JournalDto(docs.journal.sessions.filterNot { it.id == id } + session)
        true
    }

    override suspend fun segmentClosed(id: String, segment: RecordingSegment): Unit = change { docs ->
        val added = segment.toDto()
        docs.journal = JournalDto(
            docs.journal.sessions.map { if (it.id == id) it.copy(files = it.files.filterNot { f -> f.sameFile(added) } + added) else it },
        )
    }

    override suspend fun finish(id: String, tracks: List<RecordedTrack>, duration: Duration): FinishedRecording? = change { docs ->
        docs.outbox.items.firstOrNull { it.id == id }?.let { return@change it.toPublic() }
        val session = docs.journal.sessions.firstOrNull { it.id == id } ?: return@change null
        val kept = tracks.map { FileDto(it.source.id, it.file.area, it.file.path, it.format.name, 0, it.duration.inWholeMilliseconds) }
        val item = ItemDto(
            id, session.owner, session.guest, session.startedAt, session.title, session.sources,
            duration.inWholeMilliseconds, kept,
        )
        val unused = session.files.filterNot { old -> kept.any { it.sameFile(old) } }
        docs.outbox = docs.outbox.copy(items = docs.outbox.items + item, trash = docs.outbox.trash + unused)
        docs.saveOutbox()
        docs.journal = JournalDto(docs.journal.sessions.filterNot { it.id == id })
        item.toPublic()
    }

    override suspend fun drop(id: String): Unit = change { docs ->
        if (docs.journal.sessions.any { it.id == id }) discard(docs, listOf(id))
    }

    override suspend fun unfinished(): List<UnfinishedRecording> = locked { docs ->
        val me = signedIn() ?: return@locked emptyList()
        docs.journal.sessions.filter { sameAccount(it.owner, me.id) }.map { s ->
            UnfinishedRecording(
                s.id, Instant.fromEpochMilliseconds(s.startedAt), s.title, s.sources.map(::SourceKind),
                TrackLayout.valueOf(s.layout),
                s.files.map {
                    RecordingSegment(SourceKind(it.source), it.ref(), AudioFileFormat.valueOf(it.format), it.order, it.durationMs.milliseconds)
                },
            )
        }
    }

    private fun signedIn(): RecorderAccount.SignedIn? = account.value as? RecorderAccount.SignedIn

    private fun own(docs: Docs): List<ItemDto> {
        val me = signedIn() ?: return emptyList()
        return docs.outbox.items.filter { sameAccount(it.owner, me.id) }.sortedBy { it.startedAt }
    }

    private fun orphans(docs: Docs): List<Orphan> {
        if (account.value != RecorderAccount.SignedOut) return emptyList()
        return docs.outbox.items.filter { it.guest }.map { Orphan(it.id, it.startedAt, it.files) } +
            docs.journal.sessions.filter { it.guest }.map { Orphan(it.id, it.startedAt, it.files) }
    }

    private suspend fun discard(docs: Docs, ids: List<String>) {
        if (ids.isEmpty()) return
        docs.intent = docs.intent.copy(discard = docs.intent.discard + ids)
        docs.saveIntent()
        docs.runIntent()
    }

    /** Reads everything, finishes what an earlier crash or failure left, then runs [block]. */
    private suspend fun <T> locked(block: suspend (Docs) -> T): T = mutex.withLock {
        val docs = Docs(
            read(JOURNAL, JournalDto.serializer()) ?: JournalDto(),
            read(OUTBOX, OutboxDto.serializer()) ?: OutboxDto(),
            read(INTENT, IntentDto.serializer()) ?: IntentDto(),
        )
        docs.settle()
        block(docs)
    }

    private suspend fun <T> change(block: suspend (Docs) -> T): T {
        val result = locked { docs -> block(docs).also { docs.save() } }
        revision.update { it + 1 }
        return result
    }

    private suspend fun <T> read(key: String, serializer: kotlinx.serialization.KSerializer<T>): T? =
        store.read(key)?.let { json.decodeFromString(serializer, it) }

    private inner class Docs(var journal: JournalDto, var outbox: OutboxDto, var intent: IntentDto) {
        private var storedJournal = journal
        private var storedOutbox = outbox

        suspend fun settle() {
            runIntent()
            // A finish that noted the recording and did not get to forget the session.
            val done = outbox.items.mapTo(HashSet()) { it.id }
            journal = JournalDto(journal.sessions.filterNot { it.id in done })
            // A guest that signed up keeps the id: what it recorded is no longer a guest's.
            val me = signedIn()
            if (me != null && !me.guest) {
                journal = JournalDto(journal.sessions.map { if (it.guest && sameAccount(it.owner, me.id)) it.copy(guest = false) else it })
                outbox = outbox.copy(items = outbox.items.map { if (it.guest && sameAccount(it.owner, me.id)) it.copy(guest = false) else it })
            }
            save()
            emptyTrash()
        }

        /** Every step may be repeated: the note goes last. */
        suspend fun runIntent() {
            if (intent.merges.isEmpty() && intent.discard.isEmpty()) return
            for (merge in intent.merges) {
                journal = JournalDto(
                    journal.sessions.map { if (sameAccount(it.owner, merge.from)) it.copy(owner = merge.into, guest = false) else it },
                )
                outbox = outbox.copy(
                    items = outbox.items.map { if (sameAccount(it.owner, merge.from)) it.copy(owner = merge.into, guest = false) else it },
                )
            }
            val gone = intent.discard.toSet()
            val trash = outbox.items.filter { it.id in gone }.flatMap { it.files } +
                journal.sessions.filter { it.id in gone }.flatMap { it.files }
            outbox = outbox.copy(items = outbox.items.filterNot { it.id in gone }, trash = outbox.trash + trash)
            saveOutbox()
            journal = JournalDto(journal.sessions.filterNot { it.id in gone })
            saveJournal()
            intent = IntentDto()
            saveIntent()
            emptyTrash()
        }

        private suspend fun emptyTrash() {
            if (outbox.trash.isEmpty()) return
            val left = outbox.trash.filterNot { files.storage.delete(files.resolve(it.ref())) }
            outbox = outbox.copy(trash = left)
            saveOutbox()
        }

        suspend fun saveIntent() {
            val empty = intent.merges.isEmpty() && intent.discard.isEmpty()
            store.write(INTENT, if (empty) null else json.encodeToString(IntentDto.serializer(), intent))
        }

        suspend fun saveOutbox() {
            if (outbox == storedOutbox) return
            store.write(OUTBOX, json.encodeToString(OutboxDto.serializer(), outbox))
            storedOutbox = outbox
        }

        private suspend fun saveJournal() {
            if (journal == storedJournal) return
            store.write(JOURNAL, json.encodeToString(JournalDto.serializer(), journal))
            storedJournal = journal
        }

        suspend fun save() {
            saveOutbox()
            saveJournal()
        }
    }

    private companion object {
        const val JOURNAL = "journal"
        const val OUTBOX = "outbox"
        const val INTENT = "intent"
        val json = Json { ignoreUnknownKeys = true }
    }
}

private class Orphan(val id: String, val startedAt: Long, val files: List<FileDto>)

@Serializable
private data class FileDto(
    val source: String,
    val area: String,
    val path: String,
    val format: String,
    val order: Int,
    val durationMs: Long,
) {
    fun ref() = FileRef(area, path)

    fun sameFile(other: FileDto) = area == other.area && path == other.path
}

@Serializable
private data class SessionDto(
    val id: String,
    val owner: String,
    val guest: Boolean,
    val startedAt: Long,
    val title: String?,
    val sources: List<String>,
    val layout: String,
    val files: List<FileDto> = emptyList(),
)

@Serializable
private data class ItemDto(
    val id: String,
    val owner: String,
    val guest: Boolean,
    val startedAt: Long,
    val title: String?,
    val sources: List<String>,
    val durationMs: Long,
    val files: List<FileDto>,
) {
    fun toPublic() = FinishedRecording(
        id,
        owner,
        files.map { RecordedTrack(SourceKind(it.source), it.ref(), AudioFileFormat.valueOf(it.format), it.durationMs.milliseconds) },
        durationMs.milliseconds,
        Instant.fromEpochMilliseconds(startedAt),
        title,
        sources.map(::SourceKind),
    )
}

private fun RecordingSegment.toDto() =
    FileDto(source.id, file.area, file.path, format.name, order, duration.inWholeMilliseconds)

@Serializable
private data class JournalDto(val sessions: List<SessionDto> = emptyList())

@Serializable
private data class OutboxDto(val items: List<ItemDto> = emptyList(), val trash: List<FileDto> = emptyList())

@Serializable
private data class MergeDto(val from: String, val into: String)

@Serializable
private data class IntentDto(val merges: List<MergeDto> = emptyList(), val discard: List<String> = emptyList())
