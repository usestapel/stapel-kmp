package stapel.recorder

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import stapel.audio.AudioFileFormat
import stapel.result.InternalStapelApi
import stapel.runtime.CheckedText
import stapel.runtime.DeviceOnlyStore
import stapel.wire.sameAccount
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

private const val KEY = "ledger"

/** Raised only when an older version would misread the text; an added field does not need it. */
private const val VERSION = 1

private val json = Json { ignoreUnknownKeys = true }

/** The ledger in use; damaged ones stay where they are and the next place is used. Throws what the store throws. */
@OptIn(InternalStapelApi::class)
internal suspend fun readPage(store: DeviceOnlyStore): Page {
    var root: JsonObject? = null
    val place = CheckedText.find(KEY, { text -> ledgerOf(text).also { root = it } != null }) { store.read(it) }
    return Page(place.key, root, place.damaged)
}

private fun ledgerOf(text: String): JsonObject? {
    val root = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    } ?: return null
    val version = (root["version"] as? JsonPrimitive)?.intOrNull ?: return null
    check(version <= VERSION) { "the recorder's ledger was written by a newer version ($version)" }
    return root.takeIf { it["recordings"] is JsonArray && it["trash"] is JsonArray }
}

/** The ledger's text, taken apart. What this version does not know in it is carried along. */
internal class Page(val key: String, private var root: JsonObject?, val damaged: List<String>) {
    var rows: List<Row> = (root?.get("recordings") as? JsonArray).orEmpty().map(::Row)
    var trash: List<Trash> = (root?.get("trash") as? JsonArray).orEmpty().map(::Trash)

    /** What [rows] show as done already. */
    var owed: List<Owed> = emptyList()

    /** Whether a deletion ends with this page: its files go even when it cannot be stored. */
    var deletes = false

    private fun now() = JsonObject(
        root.orEmpty() + mapOf(
            "version" to JsonPrimitive(VERSION),
            "recordings" to JsonArray(rows.map { it.raw }),
            "trash" to JsonArray(trash.map { it.raw }),
        ),
    )

    /** The text to store, null when the stored one says the same. */
    @OptIn(InternalStapelApi::class)
    fun changed(): String? {
        val now = now()
        if (now == root || (root == null && rows.isEmpty() && trash.isEmpty())) return null
        return CheckedText.wrap(json.encodeToString(JsonObject.serializer(), now))
    }

    fun saved() {
        root = now()
    }

    fun each(change: (Row, RowDto) -> Row) {
        rows = rows.map { row -> row.value?.let { change(row, it) } ?: row }
    }

    fun replace(old: Row, new: Row) {
        rows = rows.map { if (it === old) new else it }
    }

    fun row(id: String, state: RowState): Row? = rows.firstOrNull { it.value?.id == id && it.value.state == state.id }

    fun recordings(state: RowState, which: (RowDto) -> Boolean): List<Row> =
        rows.filter { it.value != null && it.value.state == state.id && which(it.value) }

    fun orphans(who: RecorderAccount): List<RowDto> =
        if (who != RecorderAccount.SignedOut) emptyList()
        else rows.mapNotNull { row -> row.value?.takeIf { it.guest && row.showable && it.state != RowState.Discarded.id } }

    /** Adds [file] to the open recording [id], in place of an older note of the same file; false when there is none. */
    fun addFile(id: String, file: FileDto): Boolean {
        val row = row(id, RowState.Open) ?: return false
        val others = ((row.raw as? JsonObject)?.get("files") as? JsonArray).orEmpty().filterNot { fileOf(it)?.sameFile(file) == true }
        replace(row, row.with("files" to JsonArray(others + file.toJson())))
        return true
    }

    /** Whether a recording still needs [file]; one that cannot be read, and a damaged ledger, do when they mention it. */
    fun uses(file: FileDto): Boolean = damaged.any { JsonPrimitive(file.path).toString().trim('"') in it } || rows.any { row ->
        when (row.value?.state) {
            null -> JsonPrimitive(file.path).toString() in row.raw.toString()
            RowState.Discarded.id -> false
            else -> row.files.any { it.sameFile(file) }
        }
    }
}

/** Something a person or the session decided that has to be stored. */
internal sealed interface Owed

/** Everything of the guest [from] is [into]'s. */
internal class Merge(val from: String, val into: String) : Owed

/** The recordings that [names] are deleted. */
internal class Deletion(val names: (RowDto) -> Boolean) : Owed

internal enum class RowState(val id: String) {
    /** Being recorded, or cut off. */
    Open("open"),

