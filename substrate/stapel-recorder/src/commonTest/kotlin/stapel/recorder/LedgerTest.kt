package stapel.recorder

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import stapel.audio.AudioFileFormat
import stapel.audio.AudioStorage
import stapel.recorder.testing.InMemoryRecorderStore
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val alice = RecorderAccount.SignedIn("alice")
private val bob = RecorderAccount.SignedIn("bob")
private val guest = RecorderAccount.SignedIn("guest-1", guest = true)

class LedgerTest {
    private val store = InMemoryRecorderStore()
    private val storage = AudioStorage.memory()
    private val account = MutableStateFlow<RecorderAccount>(alice)
    private var root = "first"

    private fun ledger() = RecorderLedger(store, RecorderFiles(storage) { "$root/$it" }, account)

    private fun ref(name: String) = FileRef("rec", name)

    private fun files() = RecorderFiles(storage) { "$root/$it" }

    private suspend fun write(name: String) = storage.write(files().resolve(ref(name)), byteArrayOf(1, 2, 3))

    private suspend fun exists(name: String) = storage.length(files().resolve(ref(name))) >= 0

    private fun track(name: String) = RecordedTrack(SourceKind.Microphone, ref(name), AudioFileFormat.Wav, 5.seconds)

    private fun segment(name: String, order: Int = 0) =
        RecordingSegment(SourceKind.Microphone, ref(name), AudioFileFormat.Wav, order, 5.seconds)

    private suspend fun RecorderLedger.record(id: String, title: String? = "secret"): FinishedRecording {
        write("$id.wav")
        check(open(id, RecorderSpec(title = title), Instant.fromEpochMilliseconds(1000)))
        return checkNotNull(finish(id, listOf(track("$id.wav")), 5.seconds))
    }

    private suspend fun RecorderLedger.ids() = pending.first().map { it.id }

    @Test
    fun aSecondAcceptedDoesNothingAndDeletesNoFile() = runTest {
        val ledger = ledger()
        ledger.record("one")
        ledger.record("two")
        ledger.accepted("one")
        ledger.accepted("one")
        assertEquals(listOf("two"), ledger.ids())
        assertTrue(exists("one.wav"))
    }

    @Test
    fun theOutboxAndTheJournalSurviveANewInstance() = runTest {
        ledger().record("one")
        ledger().open("cut", RecorderSpec(), Instant.fromEpochMilliseconds(2000))
        ledger().segmentClosed("cut", segment("cut-0.wav"))
        val after = ledger()
        assertEquals(listOf("one"), after.ids())
        assertEquals("alice", after.pending.first().single().ownerAccountId)
        assertEquals(listOf(ref("cut-0.wav")), after.unfinished().single().segments.map { it.file })
    }

    @Test
    fun aMovedRootFolderStillFindsTheFile() = runTest {
        ledger().record("one")
        root = "second"
        write("one.wav")
        val file = ledger().pending.first().single().tracks.single().file
        assertEquals("second/rec/one.wav", files().resolve(file).id)
        assertTrue(store.values.values.none { "first" in it })
    }

    @Test
    fun absoluteAndEscapingPathsAreRefused() {
        for (path in listOf("/tmp/a", "../a", "a/../../b", "file:a")) {
            assertFailsWith<IllegalArgumentException>(path) { FileRef("rec", path) }
        }
    }

    @Test
    fun anotherAccountSeesNothingAndCanTouchNothing() = runTest {
        val ledger = ledger()
        ledger.record("one")
        ledger.open("cut", RecorderSpec(), Instant.fromEpochMilliseconds(2000))
        account.value = bob
        assertEquals(emptyList(), ledger.ids())
        assertEquals(emptyList(), ledger.unfinished())
        assertEquals(0, ledger.orphanedCount.first())
        ledger.accepted("one")
        ledger.discardOwn()
        account.value = alice
        assertEquals(listOf("one"), ledger.ids())
        assertEquals(1, ledger.unfinished().size)
    }

    @Test
    fun theOwnerIsTheAccountAtTheStart() = runTest {
        val ledger = ledger()
        write("one.wav")
        ledger.open("one", RecorderSpec(), Instant.fromEpochMilliseconds(1000))
        account.value = RecorderAccount.SignedOut
        ledger.finish("one", listOf(track("one.wav")), 5.seconds)
        assertEquals(emptyList(), ledger.ids())
        account.value = alice
        assertEquals(listOf("one"), ledger.ids())
    }

    @Test
    fun nothingStartsWithoutAnAccount() = runTest {
        for (nobody in listOf(RecorderAccount.SignedOut, RecorderAccount.Unknown)) {
            account.value = nobody
            assertEquals(false, ledger().open("x", RecorderSpec(), Instant.fromEpochMilliseconds(1)))
        }
    }

    @Test
    fun aPlainSwitchMovesNothing() = runTest {
        account.value = guest
        val ledger = ledger()
        ledger.record("one")
        account.value = alice
        assertEquals(emptyList(), ledger.ids())
        account.value = guest
        assertEquals(listOf("one"), ledger.ids())
    }

