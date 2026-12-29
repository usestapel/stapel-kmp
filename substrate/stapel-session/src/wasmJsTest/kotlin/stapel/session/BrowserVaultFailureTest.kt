@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.network.RefreshVerdict
import stapel.network.SessionMode
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@JsFun("() => { throw new DOMException('denied', 'SecurityError'); }")
private external fun securityError()

@JsFun("() => { localStorage.setItem('stapel.test.big', 'x'.repeat(20 * 1024 * 1024)); }")
private external fun overfillStorage()

@JsFun("() => localStorage.removeItem('stapel.test.big')")
private external fun cleanStorage()

/** A host's vault over browser storage fails with a JavaScript error, which is no [Exception] in Kotlin. */
class BrowserVaultFailureTest {
    private class JsVault(stored: TokenPair? = null) : TokenVault {
        val kept = RecordingVault(stored?.let { StoredSession(it, SessionKind.Authenticated) })
        var refuseRead = false
        var refuseWrite = false
        var refuseClear = false

        override suspend fun read(): VaultRead {
            if (refuseRead) securityError()
            return kept.read()
        }

        override suspend fun write(session: StoredSession) {
            if (refuseWrite) overfillStorage()
            kept.write(session)
        }

        override suspend fun clear() {
            if (refuseClear) securityError()
            kept.clear()
        }
    }

    private class Page(scope: TestScope, val vault: JsVault) {
        val told = mutableListOf<String>()
        var next = 2
        val refresher = ScriptedRefresher { RefreshOutcome.Rotated(TokenPair("access-${next}", "refresh-${next++}")) }
        val manager = SessionManager(SessionDependencies(vault, scope.backgroundScope, FakeClock()), refresher, Bearer)

        init {
            manager.registerLogoutHook { told += "$it ${if (manager.keepsUnsent(it)) "keeps" else "deletes"}" }
        }
    }

    @AfterTest
    fun clean() = cleanStorage()

