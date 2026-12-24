package stapel.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.koin.core.Koin
import org.koin.dsl.module
import stapel.app.di.StapelApp
import stapel.app.di.StapelAppBuilder
import stapel.app.di.stapelApp
import stapel.auth.StapelAuth
import stapel.auth.api.AuthApi
import stapel.auth.session.AuthState
import stapel.auth.session.LogoutResult
import stapel.auth.ui.di.AuthBrick
import stapel.cdn.api.CdnApi
import stapel.cdn.di.cdnModule
import stapel.chat.api.ChatApi
import stapel.chat.ui.di.ChatBrick
import stapel.navigation.NavAuthState
import stapel.network.CSRF_HEADER
import stapel.network.CSRF_HEADER_VALUE
import stapel.network.HttpTransport
import stapel.network.SessionMode
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.network.cookieScopedTransport
import stapel.network.di.apiOrigins
import stapel.notifications.api.NotificationsApi
import stapel.notifications.push.di.notificationsPushModule
import stapel.profiles.api.ProfilesApi
import stapel.profiles.ui.di.ProfilesBrick
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.transportFailureOrNull
import stapel.runtime.PlatformContext
import stapel.session.CookieProbe
import stapel.session.SessionConfig
import stapel.session.SessionEnd
import stapel.session.SessionHint
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import stapel.testing.testEnvironment
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * [AssembledSessionTest]'s guarantees in [SessionMode.HttpOnlyCookies], the web's session mode, on the JVM: the
 * same assembled graph, the real pipeline, session manager and auth refresher. The wire is a [Browser]: a
 * cookie jar for the API origin in front of a [Server] that authenticates by httpOnly cookies only (a bearer
 * header is a test failure), rotates them on a bodiless `POST /token/refresh/` and clears them on logout. The vault is one
 * that fails the test when touched: no token is ever kept.
 */
class AssembledCookieSessionTest {
    private class BrickCase(val path: String, val ok: String, val call: suspend (Koin) -> StapelResult<*, *>)

    private val cases: Map<String, BrickCase> = mapOf(
        "auth" to BrickCase("/auth/api/v1/sessions/", "[]") { it.get<AuthApi>().listSessions() },
        "cdn" to BrickCase("/cdn/api/v1/file/exists/", """{"exists":false,"file":null,"type":null}""") { it.get<CdnApi>().checkFileExistsGet("0".repeat(64)) },
        "chat" to BrickCase("/chat/api/v1/conversations", """{"items":[],"has_next":false,"has_prev":false,"count":0}""") { it.get<ChatApi>().listConversations() },
        "notifications" to BrickCase("/notifications/api/v1/devices/", "[]") { it.get<NotificationsApi>().listDeviceTokens() },
        "profiles" to BrickCase("/profiles/api/v1/me/blocked", "[]") { it.get<ProfilesApi>().getMyBlocked() },
    )

    private enum class RefreshMode { Rotate, NetworkDown, Revoked }

    private data class Seen(val path: String, val access: String?, val status: Int?)

    private class NoVault : TokenVault {
        override suspend fun read(): VaultRead = fail("a cookie session never reads the vault")

        override suspend fun write(session: StoredSession) = fail("a cookie session never writes a token")

        override suspend fun clear() = Unit
    }