    /** In the outbox. */
    Finished("finished"),

    /** Deleted while its recorder was at work: its files are deleted once more when that ends. */
    Discarded("discarded"),
}

/** One recording as stored; [value] is null when this version cannot read it. */
internal class Row(val raw: JsonElement) {
    val value: RowDto? = decode(RowDto.serializer(), raw)
        ?.takeIf { dto -> RowState.entries.any { it.id == dto.state } && dto.files.all { it.valid } }

    val id: String? get() = value?.id ?: ((raw as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull

    val files: List<FileDto> get() = value?.files.orEmpty()

    /** Whether nothing in it is unknown to this version. */
    val showable: Boolean
        get() = value != null && value.trackLayout != null && value.files.all { it.audioFormat != null }

    fun with(vararg fields: Pair<String, JsonElement>): Row = Row(JsonObject((raw as JsonObject) + fields))

    companion object {
        fun of(value: RowDto): Row = Row(json.encodeToJsonElement(RowDto.serializer(), value))
    }
}

/** A file to delete; [file] is null when this version cannot read it. */
internal class Trash(val raw: JsonElement) {
    val file: FileDto? = fileOf(raw)

    companion object {
        fun of(file: FileDto): Trash = Trash(file.toJson())
    }
}

private fun <T> decode(serializer: KSerializer<T>, raw: JsonElement): T? = try {
    json.decodeFromJsonElement(serializer, raw)
} catch (_: IllegalArgumentException) {
    null
}

private fun fileOf(raw: JsonElement): FileDto? = decode(FileDto.serializer(), raw)?.takeIf { it.valid }

@Serializable
internal data class FileDto(
    val source: String,
    val area: String,
    val path: String,
    val format: String,
    val role: String,
    val order: Int = 0,
    val durationMs: Long? = null,
    val bytes: Long? = null,
) {
    val valid: Boolean
        get() = try {
            ref()
            true
        } catch (_: IllegalArgumentException) {
            false
        }

    val audioFormat: AudioFileFormat? get() = AudioFileFormat.entries.firstOrNull { it.name == format }

    fun ref() = FileRef(area, path)

    fun sameFile(other: FileDto?) = other != null && area == other.area && path == other.path

    fun toJson(): JsonElement = json.encodeToJsonElement(serializer(), this)
}

internal fun RecordingSegment.toDto(): FileDto =
    FileDto(source.id, file.area, file.path, format.name, role.id, order, duration?.inWholeMilliseconds)

internal fun RecordedTrack.toDto(): FileDto =
    FileDto(source.id, file.area, file.path, format.name, FileRole.Track.id, 0, duration.inWholeMilliseconds, bytes)

@Serializable
internal data class RowDto(
    val id: String,
    val owner: String,
    val guest: Boolean,
    val startedAt: Long,
    val title: String?,
    val sources: List<String>,
    val layout: String,
    val state: String,
    val durationMs: Long = 0,
    /** The guest accounts it was recorded under before a merge. */
    val from: List<String> = emptyList(),
    val files: List<FileDto> = emptyList(),
) {
    val trackLayout: TrackLayout? get() = TrackLayout.entries.firstOrNull { it.name == layout }

    fun belongedTo(account: String): Boolean = sameAccount(owner, account) || from.any { sameAccount(it, account) }
}

/** Null when something in it is unknown to this version. */
internal fun Row.finished(): FinishedRecording? = value?.takeIf { showable }?.finished()

internal fun RowDto.finished(): FinishedRecording = FinishedRecording(
    id,
    owner,
    files.map { RecordedTrack(SourceKind(it.source), it.ref(), checkNotNull(it.audioFormat), (it.durationMs ?: 0).milliseconds, it.bytes) },
    durationMs.milliseconds,
    Instant.fromEpochMilliseconds(startedAt),
    title,
    sources.map(::SourceKind),
)

/** Null when something in it is unknown to this version. */
internal fun Row.unfinished(running: Boolean): UnfinishedRecording? = value?.takeIf { showable }?.let { row ->
    UnfinishedRecording(
        row.id,
        Instant.fromEpochMilliseconds(row.startedAt),
        row.title,
        row.sources.map(::SourceKind),
        checkNotNull(row.trackLayout),
        row.files.map {
            val length: Duration? = it.durationMs?.milliseconds
            RecordingSegment(SourceKind(it.source), it.ref(), checkNotNull(it.audioFormat), it.order, length, FileRole(it.role))
        },
        running,
    )
}