    private suspend fun Page.assertRefused(left: Erasure = Erasure.Done) {
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.StorageLost, left), manager.state.value)
        assertNull(manager.accessToken())
        assertNull(manager.currentTokens())
    }

    /** What the rest of this class stands on. */
    @Test
    fun aJavaScriptErrorIsNoException() {
        for (call in listOf(::overfillStorage, ::securityError)) {
            val e = runCatching { call() }.exceptionOrNull()
            assertEquals("JsException, an Exception: false", "${e?.let { it::class.simpleName }}, an Exception: ${e is Exception}", "$e")
        }
    }

    @Test
    fun aSignInOverNobodyFails() = runTest {
        val page = Page(this, JsVault().apply { refuseWrite = true })
        page.manager.restore()
        page.manager.adopt(named("b"), SessionKind.Authenticated)
        page.assertRefused()
        assertTrue(page.told.isEmpty())
    }

    @Test
    fun aSignInOverAnotherAccountLeavesNeither() = runTest {
        val page = Page(this, JsVault(named("a")).apply { refuseWrite = true })
        page.manager.restore()
        page.manager.adopt(named("b"), SessionKind.Authenticated)
        page.assertRefused()
        assertNull(page.vault.kept.record)
        assertEquals(listOf("AccountChanged keeps"), page.told)
    }

    @Test
    fun aRefreshedPairGoesOnInMemory() = runTest {
        val page = Page(this, JsVault(named("a")))
        page.manager.restore()
        page.vault.refuseWrite = true
        assertEquals("access-2", assertIs<RefreshVerdict.Refreshed>(page.manager.refresh()).accessToken)
        assertEquals("access-3", assertIs<RefreshVerdict.Refreshed>(page.manager.refresh()).accessToken)
        assertEquals(listOf("refresh-a", "refresh-2"), page.refresher.seen.map { it.refreshToken }, "a superseded token is not sent again")
    }

    @Test
    fun aStoreThatCannotBeReadIsALostSession() = runTest {
        val page = Page(this, JsVault(named("a")).apply { refuseRead = true; refuseClear = true })
        page.manager.restore()
        page.assertRefused(Erasure.Unknown)
    }

    @Test
    fun aStoreThatCannotBeClearedDoesNotStopTheSignOut() = runTest {
        val page = Page(this, JsVault(named("a")).apply { refuseClear = true })
        page.manager.restore()
        page.manager.logout()
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout, Erasure.Failed), page.manager.state.value)
        assertEquals(listOf("Logout deletes"), page.told)
    }

    /** The page's own mark store, and a vault that throws from JavaScript. */
    @Test
    fun aClearThatThrowsFromJavaScriptDoesNotBringThePersonBack() = runTest {
        val marks = platformSignOutMarks(PlatformContext(), defaultDispatchers(), "stapel.test.marks")
        val vault = JsVault(named("a")).apply { refuseClear = true }
        fun load() = SessionManager(SessionDependencies(vault, backgroundScope, FakeClock(), signOutMarks = marks), ScriptedRefresher { error("not asked") }, Bearer)
        val page = load()
        page.restore()
        page.logout()
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout, Erasure.Pending), page.state.value)
        val reloaded = load()
        reloaded.restore()
        assertEquals<SessionState>(SessionState.Unauthenticated(null, Erasure.Pending), reloaded.state.value)
        reloaded.adopt(named("b"), SessionKind.Authenticated)
        val next = load()
        next.restore()
        assertEquals("b", assertIs<SessionState.Authenticated>(next.state.value).accountId)
        assertNull(marks.read("signed-out"))
    }

    /** A full storage takes no mark either; the outcome says so. */
    @Test
    fun aMarkStoreThatThrowsFromJavaScriptIsSaid() = runTest {
        val full = object : DeviceOnlyStore {
            override suspend fun read(key: String): String? = null

            override suspend fun write(key: String, value: String?) = overfillStorage()
        }
        val vault = JsVault(named("a")).apply { refuseClear = true }
        val page = SessionManager(SessionDependencies(vault, backgroundScope, FakeClock(), signOutMarks = full), ScriptedRefresher { error("not asked") }, Bearer)
        page.restore()
        page.logout()
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout, Erasure.Failed), page.state.value)
    }

    /** Cookie mode: what an earlier build left lies in the same storage. */
    @Test
    fun aLegacyStoreThatFailsDoesNotStopACookieStart() = runTest {
        for (unreadable in listOf(true, false)) {
            val legacy = JsVault(named("a")).apply { refuseRead = unreadable; refuseClear = true }
            val manager = SessionManager(
                SessionDependencies(RecordingVault(), backgroundScope, FakeClock(), legacyVault = legacy),
                object : TokenRefresher {
                    override suspend fun refresh(current: TokenPair) = RefreshOutcome.Rejected(SessionEnd.Expired)

                    override suspend fun cookieStatus() = CookieStatus.SignedOut
                },
                SessionConfig(mode = SessionMode.HttpOnlyCookies),
            )
            manager.restore()
            assertIs<SessionState.Unauthenticated>(manager.state.value, "unreadable=$unreadable")
        }
    }

    /** Nobody signed out, and the account can come back; a guest cannot, unless it has just become a member. */
    @Test
    fun aRefusedSignInAsTheSameAccountKeepsWhatAMemberHadNotSent() = runTest {
        val cases = listOf(
            Triple(SessionKind.Authenticated, SessionKind.Authenticated, "StorageLost keeps"),
            Triple(SessionKind.Anonymous, SessionKind.Authenticated, "StorageLost keeps"),
            Triple(SessionKind.Anonymous, SessionKind.Anonymous, "StorageLost deletes"),
        )
        for ((before, signIn, told) in cases) {
            val page = Page(this, JsVault())
            page.manager.restore()
            page.manager.adopt(named("a"), before)
            page.vault.refuseWrite = true
            page.manager.adopt(named("a"), signIn)
            page.assertRefused()
            assertEquals(listOf(told), page.told, "$before, then $signIn")
        }
    }
}
