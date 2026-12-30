@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.auth

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.auth.api.AuthApiClient
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.JWTStatus
import stapel.auth.api.model.JWTStatusTokens
import stapel.auth.api.model.LogoutResponse
import stapel.auth.api.model.TokenPairResponse
import stapel.auth.session.AuthTokenRefresher
import stapel.auth.session.LogoutResult
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.network.ExpectedAccount
import stapel.network.HttpTransport
import stapel.network.NetworkConfig
import stapel.network.NetworkDependencies
import stapel.network.SessionMode
import stapel.network.StapelTransport
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.runtime.DeviceOnlyStore
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.SequentialIdGenerator
import stapel.testing.testEnvironment
import stapel.testing.virtualTimeClock
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The sign-out of a cookie session, real calls and all, against a server that compares the named account with its cookies. */
class SignOutOfTheRightPersonTest {
    private class Marks : DeviceOnlyStore {
        private val kept = mutableMapOf<String, String>()

        override suspend fun read(key: String): String? = kept[key]

        override suspend fun write(key: String, value: String?) {
            if (value == null) kept -= key else kept[key] = value
        }
    }

    /** The server and the browser's cookies. */
    private class Browser : HttpTransport {
        var jar: String? = null

        /** The access cookie ran out: the server knows nobody by it. */
        var lapsed = false
        var statusAnswers = true
        var refreshes = true
        val named = mutableListOf<String?>()

        /** Runs when a status call has been answered "nobody", with how many were. */
        var afterNobody: (Int) -> Unit = {}
        private var nobody = 0

        override suspend fun send(request: WireRequest): WireOutcome {
            val path = request.url.substringBefore('?')
            val account = jar
            return when {
                path.endsWith("/token/refresh/") -> if (account == null || !refreshes) refused(401, "error.401.refresh_revoked") else {
                    lapsed = false
                    ok(WireJson.encodeToString(TokenPairResponse(refresh = "r", access = jwt(account))))
                }
                path.endsWith("/jwt/status/") -> if (statusAnswers) ok(status(account)).also { if (account == null) afterNobody(++nobody) } else refused(503, "error.503.unavailable")
                path.endsWith("/logout/") -> {
                    val name = request.header(ExpectedAccount.DEFAULT_HEADER)
                    named += name
                    if (name != null && (lapsed || name != account)) return refused(409, ExpectedAccount.DEFAULT_MISMATCH_CODE)
                    jar = null
                    ok(WireJson.encodeToString(LogoutResponse("ok")))
                }
                else -> refused(404, "error.404.not_found")
            }
        }

        private fun status(account: String?) = WireJson.encodeToString(
            if (account == null) JWTStatus(authenticated = false, message = "none")
            else JWTStatus(true, JsonObject(mapOf("id" to JsonPrimitive(account))), JWTStatusTokens(!lapsed, lapsed, if (lapsed) null else 1_900_000_000, null)),
        )

        private fun ok(json: String) = WireOutcome.Response(200, emptyList(), json.encodeToByteArray())

        private fun refused(status: Int, code: String) =
            WireOutcome.Response(status, emptyList(), """{"localizable_error":"$code","params":{}}""".encodeToByteArray())

        override fun close() {}
    }

    private class Page(scope: TestScope, browser: Browser, marks: Marks) {
        private val clock = scope.virtualTimeClock()
        private val deps = NetworkDependencies(testEnvironment(), clock, SequentialIdGenerator())
        private val config = NetworkConfig(expectedAccount = ExpectedAccount(services = mapOf("auth" to true)))
        val sessions = SessionManager(
            SessionDependencies(InMemoryTokenVault(), scope.backgroundScope, clock, signOutMarks = marks),
            AuthTokenRefresher(AuthApiClient(StapelTransport(deps, config, transport = browser))),
            SessionConfig(mode = SessionMode.HttpOnlyCookies),
        )
        val auth = StapelAuth(
            AuthApiClient(StapelTransport(deps, config, sessions.authenticator, transport = browser)), sessions,
            StapelCache(StapelCacheConfig(json = WireJson, scope = scope.backgroundScope, clock = clock)), scope.backgroundScope, clock = clock,
        )
        val account: String? get() = (sessions.state.value as? SessionState.Authenticated)?.accountId
    }

    private suspend fun TestScope.signedIn(browser: Browser, marks: Marks) = Page(this, browser, marks).also {
        it.sessions.restore()
        browser.jar = "a"
        it.auth.sessionImpl.adopt(session("a", AuthResponseStatus.LoggedIn))
        runCurrent()
        assertEquals("a", it.account)
        browser.named.clear()
    }

    /** The access cookie ran out unnoticed: the server refuses the sign-out as nobody's, which must not leave the person signed in. */
    @Test
    fun aSignOutRefusedAsNobodysIsMadeAgainAfterARefresh() = runTest {
        val browser = Browser()
        val marks = Marks()
        val page = signedIn(browser, marks)
        browser.lapsed = true
        assertEquals(LogoutResult.RevokedOnServer, page.auth.session.logout())
        runCurrent()
        // The third is the repeat for the refresh answered during the sign-out. It finds nobody, and no call goes without a name.
        assertEquals(listOf<String?>("a", "a", "a"), browser.named)
        assertNull(browser.jar)
        assertNull(page.account)
    }

    /** Signed in in another tab right after the server had said that nobody was: that repeat ends nobody's session. */
    @Test
    fun theRepeatThatFindsNobodyDoesNotEndTheNextSignIn() = runTest {
        val browser = Browser()
        val page = signedIn(browser, Marks())
        browser.lapsed = true
        browser.afterNobody = { if (it == 2) browser.jar = "b" }
        page.auth.session.logout()
        runCurrent()
        assertEquals(listOf<String?>("a", "a", "a"), browser.named)
        assertEquals("b", browser.jar)
    }

    /** Nobody can say why it was refused: signed out here, and the next load ends the session on the server. */
    @Test
    fun aRefusalNobodyCanExplainIsMadeUpForAtTheNextLoad() = runTest {
        val browser = Browser()
        val marks = Marks()
        val page = signedIn(browser, marks)
        browser.lapsed = true
        browser.statusAnswers = false
        assertEquals(LogoutResult.NotErased, page.auth.session.logout())
        assertNull(page.account)
        browser.statusAnswers = true
        val next = Page(this, browser, marks)
        next.sessions.restore()
        runCurrent()
        assertNull(next.account)
        assertNull(browser.jar, "the session is ended")
    }

    /** The refresh is refused too: the session is over, and what is left in the browser signs nobody in. */
    @Test
    fun aSignOutWhoseRefreshIsRefusedLeavesNobody() = runTest {
        val browser = Browser()
        val marks = Marks()
        val page = signedIn(browser, marks)
        browser.lapsed = true
        browser.refreshes = false
        page.auth.session.logout()
        assertNull(page.account)
        browser.refreshes = true
        val next = Page(this, browser, marks)
        next.sessions.restore()
        runCurrent()
        assertNull(next.account)
        assertNull(browser.jar, "the session is ended")
    }

    /** Somebody else signed in in another window: they stay, and the page shows them. */
    @Test
    fun aSignOutDoesNotEndTheNextPersonsSession() = runTest {
        val browser = Browser()
        val page = signedIn(browser, Marks())
        browser.jar = "b"
        assertEquals(LogoutResult.LocalOnly, page.auth.session.logout())
        assertEquals("b", browser.jar)
        assertEquals("b", page.account)
        assertEquals(listOf<String?>("a"), browser.named)
    }
}
