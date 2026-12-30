@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.network.RefreshVerdict
import stapel.network.SessionMode
import stapel.runtime.AppLifecycle
import stapel.runtime.AppPhase
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.NetworkStatus
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import stapel.testing.FakeConnectivity
import stapel.testing.virtualTimeClock
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

private fun tokens(account: String, n: Int = 1): TokenPair {
    val claims = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"user_id":"$account","exp":4000000000}""".encodeToByteArray())
    return TokenPair("h.$claims.s$n", "refresh-$account-$n")
}

/** Rule 20: several managers over what the tabs of one browser share. */
class OtherTabsTest {
    /** The origin's storage and cookies. */
    private class Browser(val mode: SessionMode) {
        var account: String? = "a"
        var record: StoredSession? = StoredSession(tokens("a"), SessionKind.Authenticated)
        var online = true
        val marks = mutableMapOf<String, String>()
        var journal: String? = null
        val writes = MutableSharedFlow<Tab>(extraBufferCapacity = 64)
        var gate: CompletableDeferred<Unit>? = null

        val store = object : DeviceOnlyStore {
            override suspend fun read(key: String): String? = marks[key]

            override suspend fun write(key: String, value: String?) {
                if (value == null) marks -= key else marks[key] = value
            }
        }
        val vault = object : TokenVault {
            override suspend fun read(): VaultRead = record?.let { VaultRead.Present(it) } ?: VaultRead.Empty

            override suspend fun write(session: StoredSession) {
                record = session
            }

            override suspend fun clear() {
                record = null
            }
        }
    }

    private class Waking : AppLifecycle {
        override val phase = MutableStateFlow(AppPhase.Foreground)
        override val returns = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

        fun returned() {
            returns.tryEmit(Unit)
        }
    }

    private class Tab(scope: TestScope, val browser: Browser, vault: TokenVault = browser.vault) {
        var asleep = false
        val lifecycle = Waking()
        val network = FakeConnectivity()
        val ends = mutableListOf<SessionEnd>()
        var asked = 0
        private val tabs = object : OtherTabs {
            override val changes: Flow<Unit> = browser.writes.filter { it !== this@Tab && !asleep }.map { }

            override fun read(): String? = browser.journal

            override fun write(text: String) {
                browser.journal = text
                browser.writes.tryEmit(this@Tab)
            }
        }
        val manager = SessionManager(
            SessionDependencies(
                vault, scope.backgroundScope, scope.virtualTimeClock(), network, lifecycle = lifecycle,
                signOutMarks = browser.store, otherTabs = tabs,
            ),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair): RefreshOutcome = RefreshOutcome.Transient("not asked")

                override suspend fun refreshCookies(): RefreshOutcome {
                    val account = browser.account
                    browser.gate?.await()
                    return when {
                        !browser.online -> RefreshOutcome.Transient("offline")
                        else -> account?.let { RefreshOutcome.Rotated(tokens(it)) } ?: RefreshOutcome.Rejected(SessionEnd.Expired)
                    }
                }

                override suspend fun cookieStatus(): CookieStatus {
                    asked++
                    val account = browser.account
                    return when {
                        !browser.online -> CookieStatus.Unknown("offline")
                        account == null -> CookieStatus.SignedOut
                        else -> CookieStatus.Live(account, SessionKind.Authenticated, accessValid = true, accessExpiresAt = null)
                    }
                }

                override suspend fun revoke(ended: TokenPair?, accountId: String?) = RevokeOutcome.NoAnswer()
            },
            SessionConfig(mode = browser.mode, cookieProbe = CookieProbe.Always),
        )

        init {
            manager.registerLogoutHook { ends += it }
        }

        val account: String? get() = (manager.state.value as? SessionState.Authenticated)?.accountId

        suspend fun signIn(name: String, n: Int = 1) {
            browser.account = name
            manager.adopt(tokens(name, n), SessionKind.Authenticated)
        }

        /** The server heard it unless the browser is offline. */
        suspend fun signOut() {
            if (browser.online) browser.account = null
            manager.logout((manager.state.value as SessionState.Authenticated).generation, revokeLater = !browser.online)
        }
    }

    private val modes = listOf(SessionMode.HttpOnlyCookies, SessionMode.BearerTokens)

    private suspend fun TestScope.tab(browser: Browser) = Tab(this, browser).also {
        it.manager.restore()
        runCurrent()
        assertEquals("a", it.account)
    }

    @Test
    fun aSignOutReachesEveryTabWithoutTheServer() = runTest {
        for (mode in modes) for (online in listOf(true, false)) {
            val case = "$mode online=$online"
            val browser = Browser(mode)
            val (here, other, third) = List(3) { tab(browser) }
            // Longer ago than a refresh that could have crossed the sign-out.
            advanceTimeBy(1.minutes)
            browser.online = online
            if (!online) listOf(here, other, third).forEach { it.network.set(NetworkStatus.Offline) }
            val asked = other.asked
            here.signOut()
            runCurrent()
            for (tab in listOf(other, third)) {
                val state = tab.manager.state.value as SessionState.Unauthenticated
                assertEquals(SessionEnd.OtherTab, state.cause, case)
                assertEquals(listOf(SessionEnd.OtherTab), tab.ends, case)
                assertFalse(tab.manager.keepsUnsent(SessionEnd.OtherTab), case)
                assertEquals(null, tab.manager.authenticator.credential(), case)
            }
            assertEquals(asked, other.asked, "$case: the server was asked")
            val text = browser.journal.orEmpty()
            // Ids and fingerprints only: no token and no account id.
            val line = Regex("[0-9a-f]+ (in|[0-9a-f]+:[0-9a-f]{8,16})")
            assertTrue(text.lines().drop(1).let { it.isNotEmpty() && it.all(line::matches) }, text)
        }
    }

    /** A sign-in made before the start settled: the start then does nothing more, and the tab is told all the same. */
    @Test
    fun aTabThatBeganWithASignInIsToldToo() = runTest {
        for (mode in modes) {
            val browser = Browser(mode)
            val here = tab(browser)
            val other = Tab(this, browser)
            other.signIn("a", n = 2)
            other.manager.restore()
            advanceTimeBy(1.minutes)
            here.signOut()
            runCurrent()
            assertEquals(listOf(SessionEnd.OtherTab), other.ends, "$mode")
        }
    }

    /** The start has read the pair, and another tab signs out before the start is done: the word is not lost. */
    @Test
    fun aSignOutElsewhereWhileTheVaultIsReadIsHeeded() = runTest {
        val browser = Browser(SessionMode.BearerTokens)
        val here = tab(browser)
        var listening = 0
        val vault = object : TokenVault by browser.vault {
            var first = true

            override suspend fun read(): VaultRead = browser.vault.read().also {
                if (first) {
                    first = false
                    listening = browser.writes.subscriptionCount.value
                    here.signOut()
                }
            }
        }
        val other = Tab(this, browser, vault)
        other.manager.restore()
        runCurrent()
        assertEquals(2, listening, "the starting tab listens before it reads")
        assertEquals(null, other.account)
        assertEquals(listOf(SessionEnd.OtherTab), other.ends)
    }

    /** Out and in again elsewhere while this tab slept: it takes the new pair, and what it had begun goes on with that. */
    @Test
    fun aRequestGoesOnWhenItsPersonSignedInAnewInAnotherTab() = runTest {
        val browser = Browser(SessionMode.BearerTokens)
        val here = tab(browser)
        val other = tab(browser)
        other.signIn("a", n = 2)
        runCurrent()
        val begun = other.manager.authenticator.credential()!!
        other.asleep = true
        here.signOut()
        here.signIn("a", n = 3)
        other.lifecycle.returned()
        runCurrent()
        assertEquals("a", other.account)
        assertEquals(RefreshVerdict.Refreshed(tokens("a", 3).accessToken), other.manager.authenticator.refresh(begun))
    }

    @Test
    fun aTabThatSleptLearnsOnWakingAlsoOfflineAndAfterLaterSignIns() = runTest {
        for (mode in modes) for (then in listOf("nothing", "b signs in", "b signs in and out")) {
            val case = "$mode, $then"
            val browser = Browser(mode)
            val (here, slept) = List(2) { tab(browser) }
            slept.asleep = true
            here.signOut()
            if (then != "nothing") here.signIn("b")
            if (then == "b signs in and out") here.signOut()
            browser.online = false
            runCurrent()
            assertEquals("a", slept.account, case)
            slept.lifecycle.returned()
            runCurrent()
            assertEquals(SessionEnd.OtherTab, slept.ends.firstOrNull(), case)
            assertTrue(slept.account != "a", case)
        }
    }

    /** Neither the word of an old sign-out nor one about somebody else ends a session. */
    @Test
    fun aNewerSessionAndAnotherAccountsAreNotEnded() = runTest {
        for (mode in modes) {
            val browser = Browser(mode)
            val here = tab(browser)
            val slept = tab(browser)
            slept.asleep = true
            here.signOut()
            // Signs in itself, before it looked at what the others did.
            slept.signIn("a", n = 2)
            slept.lifecycle.returned()
            runCurrent()
            assertEquals("a", slept.account, "$mode: newer")
            assertTrue(slept.ends.isEmpty(), "$mode: ${slept.ends}")

            // A page opened after the sign-out.
            val opened = Tab(this, browser).also { it.manager.restore() }
            runCurrent()
            opened.lifecycle.returned()
            runCurrent()
            assertEquals("a", opened.account, "$mode: opened later")
            assertTrue(opened.ends.isEmpty(), "$mode: ${opened.ends}")
        }
        // The other tab signed in as b; this one still showed a when the person signed out of it, offline.
        for (mode in modes) {
            val browser = Browser(mode)
            val (stale, other) = List(2) { tab(browser) }
            stale.asleep = true
            other.signIn("b")
            runCurrent()
            val before = other.ends.toList()
            browser.online = false
            stale.signOut()
            runCurrent()
            assertEquals("b", other.account, "$mode: another account's")
            assertEquals(before, other.ends, "$mode: another account's")
        }
        // Its own pair, in a vault the tabs do not share.
        val browser = Browser(SessionMode.BearerTokens)
        val here = tab(browser)
        val own = Tab(this, browser, vault = Browser(SessionMode.BearerTokens).vault).also { it.manager.restore() }
        runCurrent()
        here.signOut()
        runCurrent()
        assertEquals("a", own.account)
        assertTrue(own.ends.isEmpty(), "${own.ends}")
    }

    @Test
    fun aSignInElsewhereIsFollowed() = runTest {
        for (mode in modes) for (first in listOf("signed out", "signed in")) {
            val case = "$mode, $first"
            val browser = Browser(mode)
            val (here, other) = List(2) { tab(browser) }
            if (first == "signed out") here.signOut()
            runCurrent()
            here.signIn("b")
            runCurrent()
            assertEquals("b", other.account, case)
            assertEquals("b", here.account, case)
            assertEquals(listOf(if (first == "signed out") SessionEnd.OtherTab else SessionEnd.AccountChanged), other.ends, case)
            if (mode == SessionMode.BearerTokens) assertEquals("refresh-b-1", browser.record?.tokens?.refreshToken, case)
        }
    }

    /** The start asked the server just before the sign-out: its late "signed in" does not stand. */
    @Test
    fun aStartThatWasAskingMeanwhileEndsToo() = runTest {
        val browser = Browser(SessionMode.HttpOnlyCookies)
        val here = tab(browser)
        val starting = Tab(this, browser)
        val gate = CompletableDeferred<Unit>().also { browser.gate = it }
        backgroundScope.launch { starting.manager.restore() }
        runCurrent()
        here.signOut()
        gate.complete(Unit)
        runCurrent()
        advanceTimeBy(1.minutes)
        assertEquals(null, starting.account)
    }

    /** A bearer session's sockets are told of its end; a cookie session's were already. */
    @Test
    fun whatStaysOpenIsToldThatTheAccountLeft() = runTest {
        for (mode in modes) {
            val browser = Browser(mode)
            val (here, other) = List(2) { tab(browser) }
            var told = 0
            backgroundScope.launch { other.manager.authenticator.identityChanges.collect { told++ } }
            runCurrent()
            here.signOut()
            runCurrent()
            assertEquals(1, told, "$mode")
        }
    }
}
