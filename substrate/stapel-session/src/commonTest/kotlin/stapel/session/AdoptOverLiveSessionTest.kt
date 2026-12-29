@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.network.RefreshVerdict
import stapel.session.vault.StoredSession
import stapel.testing.virtualTimeClock
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Rule 16: a sign-in made over a live session of another account. */
class AdoptOverLiveSessionTest {
    private class Harness(scope: TestScope, stored: TokenPair? = tokens("a")) {
        val vault = RecordingVault(stored?.let { StoredSession(it, SessionKind.Authenticated) })
        val refresher = ScriptedRefresher { RefreshOutcome.Transient("not scripted") }
        val manager = SessionManager(SessionDependencies(vault, scope.backgroundScope, scope.virtualTimeClock()), refresher, Bearer)
        val journal = mutableListOf<String>()
        val states = mutableListOf<SessionState>()
        val events = mutableListOf<SessionEvent>()

        init {
            manager.registerLogoutHook { journal += "end $it as ${account()}, stored ${vault.record?.tokens?.refreshToken}" }
            manager.registerStartHook { journal += "start $it as ${account()}" }
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { manager.state.toList(states) }
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { manager.events.toList(events) }
        }

        fun account(): String? = when (val s = manager.state.value) {
            is SessionState.Authenticated -> s.accountId
            is SessionState.Anonymous -> s.accountId
            else -> null
        }

        suspend fun signIn(account: String?, kind: SessionKind = SessionKind.Authenticated) = manager.adopt(tokens(account), kind)
    }

    private suspend fun TestScope.live() = Harness(this).also { it.manager.restore() }

    @Test
    fun theFormerAccountEndsOnceAndTheNextIsNamedAfterItsHooks() = runTest {
        val h = live()
        h.signIn("b")
        assertEquals(listOf("end AccountChanged as a, stored r-b", "start b as a"), h.journal)
        assertEquals(
            listOf(SessionState.Initializing, SessionState.Authenticated(1, "a"), SessionState.Authenticated(2, "b")), h.states,
            "a signed-out state in between sends the app to its sign-in screen",
        )
        assertEquals<List<SessionEvent>>(listOf(SessionEvent.AccountSwitched("a", "b", signedInHere = true)), h.events)
        assertEquals("r-b", h.vault.record?.tokens?.refreshToken)
        assertEquals(tokens("b").accessToken, h.manager.accessToken())
    }

    @Test
    fun theSameAccountAgainEndsNothing() = runTest {
        val h = live()
        h.signIn("a")
        h.signIn("A")
        assertEquals(emptyList(), h.journal)
        assertEquals(SessionState.Authenticated(3, "A"), h.manager.state.value)
        assertEquals("r-A", h.vault.record?.tokens?.refreshToken)
        assertTrue(h.events.isEmpty())

        h.signIn("b")
        h.signIn("b")
        assertEquals(1, h.journal.count { it.startsWith("end") }, "${h.journal}")
        assertEquals(1, h.events.size)
    }

    /** Whether a pair that names nobody is another account's, nobody can say. */
    @Test
    fun aPairThatNamesNoAccountEndsNothingAndIsAnnounced() = runTest {
        val h = live()
        h.signIn(null)
        assertEquals(listOf("start null as a"), h.journal)
        assertEquals(SessionState.Authenticated(2, null), h.manager.state.value)
    }

    @Test
    fun aGuestThatBecomesAMemberIsAnAccountChangeToo() = runTest {
        val h = Harness(this, stored = null)
        h.manager.restore()
        h.signIn("g", SessionKind.Anonymous)
        h.signIn("b")
        assertEquals(listOf("start g as null", "end AccountChanged as g, stored r-b", "start b as g"), h.journal)
    }

    /** While the hooks run nobody is signed in: nothing goes out as either account, and no refresh brings the former one back. */
    @Test
    fun betweenTheTwoNothingHasACredential() = runTest {
        val h = live()
        h.refresher.gate = CompletableDeferred()
        h.refresher.answer = { RefreshOutcome.Rotated(tokens("a")) }
        val rotation = async { h.manager.refresh(null) }
        runCurrent()
        val hook = CompletableDeferred<Unit>()
        h.manager.registerLogoutHook { hook.await() }
        val adopting = async { h.signIn("b") }
        runCurrent()
        assertNull(h.manager.accessToken())
        assertEquals("a", h.account(), "b is named before a's data is gone")
        h.refresher.gate!!.complete(Unit)
        assertEquals<RefreshVerdict>(RefreshVerdict.SessionEnded, rotation.await())
        hook.complete(Unit)
        adopting.await()
        assertEquals("b", h.account())
        assertEquals("r-b", h.vault.record?.tokens?.refreshToken, "a's rotation came back over b")
    }

