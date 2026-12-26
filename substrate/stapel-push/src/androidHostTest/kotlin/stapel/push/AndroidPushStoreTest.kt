package stapel.push

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The Android stores under Robolectric, and the takeover of what an earlier build kept in SharedPreferences. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPushStoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val prefs = app.getSharedPreferences("stapel.push", Context.MODE_PRIVATE)
    private val directory = File(app.noBackupFilesDir, "stapel-push")

    private fun store() = platformPushStore(PlatformContext(app), defaultDispatchers())

    @Before
    fun clean() {
        prefs.edit().clear().commit()
        directory.deleteRecursively()
    }

    @Test
    fun theRecordIsKeptInTheNoBackupDirectory(): Unit = runBlocking {
        val zone = RefusedValue("Mars/Olympus", Instant.fromEpochMilliseconds(1_700_000_000_000), "2.4|1 (100%)")
        val record = PushRecord(enabled = true, optedOut = setOf("bob"), registeredFingerprint = "f", registeredAccount = "alice", refusedTimeZone = zone)
        store().save(record)
        assertEquals(record, store().load())
        assertEquals(listOf("record.txt"), directory.list().orEmpty().toList())
        assertTrue(prefs.all.isEmpty(), "accounts in the preferences, which a backup carries: ${prefs.all}")
    }

    @Test
    fun whatAnEarlierBuildKeptMovesOverOnceWithEveryChoice(): Unit = runBlocking {
        prefs.edit()
            .putBoolean("stapel.push.enabled", true)
            .putStringSet("stapel.push.opted_out_accounts", setOf("bob"))
            .putStringSet("stapel.push.offered_accounts", setOf("alice", "bob"))
            .putString("stapel.push.registered_fingerprint", "another device's token")
            .putString("stapel.push.registered_account", "alice")
            .putString("stapel.push.session_account", "alice")
            .putString("stapel.push.refused_locale", "1700000000000||xx-YY")
            .putString("stapel.push.offers", "push:alice\t5")
            .commit()
        val expected = PushRecord(
            enabled = true, optedOut = setOf("bob"), offered = setOf("alice", "bob"), registeredAccount = "alice", sessionAccount = "alice",
            refusedLocale = RefusedValue("xx-YY", Instant.fromEpochMilliseconds(1_700_000_000_000), null),
        )
        assertEquals(expected, store().load())
        assertEquals(mapOf("push:alice" to 5L), platformPushOfferStore(PlatformContext(app), defaultDispatchers()).load())
        assertEquals(mapOf<String, Any?>("stapel.push.turned_off" to true), prefs.all, "left where a backup takes it")
        assertEquals(expected, store().load())
    }

    @Test
    fun onlyTheRefusalItselfStaysInThePreferences(): Unit = runBlocking {
        store().rememberTurnedOff(true)
        assertEquals(mapOf<String, Any?>("stapel.push.turned_off" to true), prefs.all, "a backup does not carry the refusal")
        assertEquals(PushRecord(installationOptedOut = true), store().load())
        store().rememberTurnedOff(false)
        assertTrue(prefs.all.isEmpty())
        assertEquals(PushRecord(), store().load())
    }

    @Test
    fun anInstallationThatTurnedPushOffInTheEarliestFormatStaysOffUntilAnAccountTakesItOver(): Unit = runBlocking {
        prefs.edit().putBoolean("stapel.push.enabled", false).putBoolean("stapel.push.opted_out", true).commit()
        val loaded = store().load()
        assertTrue(loaded.installationOptedOut)
        store().save(loaded)
        assertTrue(store().load().installationOptedOut, "the earlier opt-out was dropped before an account took it over")
        store().save(loaded.copy(installationOptedOut = false, optedOut = setOf("alice")))
        assertEquals(PushRecord(optedOut = setOf("alice")), store().load())
    }
}
