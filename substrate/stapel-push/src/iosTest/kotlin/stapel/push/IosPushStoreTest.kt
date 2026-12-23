package stapel.push

import kotlinx.coroutines.test.runTest
import platform.Foundation.NSUserDefaults
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The iOS store over real NSUserDefaults: the earlier format's opt-out is read, kept until handed over, then removed. */
class IosPushStoreTest {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val store = platformPushStore(object : PlatformContext {}, defaultDispatchers())
    private val keys = listOf(
        KEY_ENABLED, KEY_OPTED_OUT, KEY_OFFERED, KEY_FINGERPRINT, KEY_ACCOUNT,
        KEY_REFUSED_TIME_ZONE, KEY_REFUSED_LOCALE, KEY_INSTALLATION_OPTED_OUT,
    )

    @AfterTest
    fun clear() {
        keys.forEach(defaults::removeObjectForKey)
    }

    @Test
    fun anInstallationThatTurnedPushOffInTheEarlierFormatStaysOffUntilAnAccountTakesItOver() = runTest {
        clear()
        defaults.setBool(false, "stapel.push.enabled")
        defaults.setBool(true, "stapel.push.opted_out")
        val loaded = store.load()
        assertTrue(loaded.installationOptedOut)
        store.save(loaded)
        assertTrue(defaults.boolForKey("stapel.push.opted_out"), "the earlier opt-out was dropped before an account took it over")
        store.save(loaded.copy(installationOptedOut = false, optedOut = setOf("alice")))
        assertNull(defaults.objectForKey("stapel.push.opted_out"))
        assertEquals(setOf("alice"), store.load().optedOut)
    }

    @Test
    fun refusedValuesSurviveARoundTrip() = runTest {
        clear()
        val zone = RefusedValue("Mars/Olympus", Instant.fromEpochMilliseconds(1_700_000_000_000), "2.4.1 (812)")
        val locale = RefusedValue("xx-YY", Instant.fromEpochMilliseconds(1_700_000_000_001), null)
        store.save(PushRecord(refusedTimeZone = zone, refusedLocale = locale, sessionAccount = "alice"))
        val loaded = store.load()
        assertEquals(zone, loaded.refusedTimeZone)
        assertEquals(locale, loaded.refusedLocale)
        assertEquals("alice", loaded.sessionAccount)
        store.save(loaded.copy(sessionAccount = null))
        assertFalse(defaults.objectForKey("stapel.push.session_account") != null)
        store.save(loaded.copy(refusedTimeZone = null))
        assertFalse(defaults.objectForKey("stapel.push.refused_time_zone") != null)
    }
}
