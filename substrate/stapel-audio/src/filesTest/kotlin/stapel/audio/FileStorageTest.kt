package stapel.audio

import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import stapel.wire.CallAccount
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The path-backed storage of Android, iOS and the desktop: a handle is the absolute path. */
class FileStorageTest {
    @Test
    fun aHandleIsTheFilePathAndEveryCallGoesToThatFile() = runTest {
        val dir = Path(SystemTemporaryDirectory, "stapel-audio-files-${Random.nextLong().toULong()}").toString()
        val storage = AudioStorage.files(dir)
        val handle = storage.create("voice-1.m4a")
        assertEquals(Path(dir, "voice-1.m4a").toString(), handle.id)
        assertEquals("voice-1.m4a", handle.name)
        assertEquals(-1, storage.length(handle))
        assertNull(storage.opener(handle))
        assertTrue(storage.write(handle, byteArrayOf(1, 2, 3)))
        assertEquals(3, storage.length(handle))
        assertContentEquals(byteArrayOf(1, 2, 3), SystemFileSystem.source(Path(handle.id)).buffered().use { it.readByteArray() })
        assertContentEquals(byteArrayOf(1, 2, 3), storage.opener(handle)!!().buffered().use { it.readByteArray() })
        // Another instance (another directory) reads the same path: the handle is the path.
        assertEquals(3, AudioStorage.files("$dir-other").length(handle))
        assertTrue(storage.delete(handle))
        assertEquals(-1, storage.length(handle))
        assertTrue(storage.delete(handle), "deleting what is gone is fine")
    }

    /** On files and in memory alike. */
    @Test
    fun anAccountsRecordingsAreItsOwnToClearAndAnyonesToReadByHandle() = runTest {
        val dir = Path(SystemTemporaryDirectory, "stapel-audio-accounts-${Random.nextLong().toULong()}").toString()
        for (base in listOf(AudioStorage.files(dir), AudioStorage.memory())) {
            var signedIn: String? = "A/../b"
            val storage = AccountAudioStorage(base) { signedIn?.let(::CallAccount) }
            val flat = base.create("old.m4a").also { base.write(it, byteArrayOf(0)) }
            val first = storage.create("voice.m4a").also { storage.write(it, byteArrayOf(1)) }
            signedIn = "c"
            val second = storage.create("voice.m4a").also { storage.write(it, byteArrayOf(2, 2)) }
            assertEquals(1, storage.length(first), "the same name of two accounts is one file")
            assertContentEquals(byteArrayOf(1), storage.opener(first)!!().buffered().use { it.readByteArray() })
            storage.clear()
            assertEquals(listOf(1L, -1L, 1L), listOf(first, second, flat).map { storage.length(it) }, "one account's clear() deletes another's recording")
            signedIn = null
            storage.clear()
            assertEquals(1, storage.length(first))
            storage.clear("a/../B")
            assertEquals(-1, storage.length(first), "letter case does not tell accounts apart")
            assertEquals(1, storage.length(flat))
            signedIn = "c"
            val last = storage.create("x.m4a").also { storage.write(it, byteArrayOf(3)) }
            base.clear()
            assertEquals(listOf(-1L, -1L), listOf(last, flat).map { base.length(it) }, "the whole storage, folders included")
        }
    }
}
