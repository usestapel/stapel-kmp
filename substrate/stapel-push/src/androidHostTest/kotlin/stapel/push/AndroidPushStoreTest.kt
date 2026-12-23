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
import java.io.File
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
    fun refusedValuesSurviveTheXmlFileOnDisk() = runBlocking {
        prefs.edit().clear().commit()
        val zone = RefusedValue("Mars/Olympus", Instant.fromEpochMilliseconds(1_700_000_000_000), "2.4|1 (100%)")
        store.save(PushRecord(enabled = true, optedOut = setOf("bob"), refusedTimeZone = zone))
        // What SharedPreferencesImpl does when a new process loads the file: parse the XML on disk.
        val file = File(app.dataDir, "shared_prefs/stapel.push.xml")
        val xml = file.readText()
        // XML 1.0 has no control characters but tab, newline and return, raw or as a character reference.
        val references = Regex("&#(x[0-9a-fA-F]+|[0-9]+);").findAll(xml).map { it.groupValues[1] }
            .map { if (it.startsWith("x")) it.drop(1).toInt(16) else it.toInt() }
        val control = xml.filter { it < ' ' }.map { it.code } + references.filter { it < 32 }
        assertTrue(control.all { it == 9 || it == 10 || it == 13 }, "not well-formed XML 1.0: $xml")
        val read = Class.forName("com.android.internal.util.XmlUtils")
            .getMethod("readMapXml", java.io.InputStream::class.java)
            .invoke(null, file.inputStream()) as Map<*, *>
        assertEquals(true, read["stapel.push.enabled"], "the file did not parse back: $read")
        assertEquals(zone, decodeRefusedValue(read["stapel.push.refused_time_zone"] as String?))
    }

    @Test
    fun refusedValuesSurviveARoundTrip() = runBlocking {
        prefs.edit().clear().commit()
        val zone = RefusedValue("Mars/Olympus", Instant.fromEpochMilliseconds(1_700_000_000_000), "2.4.1 (812)")
        val locale = RefusedValue("xx-YY", Instant.fromEpochMilliseconds(1_700_000_000_001), null)
        store.save(PushRecord(refusedTimeZone = zone, refusedLocale = locale, sessionAccount = "alice"))
        val loaded = store.load()
        assertEquals(zone, loaded.refusedTimeZone)
        assertEquals(locale, loaded.refusedLocale)
        assertEquals("alice", loaded.sessionAccount)
        store.save(loaded.copy(sessionAccount = null))
        assertFalse(prefs.contains("stapel.push.session_account"))
        store.save(loaded.copy(refusedTimeZone = null))
        assertFalse(prefs.contains("stapel.push.refused_time_zone"))
    }
}