    @Test
    fun mergedMovesTheGuestsRecordingsAndRunningSession() = runTest {
        account.value = guest
        val ledger = ledger()
        ledger.record("one")
        write("two.wav")
        ledger.open("two", RecorderSpec(), Instant.fromEpochMilliseconds(2000))
        account.value = alice
        ledger.merged("guest-1", "alice")
        ledger.merged("guest-1", "alice")
        ledger.finish("two", listOf(track("two.wav")), 5.seconds)
        assertEquals(listOf("one", "two"), ledger.ids())
    }

    @Test
    fun aMergeInterruptedAtAnyWriteCompletesOnTheNextStart() = runTest {
        var interruptions = 0
        for (failing in 1..6) {
            store.values.clear()
            account.value = guest
            ledger().record("one")
            ledger().open("cut", RecorderSpec(), Instant.fromEpochMilliseconds(2000))
            account.value = alice
            store.failAfter(failing - 1)
            val failed = try {
                ledger().merged("guest-1", "alice")
                false
            } catch (_: InMemoryRecorderStore.WriteFailed) {
                true
            }
            store.heal()
            if (!failed) continue
            interruptions++
            // The first write notes the merge; before it there is nothing to finish.
            if (failing == 1) continue
            val after = ledger()
            assertEquals(listOf("one"), after.ids(), "failing write $failing")
            assertEquals(listOf("cut"), after.unfinished().map { it.id }, "failing write $failing")
        }
        assertTrue(interruptions >= 4, "only $interruptions writes were interrupted")
    }

    @Test
    fun discardOwnDeletesMyRecordingsAndFilesOnly() = runTest {
        val ledger = ledger()
        ledger.record("mine")
        write("cut-0.wav")
        ledger.open("cut", RecorderSpec(), Instant.fromEpochMilliseconds(2000))
        ledger.segmentClosed("cut", segment("cut-0.wav"))
        account.value = bob
        ledger.record("theirs")
        account.value = alice
        ledger.discardOwn()
        assertEquals(emptyList(), ledger.ids())
        assertEquals(emptyList(), ledger.unfinished())
        assertEquals(listOf(false, false, true), listOf(exists("mine.wav"), exists("cut-0.wav"), exists("theirs.wav")))
    }

    @Test
    fun switchingAndSigningOutDeleteNothing() = runTest {
        val ledger = ledger()
        ledger.record("one")
        for (next in listOf(bob, RecorderAccount.SignedOut, RecorderAccount.Unknown)) {
            account.value = next
            ledger.ids()
        }
        assertTrue(exists("one.wav"))
    }

    @Test
    fun aLostGuestsRecordingsAreCountedSavedAndDeletedOnlyWhileSignedOut() = runTest {
        val ledger = ledger()
        ledger.record("alices")
        account.value = guest
        ledger.record("one")
        write("cut-0.wav")
        ledger.open("cut", RecorderSpec(title = "secret"), Instant.fromEpochMilliseconds(2000))
        ledger.segmentClosed("cut", segment("cut-0.wav"))
        for (signedIn in listOf(bob, alice, RecorderAccount.Unknown)) {
            account.value = signedIn
            assertEquals(0, ledger.orphanedCount.first())
            assertEquals(emptyList(), ledger.orphaned())
            ledger.discardOrphaned()
        }
        assertEquals(listOf("alices"), run { account.value = alice; ledger.ids() })
        account.value = RecorderAccount.SignedOut
        assertEquals(2, ledger.orphanedCount.first())
        val orphaned = ledger.orphaned()
        assertContentEquals(listOf("first/rec/one.wav", "first/rec/cut-0.wav"), orphaned.flatMap { r -> r.files.map { it.handle.id } })
        assertTrue("secret" !in orphaned.toString())
        ledger.discardOrphaned()
        assertEquals(0, ledger.orphanedCount.first())
        assertEquals(listOf(false, false, true), listOf(exists("one.wav"), exists("cut-0.wav"), exists("alices.wav")))
    }

    @Test
    fun aGuestThatSignedUpIsNotOrphanedLater() = runTest {
        account.value = guest
        val ledger = ledger()
        ledger.record("one")
        account.value = RecorderAccount.SignedIn("guest-1")
        assertEquals(listOf("one"), ledger.ids())
        account.value = RecorderAccount.SignedOut
        assertEquals(0, ledger.orphanedCount.first())
    }

    @Test
    fun aDroppedSessionLeavesNoFile() = runTest {
        val ledger = ledger()
        write("cut-0.wav")
        ledger.open("cut", RecorderSpec(), Instant.fromEpochMilliseconds(1))
        ledger.segmentClosed("cut", segment("cut-0.wav"))
        ledger.drop("cut")
        assertEquals(emptyList(), ledger.unfinished())
        assertEquals(false, exists("cut-0.wav"))
    }
}
