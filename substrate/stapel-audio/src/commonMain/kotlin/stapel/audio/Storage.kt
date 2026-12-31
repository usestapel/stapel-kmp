package stapel.audio

import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlinx.io.files.FileMetadata
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemPathSeparator
import stapel.wire.ActiveAccount
import stapel.wire.sameAccount

/**
 * A stored recording or download, opaque to its holder: only the [AudioStorage] that made it reads it.
 * The [id] is what a caller persists (an outbox keeps it across restarts) and hands back to the same
 * storage later: the item's place below the directory for [AudioStorage.files] (Android, iOS, desktop), below the
 * origin-private file system's root in a browser. It is not a path to open: the directory may be elsewhere after an
 * update of the app. [AudioStorage.located] says where the item is now.
 *
 * @property id the storage's own name for the item.
 */
public data class AudioHandle(val id: String) {
    /** The last segment of [id]: the file name an upload reports. */
    public val name: String get() = id.substringAfterLast('/')
}

/**
 * Where audio bytes live. The recorder engines write into it, the player engines read from it, an upload
 * streams from it and an outbox deletes from it; nobody else addresses a recording by path. Every call
 * may suspend (a browser's storage is asynchronous) and none throws: absence answers -1, null or false.
 */
public interface AudioStorage {
    /** A handle for a new item named [name] (unique for the caller: `voice-<uuid>.m4a`); nothing is written yet. */
    public suspend fun create(name: String): AudioHandle

    /**
     * [handle] as this platform's engines open it, in this run of the app: with the absolute path as its id for [AudioStorage.files],
     * [handle] itself where the storage has no paths. Null when it leads out of this storage. Ask each time and
     * store the original: the path does not outlive an update of the app. A storage that wraps another one forwards this.
     */
    public suspend fun located(handle: AudioHandle): AudioHandle?

    /** Replaces [handle]'s content with [bytes]; false when it could not be written. */
    public suspend fun write(handle: AudioHandle, bytes: ByteArray): Boolean

    /** The size in bytes, or -1 when there is no such item. */
    public suspend fun length(handle: AudioHandle): Long

    /**
     * An opener over the stored bytes (each call opens a fresh source; the caller closes it), or null
     * when there is no such item. A storage that cannot stream synchronously reads the bytes once here.
     */
    public suspend fun opener(handle: AudioHandle): (() -> RawSource)?

    /** Deletes [handle]; true when it is gone afterwards (also when it never existed), false when it leads out of this storage. */
    public suspend fun delete(handle: AudioHandle): Boolean

    /** Deletes every item of this storage, those of its folders included (a download cache when the session ends). */
    public suspend fun clear()

    /**
     * The part of this storage named [name] (a plain file name): its [create] and [clear] keep to that part. A handle
     * made in it is read and deleted through any part, and through this storage.
     */
    public fun folder(name: String): AudioStorage

    /**
     * The items of this part as they are stored, those of its folders not included; null when the storage cannot say.
     * A storage that wraps another one forwards it, and [folders].
     */
    public suspend fun items(): List<AudioHandle>? = null

    /** The names [folder] takes to reach the parts that are stored in this one; null when the storage cannot say. */
    public suspend fun folders(): List<String>? = null

    /** Holder of [files]. */
    public companion object {
        /**
         * Files under [directory] (created on the first [create]). A handle is the place below [directory], so it stays good
         * when the directory moves with the app's container; one with an absolute path, as stored by earlier versions,
         * finds the same item in the present [directory]. No handle reaches a file outside it; an absolute path elsewhere
         * is not read, only the item of this storage it names. Android, iOS and the desktop JVM.
         */
        public fun files(directory: String): AudioStorage = FileAudioStorage(directory)

        /**
         * Bytes in memory, gone with the process: previews, tests, and a platform with no storage of its
         * own. Handles are `[namespace]/<name>`.
         */
        public fun memory(namespace: String = "memory"): AudioStorage = MemoryAudioStorage(namespace)
    }
}