    @Test
    fun aHookThatHangsDelaysTheSignInByTheBudgetAtMost() = runTest {
        val h = live()
        h.manager.registerLogoutHook { awaitCancellation() }
        h.manager.registerStartHook { awaitCancellation() }
        h.manager.registerStartHook { error("broken") }
        val before = testScheduler.currentTime
        h.signIn("b")
        assertEquals("b", h.account())
        assertTrue(testScheduler.currentTime - before <= 2 * SessionConfig().logoutHookTimeout.inWholeMilliseconds)
    }

    /** The sign-in screen goes away with the account it was opened over, and takes the caller with it. */
    @Test
    fun aCallerThatIsCancelledDoesNotLeaveTheAppBetweenTwoAccounts() = runTest {
        val h = live()
        val hook = CompletableDeferred<Unit>()
        h.manager.registerLogoutHook { hook.await() }
        val adopting = launch { h.signIn("b") }
        runCurrent()
        adopting.cancel()
        hook.complete(Unit)
        advanceUntilIdle()
        assertEquals("b", h.account())
        assertEquals(tokens("b").accessToken, h.manager.accessToken())
    }

    /** The process ends in the hooks: the next one is b, whose first state sets a's unsent entries aside. */
    @Test
    fun aProcessThatEndsInTheHooksStartsAsTheNewAccount() = runTest {
        val h = live()
        h.manager.registerLogoutHook { awaitCancellation() }
        backgroundScope.launch { h.signIn("b") }
        runCurrent()
        assertFalse("clear" in h.vault.log, "a start here finds nobody and deletes what a had not sent: ${h.vault.log}")
        val next = SessionManager(SessionDependencies(RecordingVault(h.vault.record), backgroundScope, virtualTimeClock()), h.refresher, Bearer)
        next.restore()
        assertEquals("b", (next.state.value as SessionState.Authenticated).accountId)
    }

    @Test
    fun aVaultThatRefusesTheNewPairDoesNotKeepTheFormerOne() = runTest {
        val h = live()
        h.vault.refuseWriteOf = tokens("b").accessToken
        h.signIn("b")
        assertNull(h.vault.record, "the next start is a again, over what b did")
        // In a browser the sign-in fails for it (rule 17, BrowserBearerTest); elsewhere it goes on in memory.
        assertEquals(if (inBrowser) null else "b", h.account())
    }

    @Test
    fun twoSignInsAtOnceTakeTurns() = runTest {
        val h = live()
        val hook = CompletableDeferred<Unit>()
        h.manager.registerStartHook { if (it == "b") hook.await() }
        val b = async { h.signIn("b") }
        runCurrent()
        val c = async { h.signIn("c") }
        runCurrent()
        hook.complete(Unit)
        b.await()
        c.await()
        assertEquals("c", h.account(), "the one asked for last")
        assertEquals<List<SessionEvent>>(listOf(SessionEvent.AccountSwitched("a", "b", true), SessionEvent.AccountSwitched("b", "c", true)), h.events)
        assertEquals("r-c", h.vault.record?.tokens?.refreshToken)
    }

    /** A sign-in made while the start still reads the vault is made over the session the start finds. */
    @Test
    fun aSignInDuringTheStartEndsTheStoredSession() = runTest {
        val h = Harness(this)
        backgroundScope.launch { h.manager.restore() }
        h.vault.readGate = CompletableDeferred()
        runCurrent()
        val adopting = async { h.signIn("b") }
        runCurrent()
        h.vault.readGate!!.complete(Unit)
        adopting.await()
        assertEquals("b", h.account())
        assertEquals(1, h.journal.count { it.startsWith("end") }, "${h.journal}")
    }
}

private fun tokens(account: String?): TokenPair {
    val claims = "{${account?.let { "\"user_id\":\"$it\"," }.orEmpty()}\"exp\":4102444800}"
    return TokenPair("h.${Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(claims.encodeToByteArray())}.s", "r-$account")
}
