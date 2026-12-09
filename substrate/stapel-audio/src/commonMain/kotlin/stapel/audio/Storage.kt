package stapel.audio

import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/**
 * A stored recording or download, opaque to its holder: only the [AudioStorage] that made it reads it.
 * The [id] is what a caller persists (an outbox keeps it across restarts) and hands back to the same
 * storage later: an absolute file path for [AudioStorage.files] (Android, iOS, desktop), a file name in the
 * origin-private file system in a browser.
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

    /** Replaces [handle]'s content with [bytes]; false when it could not be written. */
    public suspend fun write(handle: AudioHandle, bytes: ByteArray): Boolean

    /** The size in bytes, or -1 when there is no such item. */
    public suspend fun length(handle: AudioHandle): Long

    /**
     * An opener over the stored bytes (each call opens a fresh source; the caller closes it), or null
     * when there is no such item. A storage that cannot stream synchronously reads the bytes once here.
     */
    public suspend fun opener(handle: AudioHandle): (() -> RawSource)?

    /** Deletes [handle]; true when it is gone afterwards (also when it never existed). */
    public suspend fun delete(handle: AudioHandle): Boolean

    /** Deletes every item this storage created (a download cache when the session ends). */
    public suspend fun clear()

    /** Holder of [files]. */
    public companion object {
        /**
         * Files under [directory] (created on the first [create]); a handle is the absolute path, so any
         * path-backed handle can be read or deleted through any instance. Android, iOS and the desktop JVM.
         */
        public fun files(directory: String): AudioStorage = FileAudioStorage(directory)

        /**
         * Bytes in memory, gone with the process: previews, tests, and a platform with no storage of its
         * own. Handles are `[namespace]/<name>`.
         */
        public fun memory(namespace: String = "memory"): AudioStorage = MemoryAudioStorage(namespace)
    }
}

/** [AudioStorage] in a map. */
internal class MemoryAudioStorage(private val namespace: String) : AudioStorage {
    private val items = mutableMapOf<String, ByteArray>()

    /** Stores [bytes] under [handle] without suspending (fixtures). */
    fun put(handle: AudioHandle, bytes: ByteArray) {
        items[handle.id] = bytes.copyOf()
    }

    override suspend fun create(name: String): AudioHandle = AudioHandle("$namespace/$name")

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
        items.clear()
    }
}

/** [AudioStorage] over `kotlinx.io`'s system file system; blocking calls (callers run it on the I/O context). */
internal class FileAudioStorage(private val directory: String) : AudioStorage {
    override suspend fun create(name: String): AudioHandle {
        try {
            SystemFileSystem.createDirectories(Path(directory))
        } catch (_: kotlinx.io.IOException) {
            // The write that follows reports the failure.
        }
        return AudioHandle(Path(directory, name).toString())
    }

    // Written beside and moved over: a crash mid-write never leaves a truncated item under the handle.
    override suspend fun write(handle: AudioHandle, bytes: ByteArray): Boolean {
        val target = Path(handle.id)
        val partial = Path(handle.id + ".part")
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

    override suspend fun length(handle: AudioHandle): Long = fileSize(handle.id)

    override suspend fun opener(handle: AudioHandle): (() -> RawSource)? =
        if (fileSize(handle.id) < 0) null else ({ SystemFileSystem.source(Path(handle.id)) })

    override suspend fun delete(handle: AudioHandle): Boolean = deleteQuietly(handle.id)

    override suspend fun clear() {
        try {
            val dir = Path(directory)
            if (SystemFileSystem.exists(dir)) SystemFileSystem.list(dir).forEach { SystemFileSystem.delete(it, mustExist = false) }
        } catch (_: kotlinx.io.IOException) {
            // What could not be deleted stays for the platform's cleanup of the directory.
        }
    }
}
