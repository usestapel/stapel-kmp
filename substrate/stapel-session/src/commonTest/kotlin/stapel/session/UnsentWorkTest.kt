@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.network.SessionMode
import stapel.testing.virtualTimeClock
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which end keeps what the account had not sent, and how the person's own sign-out always deletes it. */
class UnsentWorkTest {
    private class Harness(scope: TestScope, mode: SessionMode = SessionMode.BearerTokens) {
        val manager = SessionManager(
            SessionDependencies(RecordingVault(), scope.backgroundScope, scope.virtualTimeClock()),
            ScriptedRefresher { RefreshOutcome.Rejected(SessionEnd.Expired) },
            SessionConfig(mode = mode),
        )

        /** What a hook that deletes unsent work was told. */
        val told = mutableListOf<String>()
        var slow: CompletableDeferred<Unit>? = null

        init {
            manager.registerLogoutHook(object : LogoutHook {
                override suspend fun onSessionEnd(cause: SessionEnd) {
                    told += "$cause ${if (manager.keepsUnsent(cause)) "keeps" else "deletes"}"
                    slow?.await()
                }

                override suspend fun onUnsentDiscarded(accountId: String) {
                    told += "discard $accountId"
                }
            })
        }

        suspend fun signIn(account: String, kind: SessionKind = SessionKind.Authenticated): Long {
            manager.adopt(tokensOf(account), kind)
            return when (val s = manager.state.value) {
                is SessionState.Authenticated -> s.generation
                is SessionState.Anonymous -> s.generation
                else -> error("$s")
            }
        }
    }

    private suspend fun TestScope.harness(mode: SessionMode = SessionMode.BearerTokens) = Harness(this, mode).also { it.manager.restore() }

    @Test
    fun onlyAMembersExpiryAndAnotherAccountKeep() = runTest {
        val member = harness()
        for (cause in SessionEnd.entries) {
            member.signIn("a")
            member.manager.sessionLost(cause)
        }
        // In a browser StorageLost is a sign-in the vault refused (rule 17, BrowserVaultFailureTest).
        val keep = setOfNotNull(SessionEnd.Expired, SessionEnd.AccountChanged, SessionEnd.StorageLost.takeIf { inBrowser })
        assertEquals(SessionEnd.entries.map { "$it ${if (it in keep) "keeps" else "deletes"}" }, member.told)

        val guest = harness()
        guest.signIn("g", SessionKind.Anonymous)
        guest.manager.sessionLost(SessionEnd.Expired)
        assertEquals(listOf("Expired deletes"), guest.told, "a guest never comes back")
    }

    /** A manager written by hand says nothing about its sessions: an expiry may be anything, so it deletes. */
    @Test
    fun aManagerThatDoesNotSayDeletesOnExpiry() = runTest {
        val library = harness().manager
        val own = object : SessionManager by library {
            override fun keepsUnsent(cause: SessionEnd): Boolean = super<SessionManager>.keepsUnsent(cause)
        }
        assertEquals(listOf(SessionEnd.AccountChanged), SessionEnd.entries.filter { own.keepsUnsent(it) })
    }

    @Test
    fun aRefusedRefreshDuringASignOutEndsItAsOne() = runTest {
        val h = harness()
        val session = h.signIn("a")
        h.manager.signingOut(session) { h.manager.refresh() }
        assertEquals(listOf("Logout deletes"), h.told)
        assertEquals(SessionState.Unauthenticated(SessionEnd.Logout), h.manager.state.value)
    }

    @Test
    fun anotherAccountThatTakesOverDuringASignOutKeepsNothingOfTheFormer() = runTest {
        val h = harness()
        val session = h.signIn("a")
        h.manager.signingOut(session) { h.signIn("b") }
        assertEquals(listOf("AccountChanged deletes"), h.told)
        h.manager.sessionLost(SessionEnd.Expired)
        assertEquals("Expired keeps", h.told.last(), "b did not sign out")
    }

    /** Also while the teardown of the expiry is still running when the person says yes. */
    @Test
    fun whatAnExpiryKeptIsGivenUpByTheSignOutThatFollows() = runTest {
        for (running in listOf(false, true)) {
            val h = harness()
            val session = h.signIn("a")
            if (running) h.slow = CompletableDeferred()
            backgroundScope.launch { h.manager.sessionLost(SessionEnd.Expired) }
            runCurrent()
            val leaving = async { h.manager.signingOut(session) {} }
            runCurrent()
            h.slow?.complete(Unit)
            leaving.await()
            assertEquals(listOf("Expired keeps", "discard a"), h.told, "running=$running")
            h.manager.signingOut(session) {}
            h.manager.logout(session)
            assertEquals(2, h.told.size, "given up twice")
        }
        val h = harness()
        val session = h.signIn("a")
        h.manager.sessionLost(SessionEnd.Expired)
        h.manager.logout(session)
        assertEquals("discard a", h.told.last(), "a sign-out of that session by its number")
    }

    /** a is back, and what it had not sent is its own again: a yes about its former session is not about this one. */
    @Test
    fun anAccountThatIsBackLosesNothing() = runTest {
        val h = harness()
        val session = h.signIn("a")
        h.manager.sessionLost(SessionEnd.Expired)
        h.signIn("a")
        h.manager.signingOut(session) {}
        assertEquals(listOf("Expired keeps"), h.told)
    }

    @Test
    fun aSignOutThatEndedNothingLeavesTheSessionAsItWas() = runTest {
        val h = harness()
        val session = h.signIn("a")
        h.manager.signingOut(session) {}
        h.manager.sessionLost(SessionEnd.Expired)
        assertEquals(listOf("Expired keeps"), h.told)
    }
}

private fun tokensOf(account: String): TokenPair {
    val claims = "{\"user_id\":\"$account\",\"exp\":4102444800}"
    return TokenPair("h.${Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(claims.encodeToByteArray())}.s", "r-$account")
}
