package stapel.push

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDefaults
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The iOS stores over the simulator's files, and the takeover of what an earlier build kept in the real NSUserDefaults. */
@OptIn(ExperimentalForeignApi::class)
class IosPushStoreTest {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val platform = object : PlatformContext {}
    private val directory = "${NSHomeDirectory()}/Library/Application Support/stapel-push"

    private fun store() = platformPushStore(platform, defaultDispatchers())

    @BeforeTest
    @AfterTest
    fun clean() {
        (RECORD_KEYS + KEY_OFFERS + KEY_TURNED_OFF).forEach(defaults::removeObjectForKey)
        NSFileManager.defaultManager.removeItemAtPath(directory, null)
    }

    @Test
    fun theRecordIsKeptInADirectoryNoBackupTakes() = runTest {
        val zone = RefusedValue("Mars/Olympus", Instant.fromEpochMilliseconds(1_700_000_000_000), "2.4.1 (812)")
        val record = PushRecord(enabled = true, optedOut = setOf("bob"), registeredFingerprint = "f", registeredAccount = "alice", refusedTimeZone = zone)
        store().save(record)
        assertEquals(record, store().load())
        assertTrue(RECORD_KEYS.all { defaults.objectForKey(it) == null }, "accounts in the preferences, which a backup carries")
        val marks = NSURL.fileURLWithPath(directory).resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)
        assertEquals(true, marks?.get(NSURLIsExcludedFromBackupKey))
    }

    @Test
    fun whatAnEarlierBuildKeptMovesOverOnceWithEveryChoice() = runTest {
        defaults.setBool(true, "stapel.push.enabled")
        defaults.setObject(listOf("bob"), "stapel.push.opted_out_accounts")
        defaults.setObject(listOf("alice", "bob"), "stapel.push.offered_accounts")
        defaults.setObject("another device's token", "stapel.push.registered_fingerprint")
        defaults.setObject("alice", "stapel.push.registered_account")
        defaults.setObject("alice", "stapel.push.session_account")
        defaults.setObject("push:alice\t5", "stapel.push.offers")
        val expected = PushRecord(
            enabled = true, optedOut = setOf("bob"), offered = setOf("alice", "bob"), registeredAccount = "alice", sessionAccount = "alice",
        )
        assertEquals(expected, store().load())
        assertEquals(mapOf("push:alice" to 5L), platformPushOfferStore(platform, defaultDispatchers()).load())
        assertTrue((RECORD_KEYS + KEY_OFFERS).all { defaults.objectForKey(it) == null }, "left where a backup takes it")
        assertEquals(expected, store().load())
    }

    @Test
    fun onlyTheRefusalItselfStaysInThePreferences() = runTest {
        store().rememberTurnedOff(true)
        assertTrue(defaults.boolForKey("stapel.push.turned_off"), "a backup does not carry the refusal")
        assertEquals(PushRecord(installationOptedOut = true), store().load())
        store().rememberTurnedOff(false)
        assertNull(defaults.objectForKey("stapel.push.turned_off"))
        assertEquals(PushRecord(), store().load())
    }

    @Test
    fun anInstallationThatTurnedPushOffInTheEarliestFormatStaysOffUntilAnAccountTakesItOver() = runTest {
        defaults.setBool(false, "stapel.push.enabled")
        defaults.setBool(true, "stapel.push.opted_out")
        val loaded = store().load()
        assertTrue(loaded.installationOptedOut)
        store().save(loaded)
        assertTrue(store().load().installationOptedOut, "the earlier opt-out was dropped before an account took it over")
        store().save(loaded.copy(installationOptedOut = false, optedOut = setOf("alice")))
        assertEquals(PushRecord(optedOut = setOf("alice")), store().load())
        assertNull(defaults.objectForKey("stapel.push.opted_out"))
    }
}