    /** The backend: authenticates by the `stapel_jwt` cookie; [valid] is the one access cookie it accepts. */
    private inner class Server {
        private val lock = Any()
        var mode = RefreshMode.Rotate
        var valid: String? = null
        var generation = 1
        var refreshes = 0
        val seen = mutableListOf<Seen>()
        val hold = mutableMapOf<String, Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>()
        var logoutCsrf: String? = null

        /** Whether `GET /jwt/status/` answers; the tests of the hinted start leave it unmounted. */
        var statusServed = false
        var statuses = 0

        suspend fun answer(request: WireRequest, cookies: Map<String, String>): Pair<WireOutcome, List<String>> {
            assertNull(request.header("Authorization"), "a cookie session sends no bearer: ${request.url}")
            val path = "/" + request.url.substringAfter("://").substringAfter('/').substringBefore('?')
            when (path) {
                "/auth/api/v1/token/refresh/" -> return refresh(request, cookies)
                "/auth/api/v1/jwt/status/" -> if (statusServed) {
                    statuses++
                    val live = cookies["stapel_jwt"] != null || cookies["stapel_refresh_jwt"] != null
                    return ok(
                        if (live) {
                            """{"authenticated":true,"profile":{"id":"u1","email":null,"display_name":"u"},"tokens":""" +
                                """{"access_token_valid":true,"refresh_token_valid":true,"access_token_exp":1900000000,"refresh_token_exp":1900000000}}"""
                        } else {
                            """{"authenticated":false,"message":"No tokens found"}"""
                        },
                    ) to emptyList()
                }
                "/auth/api/v1/logout/" -> {
                    logoutCsrf = request.header(CSRF_HEADER)
                    return ok("""{"message":"ok"}""") to listOf("stapel_jwt=; Max-Age=0; HttpOnly", "stapel_refresh_jwt=; Max-Age=0; HttpOnly")
                }
                "/auth/api/v1/anonymous/" -> {
                    val (access, refresh) = synchronized(lock) {
                        generation++
                        valid = "access-$generation"
                        "access-$generation" to "refresh-$generation"
                    }
                    return WireOutcome.Response(201, JSON, authResponse(access, refresh, guest = true).encodeToByteArray()) to
                        listOf("stapel_jwt=$access; HttpOnly", "stapel_refresh_jwt=$refresh; HttpOnly")
                }
                "/auth/api/v1/me/" -> return (if (cookies["stapel_jwt"] == synchronized(lock) { valid }) ok(user(guest = true)) else envelope(401, "error.401.token_not_valid")) to emptyList()
            }
            val gate = synchronized(lock) { hold.remove(path) }
            if (gate != null) {
                gate.first.complete(Unit)
                gate.second.await()
            }
            val access = cookies["stapel_jwt"]
            val case = cases.values.firstOrNull { it.path == path }
            val outcome = when {
                case == null -> envelope(404, "error.404.not_found")
                access == null || access != synchronized(lock) { valid } -> envelope(401, "error.401.token_not_valid")
                else -> ok(case.ok)
            }
            synchronized(lock) { seen += Seen(path, access, outcome.status) }
            return outcome to emptyList()
        }

        private fun refresh(request: WireRequest, cookies: Map<String, String>): Pair<WireOutcome, List<String>> {
            synchronized(lock) { refreshes++ }
            assertEquals("POST", request.method)
            assertEquals(CSRF_HEADER_VALUE, request.header(CSRF_HEADER), "a cookie-authenticated mutation carries the CSRF header")
            assertTrue((request.body as? stapel.network.WireBody.Bytes)?.text().orEmpty().let { "refresh\"" !in it }, "no token in the body")
            if (cookies["stapel_refresh_jwt"] == null) return envelope(401, "error.401.refresh_not_provided") to emptyList()
            return when (mode) {
                RefreshMode.NetworkDown -> WireOutcome.Failure(TransportFailure.ConnectionFailed("test: network down"), requestSent = true) to emptyList()
                RefreshMode.Revoked -> envelope(401, "error.401.refresh_revoked") to emptyList()
                RefreshMode.Rotate -> synchronized(lock) {
                    generation++
                    valid = "access-$generation"
                    ok("""{"access":"${jwt(generation)}","refresh":"refresh-$generation"}""") to
                        listOf("stapel_jwt=access-$generation; HttpOnly", "stapel_refresh_jwt=refresh-$generation; HttpOnly")
                }
            }
        }

        fun seenOn(path: String): List<Seen> = synchronized(lock) { seen.filter { it.path == path } }
    }

    /** The browser's part: a cookie jar for the API origin, `Set-Cookie` stored, `Max-Age=0` deletes. */
    private class Browser(private val server: AssembledCookieSessionTest.Server) : HttpTransport {
        val jar = mutableMapOf<String, String>()

        override suspend fun send(request: WireRequest): WireOutcome {
            val cookies = synchronized(jar) { jar.toMap() }
            val (outcome, setCookies) = server.answer(request, cookies)
            synchronized(jar) {
                for (line in setCookies) {
                    val (name, value) = line.substringBefore(';').split('=', limit = 2)
                    if ("Max-Age=0" in line) jar.remove(name) else jar[name] = value
                }
            }
            return outcome
        }

        override fun close() {}
    }

    private fun ok(body: String) = WireOutcome.Response(200, JSON, body.encodeToByteArray())

    private fun envelope(status: Int, code: String) =
        WireOutcome.Response(status, JSON, """{"localizable_error":"$code","error":"test","error_language":"en","params":{}}""".encodeToByteArray())

    private fun jwt(generation: Int, guest: Boolean = false): String {
        val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
            .encode("""{"user_id":"u1","is_anonymous":$guest,"iat":1800000000,"exp":4000000000,"n":$generation}""".encodeToByteArray())
        return "eyJhbGciOiJIUzI1NiJ9.$payload.sig"
    }

    private fun user(guest: Boolean) =
        """{"id":"u1","username":"u1","auth_type":"anonymous","is_email_verified":false,"is_phone_verified":false,"is_anonymous":$guest,""" +
            """"is_staff":false,"is_superuser":false,"oauth_provider":null,"created_at":"2026-06-19T12:00:00Z","last_login":null,"contacts_to_confirm":[]}"""

