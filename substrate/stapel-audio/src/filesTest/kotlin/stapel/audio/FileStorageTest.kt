package stapel.audio

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import stapel.audio.engine.RecorderEngine
import stapel.runtime.AppPhase
import stapel.testing.FakeAppLifecycle
import stapel.testing.SequentialIdGenerator
import stapel.testing.virtualTimeClock
import stapel.wire.CallAccount
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The path-backed storage of Android, iOS and the desktop: a handle is the place below its directory. */
@OptIn(ExperimentalCoroutinesApi::class)
class FileStorageTest {
    @Test
    fun aHandleIsThePlaceBelowTheDirectoryAndEveryCallGoesToThatFile() = runTest {
        val dir = Path(SystemTemporaryDirectory, "stapel-audio-files-${Random.nextLong().toULong()}").toString()
        val storage = AudioStorage.files(dir)
        val handle = storage.create("voice-1.m4a")
        assertEquals("voice-1.m4a", handle.id)
        val file = Path(dir, "voice-1.m4a")
        assertEquals(AudioHandle(file.toString()), storage.located(handle))
        assertEquals("voice-1.m4a", handle.name)
        assertEquals(-1, storage.length(handle))
        assertNull(storage.opener(handle))
        assertTrue(storage.write(handle, byteArrayOf(1, 2, 3)))
        assertEquals(3, storage.length(handle))
        assertContentEquals(byteArrayOf(1, 2, 3), SystemFileSystem.source(file).buffered().use { it.readByteArray() })
        assertContentEquals(byteArrayOf(1, 2, 3), storage.opener(handle)!!().buffered().use { it.readByteArray() })
        assertEquals(3, AudioStorage.files(dir).length(handle), "another instance on the same directory")
        assertEquals(-1, AudioStorage.files("$dir-other").length(handle), "another directory has its own items")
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

    /** On files and in memory alike: a part lists its own items, as handles any part reads, and the names of its folders. */
    @Test
    fun aPartListsItsItemsAndItsFolders() = runTest {
        for (base in listOf(AudioStorage.files(fresh("lists").toString()), AudioStorage.memory())) {
            assertEquals(emptyList(), base.items(), "nothing is stored yet")
            assertEquals(emptyList(), base.folders())
            val flat = base.create("a.m4a").also { base.write(it, byteArrayOf(1)) }
            val part = base.folder("x").folder("y")
            val deep = part.create("b.m4a").also { part.write(it, byteArrayOf(2, 2)) }
            assertEquals(listOf(flat), base.items())
            assertEquals(listOf("x"), base.folders())
            assertEquals(emptyList(), base.folder("x").items())
            assertEquals(listOf("y"), base.folder("x").folders())
            assertEquals(listOf(deep), part.items())
            assertEquals(2, base.length(part.items()!!.single()))
            val accounts = AccountAudioStorage(base) { CallAccount("a") }
            assertEquals(listOf(flat), accounts.items(), "a storage that wraps another one forwards it")
            assertEquals(listOf("x"), accounts.folders())
        }
    }

    /** What cannot be read is not empty: a file stands where the folder should be. */
    @Test
    fun aFolderThatCannotBeListedIsNotAnEmptyOne() = runTest {
        val base = AudioStorage.files(fresh("unlisted").toString())
        base.create("x").also { base.write(it, byteArrayOf(1)) }
        assertNull(base.folder("x").items())
        assertNull(base.folder("x").folders())
    }

    private fun fresh(name: String) = Path(SystemTemporaryDirectory, "stapel-audio-$name-${Random.nextLong().toULong()}")

    /** What an app's container holds: `<container>/Library/stapel-audio`. */
    private fun library(container: Path): String = Path(container, "Library", "stapel-audio").toString()

    /** As iOS does on an update: everything is there, under another path. */
    private fun move(container: Path): Path = fresh("moved").also { SystemFileSystem.atomicMove(container, it) }

    private suspend fun AudioStorage.read(handle: AudioHandle): List<Byte>? = opener(handle)?.let { open -> open().buffered().use { it.readByteArray() }.toList() }

    @Test
    fun anItemIsFoundAfterTheDirectoryMovedByItsIdAndByAnAbsoluteOne() = runTest {
        for (folder in listOf(null, "account-a")) for (absolute in listOf(true, false)) {
            val container = fresh("container")
            val before = AudioStorage.files(library(container)).let { if (folder == null) it else it.folder(folder) }
            val made = before.create("voice-1.m4a").also { assertTrue(before.write(it, byteArrayOf(1, 2, 3))) }
            val path = Path(library(container), *listOfNotNull(folder, "voice-1.m4a").toTypedArray()).toString()
            val kept = if (absolute) AudioHandle(path) else made
            val case = "folder $folder, ${kept.id}"
            assertEquals(3, before.length(kept), "before the move: $case")

            val now = move(container)
            val storage = AudioStorage.files(library(now))
            assertEquals(3, storage.length(kept), case)
            assertEquals(listOf<Byte>(1, 2, 3), storage.read(kept), case)
            val file = Path(library(now), *listOfNotNull(folder, "voice-1.m4a").toTypedArray())
            assertEquals(AudioHandle(file.toString()), storage.located(kept), case)
            assertTrue(storage.write(kept, byteArrayOf(4)), case)
            assertEquals(1, storage.length(made), case)
            assertTrue(storage.delete(kept), case)
            assertFalse(SystemFileSystem.exists(file), "still on the device: $case")
        }
    }

    @Test
    fun anAbsoluteIdOfADirectoryOfAnotherNameFindsTheItemOfItsFileName() = runTest {
        val storage = AudioStorage.files(fresh("renamed").toString())
        storage.create("voice-1.m4a").also { storage.write(it, byteArrayOf(1, 2)) }
        assertEquals(2, storage.length(AudioHandle("/elsewhere/recordings/voice-1.m4a")))
        assertEquals(-1, storage.length(AudioHandle("/elsewhere/recordings/voice-2.m4a")))
    }

    /** The temporary directory of macOS and iOS lies behind a link (`/var` is `/private/var`); elsewhere the two paths are one. */
    @Test
    fun anAbsoluteIdIsFoundWhicheverSideOfALinkedDirectoryNamesIt() = runTest {
        for (folder in listOf(null, "account-a")) {
            val container = fresh("linked")
            val linked = library(container)
            AudioStorage.files(linked).create("made.m4a").also { AudioStorage.files(linked).write(it, byteArrayOf(0)) }
            val real = SystemFileSystem.resolve(Path(linked)).toString()
            for ((root, other) in listOf(linked to real, real to linked)) {
                val storage = AudioStorage.files(root).let { if (folder == null) it else it.folder(folder) }
                val made = storage.create("voice.m4a").also { assertTrue(storage.write(it, byteArrayOf(1, 2))) }
                val kept = AudioHandle(Path(other, *listOfNotNull(folder, "voice.m4a").toTypedArray()).toString())
                assertEquals(2, AudioStorage.files(root).length(kept), "${kept.id} under $root")
                assertEquals(storage.located(made), AudioStorage.files(root).located(kept), "${kept.id} under $root")
            }
        }
    }

    @Test
    fun noIdLeadsOutOfTheDirectory() = runTest {
        val container = fresh("outside")
        val root = library(container)
        val storage = AudioStorage.files(root)
        storage.folder("account-a").create("voice-1.m4a").also { storage.write(it, byteArrayOf(1)) }
        val secret = Path(container, "Library", "secret.m4a")
        SystemFileSystem.sink(secret).buffered().use { it.write(byteArrayOf(9, 9)) }
        for (id in listOf("../secret.m4a", "account-a/../../secret.m4a", "$root/../secret.m4a", secret.toString(), "", root)) {
            val handle = AudioHandle(id)
            assertEquals(-1, storage.length(handle), id)
            assertNull(storage.opener(handle), id)
            assertNull(storage.located(handle), id)
            assertFalse(storage.write(handle, byteArrayOf(0)), id)
            assertFalse(storage.delete(handle), id)
            assertEquals(2, SystemFileSystem.metadataOrNull(secret)?.size, "touched by $id")
        }
    }

    /** Nothing deletes by comparing ids; what deletes in bulk is an account's `clear()`. */
    @Test
    fun aWaitingVoiceOutlivesTheClearOfAnotherAccountUnderBothForms() = runTest {
        for (absolute in listOf(true, false)) {
            val container = fresh("accounts")
            var signedIn = "a"
            val before = AccountAudioStorage(AudioStorage.files(library(container))) { CallAccount(signedIn) }
            val made = before.create("voice.m4a").also { before.write(it, byteArrayOf(1)) }
            val kept = if (absolute) AudioHandle(Path(library(container), "account-a", "voice.m4a").toString()) else made
            val storage = AccountAudioStorage(AudioStorage.files(library(move(container)))) { CallAccount(signedIn) }
            signedIn = "b"
            val other = storage.create("voice.m4a").also { storage.write(it, byteArrayOf(2, 2)) }
            assertEquals(1, storage.length(kept), "the same name of another account was taken: ${kept.id}")
            storage.clear()
            assertEquals(-1, storage.length(other))
            assertEquals(listOf<Byte>(1), storage.read(kept), "deleted with another account's: ${kept.id}")
            signedIn = "a"
            storage.clear()
            assertEquals(-1, storage.length(kept))
            signedIn = "b"
            val later = storage.create("voice.m4a").also { storage.write(it, byteArrayOf(3)) }
            assertTrue(storage.delete(kept), "what is gone is gone")
            assertEquals(1, storage.length(later), "one account's id deleted another's item: ${kept.id}")
        }
    }

    @Test
    fun theEnginesGetTheFileOfThisRun() = runTest {
        val container = fresh("engines")
        val before = AudioStorage.files(library(container))
        val engine = FileEngine()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordinator = AudioCoordinator(FakeFocus(), FakeAppLifecycle(AppPhase.Foreground), dispatcher)
        val recorder = EngineAudioRecorder(engine, FakeMicrophone(), coordinator, before, virtualTimeClock(), SequentialIdGenerator(), dispatcher)
        val running = assertIs<StartOutcome.Started>(recorder.start()).recording
        advanceTimeBy(1.seconds)
        val audio = assertIs<RecordingOutcome.Recorded>(running.stop()).audio
        val name = audio.handle.id
        assertEquals(audio.fileName, name)
        assertEquals(Path(library(container), name).toString(), engine.target)

        val now = library(move(container))
        for (kept in listOf(audio.handle, AudioHandle(engine.target!!))) {
            val factory = FakePlayerFactory()
            val player = EngineAudioPlayers(factory, FakeFetcher(emptyMap()), coordinator, dispatcher, AudioStorage.files(now)).create()
            player.play(AudioSource.Stored(kept))
            runCurrent()
            assertEquals(Path(now, name).toString(), factory.opened.singleOrNull()?.path?.id, "played from ${kept.id}")
            player.close()
            runCurrent()
        }
        recorder.close()
        coordinator.close()
        runCurrent()
    }
}

/** Writes to the path it is given, as a platform's encoder does. */
private class FileEngine : RecorderEngine {
    var target: String? = null
    override val format: AudioFileFormat get() = AudioFileFormat.M4aAac

    override suspend fun start(target: AudioHandle): AudioFailure? {
        this.target = target.id
        SystemFileSystem.sink(Path(target.id)).buffered().use { it.write(byteArrayOf(5, 5)) }
        return null
    }

    override fun level(): Float = 0f

    override suspend fun stop(): Boolean = true

    override suspend fun abort() = Unit
}
