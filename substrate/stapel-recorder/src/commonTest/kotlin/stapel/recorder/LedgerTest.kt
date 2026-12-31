package stapel.recorder

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.recorder.testing.InMemoryRecorderStore
import stapel.result.InternalStapelApi
import stapel.runtime.CheckedText
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.NotTextException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val alice = RecorderAccount.SignedIn("alice")
private val bob = RecorderAccount.SignedIn("bob")
private val guest = RecorderAccount.SignedIn("guest-1", guest = true)

@OptIn(InternalStapelApi::class)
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

    /** The ledger's own text, inside the checked one. */
    private suspend fun text(key: String) = assertIs<CheckedText.Text>(CheckedText.read { store.values[key] }).text

    private suspend fun rewrite(key: String, change: (String) -> String) {
        store.values[key] = CheckedText.wrap(change(text(key)))
    }

    private suspend fun RecorderLedger.ids() = pending.first().map { it.id }

    @Test
    fun aSecondAcceptedDoesNothingAndDeletesNoFile() = runTest {
        val ledger = ledger()
        ledger.record("one")
        ledger.record("two")
        ledger.accepted("one", "alice")
        ledger.accepted("one", "alice")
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
        assertEquals(false, ledger.accepted("one", "bob"))
        ledger.discardOwn("bob")
        ledger.discardOwn("")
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
    fun aMergeThatCannotBeWrittenIsDoneByTheNextUse() = runTest {
        account.value = guest
        val ledger = ledger()
        ledger.record("one")
        account.value = alice
        store.failAfter(0)
        assertFailsWith<InMemoryRecorderStore.WriteFailed> { ledger.merged("guest-1", "alice") }
        store.heal()
        assertEquals(listOf("one"), ledger.ids())
        assertEquals(listOf("one"), ledger().ids(), "it was stored, not only shown")
    }

    @Test
    fun mergedMovesAGuestsRecordingsOnly() = runTest {
        val ledger = ledger()
        ledger.record("one")
        ledger.merged("alice", "bob")
        assertEquals(listOf("one"), ledger.ids())
    }

    @Test
    fun idsAreComparedAsTheServerDoes() = runTest {
        account.value = guest
        val ledger = ledger()
        ledger.record("one")
        ledger.merged("GUEST-1", "Alice")
        account.value = RecorderAccount.SignedIn("ALICE")
        assertEquals(listOf("one"), ledger.ids())
        assertEquals(true, ledger.accepted("one", "alice"))
    }

    @Test
    fun whatWasTakenFromTheGuestIsAcceptedAfterTheMerge() = runTest {
        account.value = guest
        val ledger = ledger()
        ledger.record("one")
        account.value = alice
        ledger.merged("guest-1", "alice")
        assertEquals(true, ledger.accepted("one", "guest-1"))
        ledger.discardOwn("alice")
        assertTrue(exists("one.wav"), "the taker's file")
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
        ledger.discardOwn("alice")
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
        assertEquals(emptySet(), ledger.discarded.value, "nobody has to stop it any more")
        assertTrue("\"recordings\":[]" in text("ledger"))
    }

    @Test
    fun oneDamagedRecordingHidesNoOtherAndStaysAsItIs() = runTest {
        val ledger = ledger()
        ledger.record("one")
        val damaged = """{"id":5,"owner":"alice","later":{"a":[1]}}"""
        val key = store.values.keys.single()
        rewrite(key) { it.replace("\"recordings\":[", "\"recordings\":[$damaged,7,") }
        assertEquals(listOf("one"), ledger().ids())
        assertEquals(2, ledger().unreadable.first())
        ledger().record("two")
        ledger().discardOwn("alice")
        ledger().merged("alice", "bob")
        assertTrue("$damaged,7" in text(key))
    }

    @Test
    fun aTextThatIsNoLedgerIsLeftAndTheWorkGoesOn() = runTest {
        ledger().record("lost")
        val key = store.values.keys.single()
        for (broken in listOf("", "{\"version\":1,\"recor", "[]", "{}", "{\"version\":1,\"recordings\":3,\"trash\":[]}").flatMap { listOf(it, CheckedText.wrap(it)) }) {
            store.values.clear()
            store.values[key] = broken
            ledger().record("one")
            assertEquals(listOf("one"), ledger().ids(), broken)
            assertEquals(1, ledger().unreadable.first(), broken)
            assertEquals(broken, store.values[key])
        }
    }

    @Test
    fun whatANewerVersionAddedIsKept() = runTest {
        ledger().open("one", RecorderSpec(), Instant.fromEpochMilliseconds(1))
        val key = store.values.keys.single()
        rewrite(key) { it.replace("{\"id\"", "{\"colour\":\"red\",\"id\"").replaceFirst("{", "{\"extra\":1,") }
        write("one.wav")
        ledger().segmentClosed("one", segment("one.wav"))
        ledger().finish("one", listOf(track("one.wav")), 5.seconds)
        assertTrue("\"colour\":\"red\"" in text(key) && "\"extra\":1" in text(key))
    }

    @Test
    fun aNewerLedgerIsNeitherReadNorWritten() = runTest {
        ledger().record("one")
        val key = store.values.keys.single()
        rewrite(key) { it.replace("\"version\":1", "\"version\":2") }
        val newer = store.values.getValue(key)
        assertFailsWith<IllegalStateException> { ledger().open("two", RecorderSpec(), Instant.fromEpochMilliseconds(1)) }
        assertFailsWith<IllegalStateException> { ledger().discardOwn("alice") }
        assertEquals(mapOf(key to newer), store.values.toMap())
    }

    @Test
    fun aFormatThisVersionDoesNotKnowIsKeptAndCounted() = runTest {
        ledger().record("one")
        ledger().record("two")
        val key = store.values.keys.single()
        rewrite(key) { it.replaceFirst("\"Wav\"", "\"Flac\"") }
        assertEquals(listOf("two"), ledger().ids())
        assertEquals(1, ledger().unreadable.first())
        assertTrue(exists("one.wav"))
        ledger().discardOwn("alice")
        assertEquals(false, exists("one.wav"), "its owner can still delete it")
    }

    @Test
    fun aLockedStoreIsWaitedForAndSaysNothingMeanwhile() = runTest {
        ledger().record("one")
        var isLocked = true
        val locked = object : DeviceOnlyStore {
            override suspend fun read(key: String): String? = if (isLocked) error("locked") else store.read(key)

            override suspend fun write(key: String, value: String?) = if (isLocked) error("locked") else store.write(key, value)
        }
        val ledger = RecorderLedger(locked, files(), account)
        val seen = mutableListOf<List<String>>()
        backgroundScope.launch { ledger.pending.collect { all -> seen += all.map { it.id } } }
        testScheduler.advanceTimeBy(60.seconds)
        assertEquals(emptyList(), seen)
        assertFailsWith<IllegalStateException> { ledger.open("two", RecorderSpec(), Instant.fromEpochMilliseconds(1)) }
        isLocked = false
        testScheduler.advanceTimeBy(31.seconds)
        assertEquals(listOf(listOf("one")), seen)
    }

    @Test
    fun anotherAccountsListIsTakenAwayBeforeTheStoreIsRead() = runTest {
        ledger().record("one")
        var answers = true
        val slow = object : DeviceOnlyStore by store {
            override suspend fun read(key: String): String? = if (answers) store.read(key) else awaitCancellation()
        }
        val seen = mutableListOf<List<String>>()
        val ledger = RecorderLedger(slow, files(), account)
        backgroundScope.launch { ledger.pending.collect { all -> seen += all.map { it.id } } }
        testScheduler.runCurrent()
        answers = false
        account.value = bob
        testScheduler.runCurrent()
        assertEquals(listOf(listOf("one"), emptyList()), seen)
    }

    @Test
    fun theListFollowsWhatALaterUseCompletes() = runTest {
        account.value = guest
        val ledger = ledger()
        ledger.record("one")
        account.value = alice
        val seen = mutableListOf<List<String>>()
        backgroundScope.launch { ledger.pending.collect { all -> seen += all.map { it.id } } }
        testScheduler.runCurrent()
        store.failAfter(0)
        assertFailsWith<InMemoryRecorderStore.WriteFailed> { ledger.merged("guest-1", "alice") }
        store.heal()
        ledger.unfinished()
        testScheduler.runCurrent()
        assertEquals(listOf(emptyList(), listOf("one")), seen)
    }

    @Test
    fun aFullDiskDoesNotStopADeletion() = runTest {
        val ledger = ledger()
        ledger.record("one")
        val full = object : DeviceOnlyStore by store {
            override suspend fun write(key: String, value: String?) = if (exists("one.wav")) error("disk full") else store.write(key, value)
        }
        RecorderLedger(full, files(), account).discardOwn("alice")
        assertEquals(false, exists("one.wav"))
        assertEquals(emptyList(), ledger().ids())
    }

    @Test
    fun aRunningSessionHearsThatItWasDeleted() = runTest {
        val ledger = ledger()
        ledger.open("live", RecorderSpec(), Instant.fromEpochMilliseconds(1))
        ledger.discardOwn("alice")
        assertEquals(setOf("live"), ledger.discarded.value)
        assertEquals(false, ledger.segmentOpened("live", segment("live-0.wav")))
        write("live-1.wav")
        assertEquals(false, ledger.segmentClosed("live", segment("live-1.wav")))
        assertEquals(false, exists("live-1.wav"))
        assertEquals(null, ledger.finish("live", listOf(track("live.wav")), 5.seconds))
        assertEquals(emptySet(), ledger.discarded.value)
    }

    @Test
    fun anIdIsUsedOnceAndAFinishedRecordingIsNotDropped() = runTest {
        val ledger = ledger()
        ledger.record("one")
        assertFailsWith<IllegalArgumentException> { ledger.open("one", RecorderSpec(), Instant.fromEpochMilliseconds(1)) }
        assertFailsWith<IllegalArgumentException> { ledger.finish("one", emptyList(), 5.seconds) }
        ledger.drop("one")
        assertEquals(listOf("one"), ledger.ids())
        assertTrue(exists("one.wav"))
    }

    @Test
    fun aFileNameUsedAgainIsNotDeletedForTheOldOne() = runTest {
        var stuck = true
        val sticky = object : AudioStorage by storage {
            override suspend fun delete(handle: AudioHandle): Boolean = !stuck && storage.delete(handle)
        }
        val ledger = RecorderLedger(store, RecorderFiles(sticky) { "$root/$it" }, account)
        ledger.record("one")
        ledger.discardOwn("alice")
        ledger.record("one")
        stuck = false
        assertEquals(listOf("one"), ledger.ids())
        assertTrue(exists("one.wav"))
    }

    /** One byte of the stored text goes bad; Android, a desktop and a browser read it as another character. */
    private fun spoil(key: String, name: String): String {
        val bytes = store.values.getValue(key).encodeToByteArray()
        bytes[store.values.getValue(key).indexOf(name)] = 0xff.toByte()
        return bytes.decodeToString().also { store.values[key] = it }
    }

    @Test
    fun aBadByteIsNoticedAndItsTextIsNeverWrittenOver() = runTest {
        ledger().record("lost")
        val first = spoil("ledger", "lost.wav")
        assertEquals(emptyList(), ledger().ids())
        assertEquals(1, ledger().unreadable.first())
        ledger().record("one")
        ledger().discardOwn("alice")
        ledger().record("two")
        val second = spoil("ledger.1", "two.wav")
        ledger().record("three")
        assertEquals(listOf("three"), ledger().ids())
        assertEquals(2, ledger().unreadable.first())
        assertEquals(listOf(first, second), listOf("ledger", "ledger.1").map { store.values[it] })
        assertTrue(exists("lost.wav") && exists("two.wav"))
    }

    @Test
    fun aFileThatADamagedTextNamesIsNotDeleted() = runTest {
        ledger().record("one")
        spoil("ledger", "secret")
        ledger().record("one")
        ledger().discardOwn("alice")
        assertEquals(emptyList(), ledger().ids())
        assertTrue(exists("one.wav"))
    }

    /** What an iPhone's store does with the same byte. */
    @Test
    fun aTextThatIsNoTextStopsNobody() = runTest {
        ledger().record("lost")
        val strict = object : DeviceOnlyStore by store {
            override suspend fun read(key: String): String? =
                store.read(key)?.also { if ('\uFFFD' in it) throw NotTextException("not UTF-8 text", it) }
        }
        spoil("ledger", "lost.wav")
        account.value = bob
        val ledger = RecorderLedger(strict, files(), account)
        ledger.record("one")
        assertEquals(listOf("one"), ledger.ids())
        assertEquals(1, ledger.unreadable.first())
    }

    @Test
    fun theListLosesWhatIsToBeDeletedAlsoWhenItCannotBeWritten() = runTest {
        val ledger = ledger()
        ledger.record("one")
        val seen = mutableListOf<List<String>>()
        backgroundScope.launch { ledger.pending.collect { all -> seen += all.map { it.id } } }
        testScheduler.runCurrent()
        store.failAfter(0)
        assertFailsWith<InMemoryRecorderStore.WriteFailed> { ledger.discardOwn("alice") }
        testScheduler.runCurrent()
        assertEquals(listOf(listOf("one"), emptyList()), seen)
    }

    @Test
    fun theListLosesWhatIsToBeDeletedAlsoWhenTheDeletionIsCancelled() = runTest {
        for (lost in listOf(false, true)) {
            account.value = alice
            val id = "lost-$lost"
            ledger().record(id)
            if (lost) rewrite("ledger") { it.replace("\"guest\":false", "\"guest\":true") }
            var hangs = false
            val slow = object : DeviceOnlyStore {
                override suspend fun read(key: String): String? = store.read(key)

                override suspend fun write(key: String, value: String?) = if (hangs) awaitCancellation() else store.write(key, value)
            }
            if (lost) account.value = RecorderAccount.SignedOut
            val ledger = RecorderLedger(slow, files(), account)
            val seen = mutableListOf<Int>()
            backgroundScope.launch {
                if (lost) ledger.orphanedCount.collect { seen += it } else ledger.pending.collect { seen += it.size }
            }
            testScheduler.runCurrent()
            hangs = true
            val tap = backgroundScope.launch { if (lost) ledger.discardOrphaned() else ledger.discardOwn("alice") }
            testScheduler.runCurrent()
            hangs = false
            tap.cancel()
            testScheduler.runCurrent()
            assertEquals(listOf(1, 0), seen, "lost=$lost")
            assertEquals(false, exists("$id.wav"))
        }
    }

    @Test
    fun aDeletionAskedForWhileTheStoreCannotBeReadIsHiddenOnceItCan() = runTest {
        ledger().record("one")
        var isLocked = false
        val locking = object : DeviceOnlyStore {
            override suspend fun read(key: String): String? = if (isLocked) error("locked") else store.read(key)

            override suspend fun write(key: String, value: String?) = if (isLocked) error("locked") else store.write(key, value)
        }
        val ledger = RecorderLedger(locking, files(), account)
        val seen = mutableListOf<Int>()
        backgroundScope.launch { ledger.pending.collect { seen += it.size } }
        testScheduler.runCurrent()
        isLocked = true
        assertFailsWith<IllegalStateException> { ledger.discardOwn("alice") }
        isLocked = false
        testScheduler.advanceTimeBy(60.seconds)
        assertEquals(listOf(1, 0), seen)
    }

    @Test
    fun aCancelOnAFullDiskDeletesTheSound() = runTest {
        val ledger = ledger()
        ledger.segmentIn("cut")
        store.failAfter(0)
        assertFailsWith<InMemoryRecorderStore.WriteFailed> { ledger.drop("cut") }
        assertEquals(false, exists("cut-0.wav"))
        assertEquals(emptyList(), ledger.unfinished())
        store.heal()
        ledger.unfinished()
        assertEquals(emptyList(), ledger().unfinished(), "finished by the next use")
    }

    @Test
    fun aDeletedSessionThatEndsOnAFullDiskLeavesNoSound() = runTest {
        val ledger = ledger()
        ledger.segmentIn("cut")
        ledger.discardOwn("alice")
        write("cut.wav")
        store.failAfter(0)
        assertFailsWith<InMemoryRecorderStore.WriteFailed> { ledger.finish("cut", listOf(track("cut.wav")), 5.seconds) }
        assertEquals(false, exists("cut.wav"))
    }

    @Test
    fun whatIsAskedForWhileTheStoreIsLockedIsDoneOnceItOpens() = runTest {
        ledger().record("one")
        var isLocked = true
        val locked = object : DeviceOnlyStore by store {
            override suspend fun read(key: String): String? = if (isLocked) error("locked") else store.read(key)
        }
        val ledger = RecorderLedger(locked, files(), account)
        assertFailsWith<IllegalStateException> { ledger.discardOwn("alice") }
        isLocked = false
        assertEquals(emptyList(), ledger.ids())
        assertEquals(false, exists("one.wav"))
        ledger.record("two")
        assertEquals(listOf("two"), ledger.ids(), "it was for what was there then")
    }

    @Test
    fun aGuestsRecordingThatWasMergedAfterAFailedDeletionStays() = runTest {
        account.value = guest
        val ledger = ledger()
        ledger.record("one")
        account.value = RecorderAccount.SignedOut
        val stuck = object : AudioStorage by storage {
            override suspend fun delete(handle: AudioHandle): Boolean = error("no")
        }
        val failing = RecorderLedger(store, RecorderFiles(stuck) { "$root/$it" }, account)
        store.failAfter(0)
        assertFailsWith<InMemoryRecorderStore.WriteFailed> { failing.discardOrphaned() }
        store.heal()
        ledger.merged("guest-1", "alice")
        account.value = alice
        assertEquals(listOf("one"), failing.ids())
        assertTrue(exists("one.wav"))
    }

    @Test
    fun afterACrashATrackIsToldFromItsSegments() = runTest {
        val ledger = ledger()
        ledger.segmentIn("cut")
        ledger.segmentOpened("cut", segment("cut.wav").copy(role = FileRole.Track, duration = null))
        ledger.segmentOpened("cut", segment("cut.peaks").copy(role = FileRole("peaks")))
        assertEquals(
            listOf(FileRole.Segment to 5.seconds, FileRole.Track to null, FileRole("peaks") to 5.seconds),
            ledger().unfinished().single().segments.map { it.role to it.duration },
        )
        ledger.finish("cut", listOf(track("cut.wav")), 5.seconds)
        assertTrue("\"role\":\"track\"" in text("ledger") && "segment" !in text("ledger"))
    }

    @Test
    fun aLostGuestsFilesSayWhatTheyAre() = runTest {
        account.value = guest
        val ledger = ledger()
        ledger.segmentIn("cut")
        ledger.segmentOpened("cut", segment("cut.wav").copy(role = FileRole.Track, duration = null))
        account.value = RecorderAccount.SignedOut
        assertEquals(
            listOf(FileRole.Segment to 5.seconds, FileRole.Track to null),
            ledger.orphaned().single().files.map { it.role to it.duration },
        )
    }

    @Test
    fun aRunningSessionIsToldFromOneThatWasCutOff() = runTest {
        val ledger = ledger()
        ledger.segmentIn("cut")
        assertEquals(true, ledger.unfinished().single().running)
        assertEquals(false, ledger().unfinished().single().running)
        account.value = RecorderAccount.Unknown
        assertEquals(emptyList(), ledger().unfinished(), "nobody is known yet")
    }

    private suspend fun RecorderLedger.segmentIn(id: String) {
        write("$id-0.wav")
        open(id, RecorderSpec(), Instant.fromEpochMilliseconds(1))
        segmentClosed(id, segment("$id-0.wav"))
    }
}