/** [AudioStorage] in a map, which its folders share. */
internal class MemoryAudioStorage(
    private val namespace: String,
    private val items: MutableMap<String, ByteArray> = mutableMapOf(),
) : AudioStorage {

    /** Stores [bytes] under [handle] without suspending (fixtures). */
    fun put(handle: AudioHandle, bytes: ByteArray) {
        items[handle.id] = bytes.copyOf()
    }

    override suspend fun create(name: String): AudioHandle = AudioHandle("$namespace/$name")

    override suspend fun located(handle: AudioHandle): AudioHandle = handle

    override suspend fun write(handle: AudioHandle, bytes: ByteArray): Boolean {
        items[handle.id] = bytes.copyOf()
        return true
    }

    override suspend fun length(handle: AudioHandle): Long = items[handle.id]?.size?.toLong() ?: -1

    override suspend fun opener(handle: AudioHandle): (() -> RawSource)? {
        val bytes = items[handle.id] ?: return null
        return { kotlinx.io.Buffer().apply { write(bytes) } }
    }

    override suspend fun delete(handle: AudioHandle): Boolean {
        items.remove(handle.id)
        return true
    }

    override suspend fun clear() {
        items.keys.removeAll { it.startsWith("$namespace/") }
    }

    override fun folder(name: String): AudioStorage = MemoryAudioStorage("$namespace/$name", items)

    override suspend fun items(): List<AudioHandle> = below().filter { '/' !in it }.map { AudioHandle("$namespace/$it") }

    override suspend fun folders(): List<String> = below().filter { '/' in it }.map { it.substringBefore('/') }.distinct()

    private fun below(): List<String> = items.keys.filter { it.startsWith("$namespace/") }.map { it.removePrefix("$namespace/") }
}

/**
 * [AudioStorage] over `kotlinx.io`'s system file system; blocking calls (callers run it on the I/O context).
 *
 * An id is the item's place below [root], its [folder] included, so it outlives a move of [root]. Every call resolves
 * it against the present [root] ([pathOf]).
 */
internal class FileAudioStorage(private val root: String, private val folder: List<String> = emptyList()) : AudioStorage {
    private val rootSegments = segmentsOf(root)

    override suspend fun create(name: String): AudioHandle {
        try {
            SystemFileSystem.createDirectories(at(folder))
        } catch (_: kotlinx.io.IOException) {
            // The write that follows reports the failure.
        }
        return AudioHandle((folder + name).joinToString("/"))
    }

    override suspend fun located(handle: AudioHandle): AudioHandle? = pathOf(handle)?.let { AudioHandle(it.toString()) }

    // Written beside and moved over: a crash mid-write never leaves a truncated item under the handle.
    override suspend fun write(handle: AudioHandle, bytes: ByteArray): Boolean {
        val target = pathOf(handle) ?: return false
        val partial = Path("$target.part")
        return try {
            target.parent?.let { SystemFileSystem.createDirectories(it) }
            SystemFileSystem.sink(partial).buffered().use { it.write(bytes) }
            SystemFileSystem.atomicMove(partial, target)
            true
        } catch (_: kotlinx.io.IOException) {
            deleteQuietly(partial.toString())
            false
        }
    }

    override suspend fun length(handle: AudioHandle): Long = pathOf(handle)?.let { fileSize(it.toString()) } ?: -1

    override suspend fun opener(handle: AudioHandle): (() -> RawSource)? {
        val path = pathOf(handle) ?: return null
        return if (fileSize(path.toString()) < 0) null else ({ SystemFileSystem.source(path) })
    }

    override suspend fun delete(handle: AudioHandle): Boolean = pathOf(handle)?.let { deleteQuietly(it.toString()) } ?: false

    override suspend fun clear() = empty(at(folder))

    /** Each entry by itself: one that cannot be deleted stays, and keeps no other. */
    private fun empty(dir: Path) {
        val entries = try {
            if (SystemFileSystem.exists(dir)) SystemFileSystem.list(dir) else emptyList()
        } catch (_: kotlinx.io.IOException) {
            emptyList()
        }
        for (entry in entries) {
            if (SystemFileSystem.metadataOrNull(entry)?.isDirectory == true) empty(entry)
            deleteQuietly(entry.toString())
        }
    }

