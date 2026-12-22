package stapel.push

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The Android store under Robolectric: the earlier format's opt-out is read, kept until handed over, then removed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPushStoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val prefs = app.getSharedPreferences("stapel.push", Context.MODE_PRIVATE)
    private val store = platformPushStore(PlatformContext(app), defaultDispatchers())

    @Test
    fun anInstallationThatTurnedPushOffInTheEarlierFormatStaysOffUntilAnAccountTakesItOver() = runBlocking {
        prefs.edit().clear().putBoolean("stapel.push.enabled", false).putBoolean("stapel.push.opted_out", true).commit()
        val loaded = store.load()
        assertTrue(loaded.installationOptedOut)
        store.save(loaded)
        assertTrue(prefs.getBoolean("stapel.push.opted_out", false), "the earlier opt-out was dropped before an account took it over")
        store.save(loaded.copy(installationOptedOut = false, optedOut = setOf("alice")))
        assertFalse(prefs.contains("stapel.push.opted_out"))
        assertEquals(setOf("alice"), store.load().optedOut)
    }

    @Test
    fun refusedValuesSurviveARoundTrip() = runBlocking {
        prefs.edit().clear().commit()
        val zone = RefusedValue("Mars/Olympus", Instant.fromEpochMilliseconds(1_700_000_000_000), "2.4.1 (812)")
        val locale = RefusedValue("xx-YY", Instant.fromEpochMilliseconds(1_700_000_000_001), null)
        store.save(PushRecord(refusedTimeZone = zone, refusedLocale = locale))
        val loaded = store.load()
        assertEquals(zone, loaded.refusedTimeZone)
        assertEquals(locale, loaded.refusedLocale)
        store.save(loaded.copy(refusedTimeZone = null))
        assertFalse(prefs.contains("stapel.push.refused_time_zone"))
    }
}