    private fun authResponse(access: String, refresh: String, guest: Boolean) =
        """{"status":"LOGGED_IN","tokens":{"access":"${jwt(0, guest)}","refresh":"$refresh"},"user":${user(guest)}}"""

    private fun app(server: Server, browser: Browser, hinted: Boolean = false, configure: StapelAppBuilder.() -> Unit = {}): StapelApp =
        stapelApp(PlatformContext()) {
            environment(testEnvironment())
            bricks(AuthBrick(), ProfilesBrick(), ChatBrick())
            modules(cdnModule(), notificationsPushModule())
            session(SessionConfig(mode = SessionMode.HttpOnlyCookies, cookieProbe = CookieProbe.WhenHinted))
            overrides(module {
                single<HttpTransport> {
                    cookieScopedTransport(apiOrigins(testEnvironment()), browser, object : HttpTransport {
                        override suspend fun send(request: WireRequest): WireOutcome = fail("only the API origin is called: ${request.url}")

                        override fun close() {}
                    })
                }
                single<TokenVault> { NoVault() }
                single<SessionHint> { SessionHint { hinted } }
            })
            global(false)
            configure()
        }

    /** A sign-in answered earlier: the jar holds an access cookie the server no longer accepts. */
    private suspend fun StapelApp.signedInWithExpiredAccess(browser: Browser) {
        browser.jar["stapel_jwt"] = "access-1"
        browser.jar["stapel_refresh_jwt"] = "refresh-1"
        val sessions = koin.get<SessionManager>()
        sessions.restore()
        sessions.adopt(TokenPair(jwt(1), "refresh-1"), SessionKind.Authenticated)
    }

    private fun <T> test(block: suspend CoroutineScope.() -> T): T = runBlocking { withTimeout(30.seconds) { block() } }

    @Test
    fun theModeIsTheGraphsAndNoTokenIsKept() = test {
        val server = Server()
        val browser = Browser(server)
        app(server, browser).use { app ->
            assertEquals(SessionMode.HttpOnlyCookies, app.koin.get<SessionMode>())
            app.signedInWithExpiredAccess(browser)
            assertNull(app.koin.get<SessionManager>().currentTokens())
            assertNull(app.koin.get<SessionManager>().accessToken())
        }
    }

    @Test
    fun eachBrickRefreshesOnceOnA401AndRetriesWithTheRotatedCookie() = test {
        for ((brick, case) in cases) {
            val server = Server()
            val browser = Browser(server)
            app(server, browser).use { app ->
                app.signedInWithExpiredAccess(browser)
                val result = case.call(app.koin)
                assertIs<StapelResult.Ok<*>>(result, "$brick: $result")
                assertEquals(listOf(Seen(case.path, "access-1", 401), Seen(case.path, "access-2", 200)), server.seenOn(case.path), brick)
                assertEquals(1, server.refreshes, "$brick: one refresh")
                assertIs<SessionState.Authenticated>(app.koin.get<SessionManager>().state.value, brick)
            }
        }
    }

    @Test
    fun fiveConcurrent401sShareOneRefresh() = test {
        val server = Server()
        val browser = Browser(server)
        app(server, browser).use { app ->
            app.signedInWithExpiredAccess(browser)
            val results = cases.values.map { case -> async { case.call(app.koin) } }.awaitAll()
            results.forEach { assertIs<StapelResult.Ok<*>>(it, "$it") }
            assertEquals(1, server.refreshes)
        }
    }

    @Test
    fun aLate401ForTheOldCookieRetriesWithoutASecondRefresh() = test {
        val server = Server()
        val browser = Browser(server)
        val chat = cases.getValue("chat")
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        server.hold[chat.path] = arrived to release
        app(server, browser).use { app ->
            app.signedInWithExpiredAccess(browser)
            val slow = async { chat.call(app.koin) }
            arrived.await()
            assertIs<StapelResult.Ok<*>>(cases.getValue("profiles").call(app.koin))
            assertEquals(1, server.refreshes)
            release.complete(Unit)
            assertIs<StapelResult.Ok<*>>(slow.await())
            assertEquals(1, server.refreshes, "the late 401 named the old rotation: no second refresh")
        }
    }

    @Test
    fun aRefreshWithoutAnAnswerKeepsTheSession(): Unit = test {
        val server = Server().apply { mode = RefreshMode.NetworkDown }
        val browser = Browser(server)
        app(server, browser).use { app ->
            app.signedInWithExpiredAccess(browser)
            val result = cases.getValue("profiles").call(app.koin)
            assertIs<TransportFailure.ConnectionFailed>((result as StapelResult.Err).error.transportFailureOrNull())
            assertIs<SessionState.Authenticated>(app.koin.get<SessionManager>().state.value)
        }
    }

