package stapel.push

import kotlinx.coroutines.test.runTest
import stapel.runtime.DeviceOnlyStore
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Instant

/** The push state on the device-only store, and how what an earlier build kept in the preferences moves over. */
class DeviceOnlyPushStoreTest {
    private class Died : Exception("the process died here")

    private class Files : DeviceOnlyStore {
        val texts = mutableMapOf<String, String>()
        var full = false
        var writes = 0

        override suspend fun read(key: String): String? = texts[key]

        override suspend fun write(key: String, value: String?) {
            if (full) error("disk full")
            writes++
            if (value == null) texts.remove(key) else texts[key] = value
        }
    }

    private class Earlier(var record: PushRecord? = null, var offers: String? = null) : EarlierPushStore {
        var dies = false

        override fun record(): PushRecord? = record

        override fun removeRecord() {
            if (dies) throw Died()
            record = null
        }

        override fun offers(): String? = offers

        override fun removeOffers() {
            if (dies) throw Died()
            offers = null
        }
    }

    private val everything = PushRecord(
        enabled = true,
        optedOut = setOf("bob", "carol"),
        offered = setOf("alice", "bob"),
        registeredFingerprint = "a token of some device",
        registeredAccount = "alice",
        installationOptedOut = true,
        refusedTimeZone = RefusedValue("Mars/Olympus", Instant.fromEpochMilliseconds(1_700_000_000_000), "2.4|1 (100%)"),
        refusedLocale = RefusedValue("xx-YY", Instant.fromEpochMilliseconds(1_700_000_000_001), null),
        sessionAccount = "alice",
    )
    private val files = Files()
    private val earlier = Earlier()

    private fun store() = DeviceOnlyPushStore(files, earlier, EmptyCoroutineContext)

    private fun offers() = DeviceOnlyPushOfferStore(files, earlier, EmptyCoroutineContext)

    @Test
    fun aFreshInstallationStartsWithNothingAndKeepsWhatItSaves() = runTest {
        assertEquals(PushRecord(), store().load())
        assertEquals(0, files.writes)
        store().save(everything)
        assertEquals(everything, store().load(), "the store's own registration is its own")
    }

    @Test
    fun anyAccountNameSurvivesTheText() = runTest {
        val odd = PushRecord(optedOut = setOf("a\tb", "c\nenabled\ttrue", "100%", "%0A", "%250A", "\r", "ä"))
        store().save(odd)
        assertEquals(odd, store().load())
    }

    @Test
    fun anUpdateKeepsEveryChoiceAndDropsTheRegistrationFingerprint() = runTest {
        earlier.record = everything
        val kept = everything.copy(registeredFingerprint = null)
        assertEquals(kept, store().load())
        assertNull(earlier.record, "the accounts are still where a backup takes them")
        assertEquals(kept, store().load())
        assertEquals(1, files.writes, "the second run did something")
    }

    @Test
    fun anUpdateThatDiedAfterTheCopyIsFinishedAndTheNewerRecordWins() = runTest {
        earlier.record = everything.copy(optedOut = emptySet())
        earlier.dies = true
        assertFailsWith<Died> { store().load() }
        earlier.dies = false
        store().save(PushRecord(optedOut = setOf("alice")))
        assertEquals(setOf("alice"), store().load().optedOut, "the old record came back over an opt-out made since")
        assertNull(earlier.record)
    }

    @Test
    fun anUpdateThatCannotWriteUsesTheOldRecordAndKeepsIt() = runTest {
        earlier.record = everything
        files.full = true
        assertEquals(everything.copy(registeredFingerprint = null), store().load())
        assertEquals(everything, earlier.record, "the only copy was removed")
        files.full = false
        assertEquals(setOf("bob", "carol"), store().load().optedOut)
        assertNull(earlier.record)
    }

    @Test
    fun theAnswersToTheOffersMoveOverOnce() = runTest {
        earlier.offers = encodeOffers(mapOf("push:alice" to 5L, "install:bob" to 7L))
        earlier.dies = true
        assertFailsWith<Died> { offers().load() }
        earlier.dies = false
        assertEquals(mapOf("push:alice" to 5L, "install:bob" to 7L), offers().load())
        assertNull(earlier.offers)
        offers().save(mapOf("push:alice" to 9L))
        assertEquals(mapOf("push:alice" to 9L), offers().load())
    }

    @Test
    fun anAnswerThatCannotBeWrittenHoldsForTheProcess() = runTest {
        val offers = offers()
        files.full = true
        offers.save(mapOf("push:alice" to 5L))
        assertEquals(mapOf("push:alice" to 5L), offers.load())
    }
}
