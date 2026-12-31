package stapel.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.result.InternalStapelApi
import kotlin.coroutines.CoroutineContext

/**
 * A few small texts that stay on this device: they are in no device backup and reach no other device by a
 * restore or a transfer. For what names an account, holds unsent work or identifies the device; a plain
 * preference may live in the platform's preferences instead (`docs/device-storage.md` has the rule).
 *
 * `deviceOnlyStore(platform, dispatchers, name)` opens one on Android and iOS (call it from `androidMain` /
 * `iosMain`); a desktop app and a browser have no device backup an app takes part in. Not a place for a
 * secret: the files are readable text in the app's private storage (secrets: the session's `TokenVault`).
 */
public interface DeviceOnlyStore {
    /**
     * The text under [key], or null when there is none.
     *
     * @throws Exception when there is one and it cannot be read: now (iOS, before the first unlock after a
     *   restart), or at all (iOS, bytes that are no UTF-8; Android replaces them without a word). An unreadable
     *   value is never reported as an absent one.
     */
    public suspend fun read(key: String): String?

    /**
     * Replaces the text under [key] whole (null deletes it): after a crash there is the old text or the new
     * one, never a part.
     *
     * @throws Exception when it cannot be written; the old text is still there.
     */
    public suspend fun write(key: String, value: String?)
}

/** The file work under [FileDeviceOnlyStore]: blocking, throws on failure. */
internal interface TextFiles {
    /** The text of [path], null when there is no such file. */
    fun read(path: String): String?

    /** Puts [text] into [path] through [temporary], a path beside it, flushed to the disk before it is moved over. */
    fun replace(path: String, temporary: String, text: String)

    /** Deletes [path]; absent is fine. */
    fun delete(path: String)
}

/**
 * One file per key in [directory], which every call opens anew (created and excluded from backups if it is
 * not): a file inside carries no flag of its own, and replacing it needs none.
 */
internal class FileDeviceOnlyStore(
    private val directory: () -> String,
    private val files: TextFiles,
    private val io: CoroutineContext,
) : DeviceOnlyStore {
    override suspend fun read(key: String): String? = locked { files.read(fileOf(key)) }

    override suspend fun write(key: String, value: String?): Unit = locked {
        val file = fileOf(key)
        if (value == null) files.delete(file) else files.replace(file, "$file.tmp", value)
    }

    private fun fileOf(key: String): String = "${directory()}/${fileNameOf(key)}"

    private suspend fun <T> locked(block: () -> T): T = lock.withLock { withContext(io) { block() } }

    private companion object {
        /** One for all: two stores opened on the same name never write the same temporary file at once. */
        val lock = Mutex()
    }
}

/** [key] as a file name: letters, digits, `.`, `_` and `-` as they are, anything else as `%<code>.`. */
internal fun fileNameOf(key: String): String {
    require(key.isNotEmpty()) { "a device-only key must not be empty" }
    return buildString {
        for (c in key) {
            val plain = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "._-"
            if (plain) append(c) else append("%").append(c.code.toString(16)).append(".")
        }
        append(".txt")
    }
}

/** [name] when an app may take it: [requireDirectoryName], and not one of the SDK's own (`stapel…`). */
internal fun requireAppDirectoryName(name: String): String {
    require(!name.startsWith("stapel", ignoreCase = true)) { "'$name': device-only names starting with 'stapel' are the SDK's" }
    return requireDirectoryName(name)
}

/** [name] when it stays inside the storage root: a directory name, or a few joined by `/`. */
internal fun requireDirectoryName(name: String): String {
    require(name.split('/').none { it.isBlank() || it == "." || it == ".." }) { "'$name' cannot name a device-only directory" }
    return name
}

/**
 * Moves one value from an older place into [to] under [key], once: [old] is read, written to the new place, and only
 * then removed ([removeOld]). Returns the value to use, or null when neither place has one.
 *
 * The new place wins when both have a value: that is a move that stopped between the copy and the removal, and only the
 * removal is left to do. Callers at the same time get the same value. When the copy cannot be written the old value is used and stays where it is, for the next run.
 */
@InternalStapelApi
public suspend fun moveToDeviceOnly(to: DeviceOnlyStore, key: String, old: () -> String?, removeOld: () -> Unit): String? {
    val held = to.read(key)
    // Gone since [to] was read: another caller moved it in between.
    val before = old() ?: return held ?: to.read(key)
    if (held == null) {
        try {
            to.write(key, before)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return before
        }
    }
    removeOld()
    return held ?: before
}