    @Test
    fun aRejectedRefreshEndsTheSessionAndNavigationGoesToSignIn(): Unit = test {
        val server = Server().apply { mode = RefreshMode.Revoked }
        val browser = Browser(server)
        app(server, browser).use { app ->
            app.signedInWithExpiredAccess(browser)
            app.navAuth.authState().first { it == NavAuthState.Member }
            val result = cases.getValue("chat").call(app.koin)
            assertIs<TransportFailure.Unauthenticated>((result as StapelResult.Err).error.transportFailureOrNull())
            assertEquals(SessionState.Unauthenticated(SessionEnd.Revoked), app.koin.get<SessionManager>().state.value)
            app.navAuth.authState().first { it == NavAuthState.Anonymous }
        }
    }

    @Test
    fun aColdStartWithTheHintFindsTheCookieSession() = test {
        val server = Server()
        val browser = Browser(server).apply {
            jar["stapel_jwt"] = "access-1"
            jar["stapel_refresh_jwt"] = "refresh-1"
        }
        app(server, browser, hinted = true).use { app ->
            val auth = app.koin.get<StapelAuth>().session
            auth.restore()
            assertEquals(1, server.refreshes, "the probe")
            assertEquals(SessionState.Authenticated(1, "u1"), app.koin.get<SessionManager>().state.value)
            assertIs<AuthState.SignedIn>(auth.state.first { it !is AuthState.Restoring })
            assertIs<StapelResult.Ok<*>>(cases.getValue("chat").call(app.koin), "the rotated cookie authenticates")
        }
        val empty = Server()
        app(empty, Browser(empty), hinted = false).use { app ->
            app.koin.get<StapelAuth>().session.restore()
            assertEquals(0, empty.refreshes, "no hint, no request")
            assertEquals(SessionState.Unauthenticated(null), app.koin.get<SessionManager>().state.value)
        }
    }

    @Test
    fun theDefaultProbeFindsTheSessionOfAPageThatCannotReadTheHint() = test {
        val byDefault: StapelAppBuilder.() -> Unit = { session(SessionConfig(mode = SessionMode.HttpOnlyCookies)) }
        val server = Server().apply { statusServed = true }
        val browser = Browser(server).apply {
            jar["stapel_jwt"] = "access-1"
            jar["stapel_refresh_jwt"] = "refresh-1"
        }
        app(server, browser, configure = byDefault).use { app ->
            app.koin.get<StapelAuth>().session.restore()
            assertEquals(1, server.statuses)
            assertEquals(SessionState.Authenticated(1, "u1"), app.koin.get<SessionManager>().state.value)
        }
        val visitor = Server().apply { statusServed = true }
        app(visitor, Browser(visitor), configure = byDefault).use { app ->
            val session = app.koin.get<StapelAuth>().session
            session.restore()
            assertEquals(1 to 0, visitor.statuses to visitor.refreshes, "one status call, nothing else")
            assertEquals(SessionState.Unauthenticated(null), app.koin.get<SessionManager>().state.value)
            assertEquals(LogoutResult.RevokedOnServer, session.logout())
            assertEquals(CSRF_HEADER_VALUE, visitor.logoutCsrf, "a sign-out without a local session carries the CSRF header")
        }
    }

    @Test
    fun aGuestIsMintedIntoCookiesAndSignsOutWithTheCsrfHeader() = test {
        val server = Server()
        val browser = Browser(server)
        app(server, browser).use { app ->
            val auth = app.koin.get<StapelAuth>().session
            auth.restore()
            assertIs<StapelResult.Ok<*>>(auth.ensureGuest())
            assertEquals(SessionState.Anonymous(1, "u1"), app.koin.get<SessionManager>().state.value)
            assertEquals("access-2", browser.jar["stapel_jwt"], "the guest's cookies are in the jar")
            assertIs<StapelResult.Ok<*>>(cases.getValue("chat").call(app.koin))
            assertEquals(LogoutResult.RevokedOnServer, auth.logout())
            assertEquals(CSRF_HEADER_VALUE, server.logoutCsrf, "the cookie-authenticated mutation proves it is same-origin script")
            assertTrue(browser.jar.isEmpty(), "the server cleared the cookies: ${browser.jar}")
            assertEquals(SessionState.Unauthenticated(SessionEnd.Logout), app.koin.get<SessionManager>().state.value)
        }
    }

    private companion object {
        val JSON = listOf("Content-Type" to "application/json")
    }
}
