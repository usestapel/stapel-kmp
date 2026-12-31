@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import stapel.runtime.AppLifecycle
import stapel.runtime.AppPhase
import stapel.runtime.DeviceOnlyStore
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** A vault's own timeout is a `CancellationException` too, and says nothing about its caller. */
class VaultTimeoutTest {
    private class SlowVault(val stored: RecordingVault = RecordingVault()) : TokenVault by stored {
        var slowWrite = false
        var slowClear = false

        override suspend fun write(session: StoredSession) = if (slowWrite) withTimeout(1.seconds) { awaitCancellation() } else stored.write(session)

        override suspend fun clear() = if (slowClear) withTimeout(1.seconds) { awaitCancellation() } else stored.clear()
    }

    private fun TestScope.manager(vault: TokenVault, marks: DeviceOnlyStore? = null, lifecycle: AppLifecycle? = null) = SessionManager(
        SessionDependencies(vault, backgroundScope, FakeClock(), lifecycle = lifecycle, signOutMarks = marks),
        ScriptedRefresher { RefreshOutcome.Rotated(pair("A2")) },
        Bearer,
    )

    @Test
    fun aWriteThatTimesOutIsARefusedWrite() = runTest {
        val manager = manager(SlowVault().apply { slowWrite = true })
        manager.restore()
        manager.adopt(pair("A"), SessionKind.Authenticated)
        assertEquals(if (inBrowser) null else "access-A", manager.accessToken())
        assertEquals(if (inBrowser) SessionState.Unauthenticated(SessionEnd.StorageLost) else SessionState.Authenticated(1), manager.state.value)
    }

    @Test
    fun aClearThatTimesOutDoesNotStopTheSignOut() = runTest {
        val manager = manager(SlowVault(RecordingVault(StoredSession(pair("A"), SessionKind.Authenticated))).apply { slowClear = true })
        var ended: SessionEnd? = null
        manager.registerLogoutHook { ended = it }
        manager.restore()
        manager.logout()
        assertEquals(SessionEnd.Logout, ended)
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout, Erasure.Failed), manager.state.value)
        assertNull(manager.accessToken())
    }

    /** The other way round: a caller that went away is a cancellation. The sign-out its start found is finished all the same. */
    @Test
    fun aCancelledCallerIsNotAFailureOfTheVault() = runTest {
        // Signed out of, and still there: the start clears it again.
        val vault = SlowVault(RecordingVault(StoredSession(pair("A"), SessionKind.Authenticated))).apply { slowClear = true }
        val marks = mutableMapOf<String, String>()
        val store = object : DeviceOnlyStore {
            override suspend fun read(key: String): String? = marks[key]

            override suspend fun write(key: String, value: String?) {
                if (value == null) marks -= key else marks[key] = value
            }
        }
        manager(vault, store).apply { restore() }.logout()
        val manager = manager(vault, store)
        val starting = launch { manager.restore() }
        runCurrent()
        starting.cancel()
        starting.join()
        assertTrue(starting.isCancelled)
        val pending: SessionState = SessionState.Unauthenticated(null, Erasure.Pending)
        assertEquals(pending, manager.state.value, "neither a failure nor a lost storage")
        vault.slowClear = false
        manager.restore()
        assertEquals(pending, manager.state.value, "this process has started already")
        assertNull(manager.accessToken())
        assertTrue(marks.isNotEmpty(), "the pair that is left stays marked")
        val next = manager(vault, store)
        next.restore()
        assertEquals<SessionState>(SessionState.Unauthenticated(null, Erasure.Done), next.state.value, "the next process deletes it")
        assertEquals(VaultRead.Empty, vault.read())
        assertTrue(marks.isEmpty())
    }

    /** Whatever follows a cancelled start, another one or a sign-in, listens for the person's return once. */
    @Test
    fun aCancelledStartIsNotListenedToTwice() = runTest {
        for (next in listOf("start", "sign-in")) {
            var slow = true
            val stored = RecordingVault()
            val vault = object : TokenVault by stored {
                override suspend fun read(): VaultRead = if (slow) awaitCancellation() else stored.read()
            }
            val back = MutableSharedFlow<Unit>()
            val lifecycle = object : AppLifecycle {
                override val phase = MutableStateFlow(AppPhase.Foreground)
                override val returns = back
            }
            val manager = manager(vault, lifecycle = lifecycle)
            val starting = launch { manager.restore() }
            runCurrent()
            assertEquals(1, back.subscriptionCount.value, next)
            starting.cancel()
            starting.join()
            slow = false
            if (next == "start") manager.restore() else manager.adopt(pair("A"), SessionKind.Authenticated)
            runCurrent()
            assertEquals(1, back.subscriptionCount.value, next)
        }
    }
}