    override fun folder(name: String): AudioStorage = FileAudioStorage(root, folder + name)

    override suspend fun items(): List<AudioHandle>? =
        entries { it.isRegularFile }?.map { AudioHandle((folder + it).joinToString("/")) }

    override suspend fun folders(): List<String>? = entries { it.isDirectory }

    /** The names here whose metadata [match]; null when the directory cannot be read, none when there is none. */
    private fun entries(match: (FileMetadata) -> Boolean): List<String>? = try {
        val dir = at(folder)
        if (!SystemFileSystem.exists(dir)) {
            emptyList()
        } else {
            SystemFileSystem.list(dir).filter { entry -> SystemFileSystem.metadataOrNull(entry)?.let(match) == true }.map { it.name }
        }
    } catch (_: kotlinx.io.IOException) {
        null
    }

    /** The file of [handle] below [root]; null for an id that leads out of it. */
    private fun pathOf(handle: AudioHandle): Path? {
        val id = segmentsOf(handle.id)
        val place = when {
            Path(handle.id).isAbsolute -> placeOfAbsolute(id)
            // Below a relative root, ids with the root in front are stored on devices too.
            !Path(root).isAbsolute && id.startsWith(rootSegments) && !isFile(id) -> id.drop(rootSegments.size)
            else -> id
        }
        return if (place.isNullOrEmpty() || ".." in place) null else at(place)
    }

    /**
     * Where the item of an absolute [id] is below [root]. Such ids are stored on devices, and the directory they name may
     * have moved (iOS gives an app's container a new path on an update). Outside [root], what follows a directory of
     * [root]'s own name is the place, folders included: an item of one folder is never taken for another's. With no such
     * directory in the id it is the item of that file name directly in [root], and null when there is none.
     */
    private fun placeOfAbsolute(id: List<String>): List<String>? {
        if (id.startsWith(rootSegments)) return id.drop(rootSegments.size)
        val moved = id.dropLast(1).lastIndexOf(rootSegments.lastOrNull())
        return if (moved >= 0) id.drop(moved + 1) else id.takeLast(1).takeIf(::isFile)
    }

    private fun isFile(place: List<String>): Boolean = fileSize(at(place).toString()) >= 0

    private fun at(place: List<String>): Path = Path(root, *place.toTypedArray())
}

/** The names of [path], from the outermost. */
private fun segmentsOf(path: String): List<String> = path.split('/', SystemPathSeparator).filter { it.isNotEmpty() && it != "." }

private fun List<String>.startsWith(start: List<String>): Boolean = size >= start.size && subList(0, start.size) == start

/**
 * Recordings kept apart by account: a new item is the one's that is signed in when it is made, and [clear] deletes that
 * account's only. An item is read and deleted by its handle whoever is signed in: an outbox holds the handles of its own
 * account. What was recorded while nobody was known lies outside every account's part and is deleted by its handle alone.
 *
 * @param base where the parts are.
 * @param account who is signed in (`sessionModule()` binds it).
 */
public class AccountAudioStorage(private val base: AudioStorage, private val account: ActiveAccount) : AudioStorage by base {
    override suspend fun create(name: String): AudioHandle = (part(account.current()?.id) ?: base).create(name)

    /** Deletes the signed-in account's items; nothing when nobody is signed in. */
    override suspend fun clear() {
        account.current()?.id?.let { clear(it) }
    }

    /** Deletes the items of [accountId], signed in or not. */
    public suspend fun clear(accountId: String) {
        part(accountId)?.clear()
    }

    private fun part(accountId: String?): AudioStorage? = accountId?.takeIf { it.isNotEmpty() }?.let { base.folder(folderOf(it)) }

    private companion object {
        /** Safe as a directory name, one per account ([sameAccount]: letter case does not tell two apart). */
        fun folderOf(accountId: String): String = "account-" + buildString {
            for (c in accountId.lowercase()) if (c in 'a'..'z' || c in '0'..'9' || c == '-') append(c) else append('_').append(c.code.toString(16)).append('_')
        }
    }
}
