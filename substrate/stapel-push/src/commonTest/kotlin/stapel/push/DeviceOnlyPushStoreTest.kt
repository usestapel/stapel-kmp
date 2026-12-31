package stapel.push

import kotlinx.coroutines.test.runTest
import stapel.result.InternalStapelApi
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.NotTextException
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Instant

/** A device-only store in memory. */
internal class FakeDeviceOnlyStore : DeviceOnlyStore {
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

internal class Died : Exception("the process died here")

/** The preferences, with what an earlier build left there. */
internal class FakePushPreferences(var record: PushRecord? = null, var offers: String? = null) : PushPreferences {
    var dies = false
    override var turnedOff: Boolean = false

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

/** The push state on the device-only store, and how what an earlier build kept in the preferences moves over. */
class DeviceOnlyPushStoreTest {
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
        tokenDeletionOwed = true,
    )
    private val files = FakeDeviceOnlyStore()
    private val earlier = FakePushPreferences()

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
    fun aRecordOfAnEarlierBuildOwesNoDeletion() {
        val text = encodeRecordText(everything).lines().filterNot { it.startsWith("tokenDeletionOwed") }.joinToString("\n")
        assertEquals(everything.copy(tokenDeletionOwed = false), decodeRecordText(text))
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

    @Test
    fun theFirstLoadOfEitherStoreMovesBoth() = runTest {
        val loads = listOf<suspend () -> Unit>({ store().load() }, { offers().load() })
        for (load in loads) {
            earlier.record = everything
            earlier.offers = "push:alice\t5"
            files.texts.clear()
            load()
            assertNull(earlier.record, "accounts are still where a backup takes them")
            assertNull(earlier.offers, "accounts are still where a backup takes them")
            assertEquals(everything.copy(registeredFingerprint = null), store().load())
            assertEquals(mapOf("push:alice" to 5L), offers().load())
        }
    }

    @Test
    fun aRecordInAnUnknownFormatIsNotReadAsNoneAndNotWrittenOver() = runTest {
        for (text in listOf("stapel.push 2\noptedOut\talice\n", "")) {
            files.texts["record"] = text
            assertFailsWith<IllegalStateException>("'$text'") { store().load() }
            assertFailsWith<IllegalStateException> { store().update { it.copy(enabled = true) } }
            assertEquals(text, files.texts["record"])
        }
    }

    @Test
    fun anOptOutOfAnEarlierBuildGoesOnTravellingWithoutTheAccount() = runTest {
        val table = listOf(
            PushRecord(optedOut = setOf("alice")) to true,
            PushRecord(installationOptedOut = true) to true,
            PushRecord(enabled = true, offered = setOf("alice")) to false,
        )
        for ((record, off) in table) {
            files.texts.clear()
            earlier.turnedOff = false
            earlier.record = record
            store().load()
            assertEquals(off, earlier.turnedOff, "$record")
        }
    }

    @Test
    fun theRememberedRefusalSpeaksOnlyWhereThereIsNoRecord() = runTest {
        store().rememberTurnedOff(true)
        assertEquals(PushRecord(installationOptedOut = true), store().load())
        store().save(PushRecord(enabled = true, optedOut = setOf("bob")))
        assertEquals(PushRecord(enabled = true, optedOut = setOf("bob")), store().load())
        files.texts.clear()
        store().rememberTurnedOff(false)
        assertEquals(PushRecord(), store().load())
    }

    @OptIn(InternalStapelApi::class)
    @Test
    fun aRecordThatIsNoTextIsLikeOneThatCannotBeRead() = runTest {
        for (failure in listOf(IllegalStateException("locked"), NotTextException("not UTF-8 text", "stapel.push 1"))) {
            files.texts["record"] = "kept"
            val failing = object : DeviceOnlyStore by files {
                override suspend fun read(key: String): String? = throw failure
            }
            val store = DeviceOnlyPushStore(failing, earlier, EmptyCoroutineContext)
            // By class and message: a coroutine may hand on a copy of what was thrown.
            val thrown = assertFailsWith<IllegalStateException> { store.load() }
            assertEquals(failure::class to failure.message, thrown::class to thrown.message)
            assertFailsWith<IllegalStateException> { store.update { it.copy(enabled = true) } }
            assertEquals("kept", files.texts["record"])
        }
    }
}
