package stapel.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import org.koin.core.Koin
import org.koin.dsl.module
import stapel.app.di.StapelApp
import stapel.app.di.StapelAppBuilder
import stapel.app.di.stapelApp
import stapel.auth.api.AuthApi
import stapel.auth.ui.di.AuthBrick
import stapel.cache.di.cacheModule
import stapel.categories.api.CategoriesApi
import stapel.categories.ui.di.CategoriesBrick
import stapel.cdn.api.CdnApi
import stapel.cdn.di.cdnModule
import stapel.chat.api.ChatApi
import stapel.chat.di.chatModule
import stapel.chat.ui.di.ChatBrick
import stapel.di.stapelKoin
import stapel.gdpr.api.GdprApi
import stapel.gdpr.di.GdprQualifiers
import stapel.gdpr.ui.di.GdprBrick
import stapel.listings.api.ListingsApi
import stapel.listings.ui.di.ListingsBrick
import stapel.navigation.NavAuthState
import stapel.network.HttpTransport
import stapel.network.WireBody
import stapel.network.WireOutcome
import stapel.network.WirePart
import stapel.network.WireRequest
import stapel.network.di.networkModule
import stapel.notifications.api.NotificationsApi
import stapel.notifications.push.di.notificationsPushModule
import stapel.profiles.api.ProfilesApi
import stapel.profiles.ui.di.ProfilesBrick
import stapel.realtime.di.realtimeModule
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.text.LocaleTag
import stapel.result.transportFailureOrNull
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.search.api.SearchApi
import stapel.search.ui.di.SearchBrick
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.testEnvironment
import stapel.wire.FilePart
import stapel.workspaces.api.WorkspacesApi
import stapel.workspaces.ui.di.WorkspacesBrick
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * The session on the ASSEMBLED graph: the app built the way the reference app and the scaffold build it
 * (`stapelApp { bricks(AuthBrick(), ProfilesBrick(), ChatBrick()); modules(cdnModule(), notificationsPushModule()) }`),
 * every library's own Koin module, the real pipeline, session manager and auth refresher. Only the wire
 * ([HttpTransport]) and the vault are fakes. The [Server] is an API whose access token expired: a protected
 * call answers 401 until the refresh endpoint rotated the pair.
 *
 * [cases] holds one protected call per brick; [PROTECTED_BRICKS] is generated from `bricks/` (every brick
 * whose generated client has an `AuthRequirement.Required` operation), so a new brick without a case here
 * fails [everyBrickWithProtectedCallsHasACase].
 */
class AssembledSessionTest {
    /** One protected call of a brick: where it goes, what a success looks like, how the app makes it. */
    private class BrickCase(val path: String, val ok: String, val call: suspend (Koin) -> StapelResult<*, *>)

    private val cases: Map<String, BrickCase> = mapOf(
        "auth" to BrickCase("/auth/api/v1/sessions/", "[]") { it.get<AuthApi>().listSessions() },
        "categories" to BrickCase("/categories/api/v1/categories/translation-keys/", "{}") { it.get<CategoriesApi>().collectTranslationKeys() },
        "cdn" to BrickCase("/cdn/api/v1/file/exists/", """{"exists":false,"file":null,"type":null}""") { it.get<CdnApi>().checkFileExistsGet("0".repeat(64)) },
        "chat" to BrickCase("/chat/api/v1/conversations", """{"items":[],"has_next":false,"has_prev":false,"count":0}""") { it.get<ChatApi>().listConversations() },
        "gdpr" to BrickCase("/gdpr/api/v1/me/erasures", "[]") { it.get<GdprApi>().listMeErasures() },
        "listings" to BrickCase("/listings/api/v1/listings/my/favorites/", """{"items":[],"has_next":false,"has_prev":false,"count":0}""") { it.get<ListingsApi>().listListingsMyFavorites() },
        "notifications" to BrickCase("/notifications/api/v1/devices/", "[]") { it.get<NotificationsApi>().listDeviceTokens() },
        "profiles" to BrickCase("/profiles/api/v1/me/blocked", "[]") { it.get<ProfilesApi>().getMyBlocked() },
        "search" to BrickCase("/search/api/v1/health", """{"backend":"db","reachable":true,"detail":"","types":[]}""") { it.get<SearchApi>().getHealth() },
        "workspaces" to BrickCase("/workspaces/api/v1/roles", """{"roles":[]}""") { it.get<WorkspacesApi>().getRoles() },
    )

    private enum class RefreshMode { Rotate, NetworkDown, ServerDown, Throttled, Revoked }

    /** One exchange as the server saw it. */
    private data class Seen(val path: String, val bearer: String?, val status: Int?)

    /**
     * The backend: [valid] is the only access token it accepts (none at first: the app's token has expired);
     * the refresh endpoint answers per [mode], after [refreshDelayMs]. [hold] (path → gate) holds the first
     * answer for that path until the gate opens; the answer is decided when it is released.
     */
    private inner class Server : HttpTransport {
        private val lock = Any()
        var mode = RefreshMode.Rotate
        var refreshDelayMs = 0L
        var valid: String? = null
        private var generation = 1
        val seen = mutableListOf<Seen>()
        var refreshes = 0
        val hold = mutableMapOf<String, Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>()
        val requests = mutableListOf<WireRequest>()

        override suspend fun send(request: WireRequest): WireOutcome {
            val path = "/" + request.url.substringAfter("://").substringAfter('/').substringBefore('?')
            synchronized(lock) { requests += request }
            if (path == "/auth/api/v1/token/refresh/") return refresh()
            val gate = synchronized(lock) { hold.remove(path) }
            if (gate != null) {
                gate.first.complete(Unit)
                gate.second.await()
            }
            val bearer = request.header("Authorization")?.removePrefix("Bearer ")
            val known = path == UPLOAD_PATH || cases.values.any { it.path == path }
            val outcome = when {
                !known -> envelope(404, "error.404.not_found")
                bearer == null || bearer != synchronized(lock) { valid } -> envelope(401, "error.401.token_not_valid")
                path == UPLOAD_PATH -> envelope(413, "error.413.file_too_large")
                else -> WireOutcome.Response(200, JSON, cases.values.first { it.path == path }.ok.encodeToByteArray())
            }
            synchronized(lock) { seen += Seen(path, bearer, outcome.status) }
            return outcome
        }

        private suspend fun refresh(): WireOutcome {
            synchronized(lock) { refreshes++ }
            if (refreshDelayMs > 0) delay(refreshDelayMs)
            return when (mode) {
                RefreshMode.NetworkDown -> WireOutcome.Failure(TransportFailure.ConnectionFailed("test: network down"), requestSent = true)
                // The server's text is in another language, so the reader's catalog speaks.
                RefreshMode.ServerDown -> envelope(503, "error.503.test_unavailable", language = "de")
                RefreshMode.Throttled -> envelope(429, "error.429.test_throttled", params = """{"retry_after":7}""", language = "de")
                RefreshMode.Revoked -> envelope(401, "error.401.refresh_revoked")
                RefreshMode.Rotate -> synchronized(lock) {
                    generation++
                    valid = "access-$generation"
                    WireOutcome.Response(200, JSON, """{"access":"access-$generation","refresh":"refresh-$generation"}""".encodeToByteArray())
                }
            }
        }

        fun seenOn(path: String): List<Seen> = synchronized(lock) { seen.filter { it.path == path } }

        override fun close() {}
    }

    private fun envelope(status: Int, code: String, params: String = "{}", language: String = "en") =
        WireOutcome.Response(status, JSON, """{"localizable_error":"$code","error":"test","error_language":"$language","params":$params}""".encodeToByteArray())

    /** The app as the reference app and the scaffold assemble it, over [server]. */
    private fun app(server: Server, configure: StapelAppBuilder.() -> Unit = {}): StapelApp = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        bricks(AuthBrick(), ProfilesBrick(), ChatBrick(), CategoriesBrick(), SearchBrick(), WorkspacesBrick(), GdprBrick(), ListingsBrick())
        modules(cdnModule(), notificationsPushModule())
        overrides(module {
            single<HttpTransport> { server }
            single<TokenVault> { InMemoryTokenVault() }
            single<TokenVault>(GdprQualifiers.ClosureVault) { InMemoryTokenVault() }
        })
        global(false)
        configure()
    }

    /** Signs in with an access token the server no longer accepts. */
    private suspend fun StapelApp.signedInWithExpiredAccess() {
        val sessions = koin.get<SessionManager>()
        sessions.restore()
        sessions.adopt(TokenPair("access-1", "refresh-1"), SessionKind.Authenticated)
    }

    private fun <T> test(block: suspend CoroutineScope.() -> T): T = runBlocking { withTimeout(30.seconds) { block() } }

    @Test
    fun everyBrickWithProtectedCallsHasACase() {
        val missing = PROTECTED_BRICKS - cases.keys
        assertTrue(missing.isEmpty(), "bricks with AuthRequirement.Required operations and no case in AssembledSessionTest.cases: $missing")
        assertEquals(PROTECTED_BRICKS.toSet(), cases.keys, "a case for a brick that is gone or has no protected calls")
    }

    @Test
    fun eachBrickRefreshesOnceOnA401AndRetriesWithTheNewToken() = test {
        for (brick in PROTECTED_BRICKS) {
            val case = cases[brick] ?: fail("no case for $brick")
            val server = Server()
            app(server).use { app ->
                app.signedInWithExpiredAccess()
                val result = case.call(app.koin)
                assertIs<StapelResult.Ok<*>>(result, "$brick: $result")
                assertEquals(
                    listOf(Seen(case.path, "access-1", 401), Seen(case.path, "access-2", 200)),
                    server.seenOn(case.path),
                    "$brick: 401 with the expired token, then the retry with the refreshed one",
                )
                assertEquals(1, server.refreshes, "$brick: one refresh")
                assertIs<SessionState.Authenticated>(app.koin.get<SessionManager>().state.value, brick)
            }
        }
    }

    @Test
    fun nineConcurrent401sShareOneRefresh() = test {
        val server = Server().apply { refreshDelayMs = 200 }
        app(server).use { app ->
            app.signedInWithExpiredAccess()
            val calls = PROTECTED_BRICKS.map { cases.getValue(it) }
            assertEquals(9, calls.size)
            val results = calls.map { case -> async { case.call(app.koin) } }.awaitAll()
            results.forEach { assertIs<StapelResult.Ok<*>>(it, "$it") }
            assertEquals(1, server.refreshes, "nine parallel 401s, one refresh")
            for (case in calls) assertEquals(listOf("access-1", "access-2"), server.seenOn(case.path).map { it.bearer }, case.path)
        }
    }

    @Test
    fun aLate401ForTheOldTokenRetriesWithTheNewOneWithoutASecondRefresh() = test {
        val server = Server()
        val chat = cases.getValue("chat")
        val profiles = cases.getValue("profiles")
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        server.hold[chat.path] = arrived to release
        app(server).use { app ->
            app.signedInWithExpiredAccess()
            // The chat call leaves with access-1 and its answer is held on the wire.
            val slow = async { chat.call(app.koin) }
            arrived.await()
            // Meanwhile another call is refused, refreshes and succeeds.
            assertIs<StapelResult.Ok<*>>(profiles.call(app.koin))
            assertEquals(1, server.refreshes)
            // Now the old-token request comes back 401: replayed with access-2, no second refresh.
            release.complete(Unit)
            assertIs<StapelResult.Ok<*>>(slow.await())
            assertEquals(1, server.refreshes, "the late 401 carried a superseded token: no second refresh")
            assertEquals(listOf(Seen(chat.path, "access-1", 401), Seen(chat.path, "access-2", 200)), server.seenOn(chat.path))
        }
    }

    @Test
    fun anUploadIsSentWholeAgainAfterTheRefresh() = test {
        val server = Server()
        app(server).use { app ->
            app.signedInWithExpiredAccess()
            val bytes = ByteArray(4096) { (it % 251).toByte() }
            val file = FilePart("a.png", "image/png", bytes.size.toLong()) { Buffer().apply { write(bytes) } }
            val result = app.koin.get<CdnApi>().uploadAvatar(file)
            // The server refuses the size on the retry: what matters is that the retry happened, signed, whole.
            assertIs<StapelResult.Err<*>>(result)
            assertEquals(413, result.error.status, "${result.error}")
            assertEquals(listOf("access-1" to 401, "access-2" to 413), server.seenOn(UPLOAD_PATH).map { it.bearer to it.status })
            val uploads = server.requests.filter { it.url.endsWith(UPLOAD_PATH) }
            assertEquals(2, uploads.size)
            uploads.forEach { request ->
                val part = (request.body as WireBody.Multipart).parts.filterIsInstance<WirePart.File>().single()
                assertTrue(part.bytes.contentEquals(bytes), "the file is re-sent whole")
            }
            assertEquals(1, server.refreshes)
        }
    }

    @Test
    fun aRefreshWithoutAnAnswerKeepsTheSessionAndReportsTheConnection() = test {
        val server = Server().apply { mode = RefreshMode.NetworkDown }
        app(server).use { app ->
            app.signedInWithExpiredAccess()
            val result = cases.getValue("profiles").call(app.koin)
            assertIs<StapelResult.Err<*>>(result)
            assertIs<TransportFailure.ConnectionFailed>(result.error.transportFailureOrNull(), "${result.error}")
            assertIs<SessionState.Authenticated>(app.koin.get<SessionManager>().state.value, "no verdict never signs out")
            assertTrue("connection" in app.errorTexts.message(result.error, LocaleTag("en")))
        }
    }

    @Test
    fun aRefreshTheServerAnsweredKeepsTheSessionAndReadsAsTheServersAnswer() = test {
        for (mode in listOf(RefreshMode.ServerDown, RefreshMode.Throttled)) {
            val server = Server().apply { this.mode = mode }
            app(server).use { app ->
                app.signedInWithExpiredAccess()
                val case = cases.getValue("profiles")
                val result = case.call(app.koin)
                assertIs<StapelResult.Err<*>>(result)
                val failure = result.error.transportFailureOrNull()
                when (mode) {
                    RefreshMode.ServerDown -> assertEquals(503, assertIs<TransportFailure.Unavailable>(failure, "$mode: ${result.error}").status)
                    else -> assertEquals(7.seconds, assertIs<TransportFailure.RateLimited>(failure, "$mode: ${result.error}").retryAfter, "Retry-After kept")
                }
                assertIs<SessionState.Authenticated>(app.koin.get<SessionManager>().state.value, "$mode: an answered refresh never signs out")
                assertEquals(1, server.refreshes, "$mode: one refresh")
                assertEquals(1, server.seenOn(case.path).size, "$mode: the call is not replayed without a new token")
                val text = app.errorTexts.message(result.error, LocaleTag("en"))
                assertTrue("connection" !in text.lowercase(), "$mode reads \"$text\"")
                assertTrue("try again" in text.lowercase() || "wait" in text.lowercase(), "$mode reads as try-later: \"$text\"")
            }
        }
    }

    @Test
    fun aRejectedRefreshEndsTheSessionAndNavigationGoesToSignIn() = test {
        val server = Server().apply { mode = RefreshMode.Revoked }
        app(server).use { app ->
            app.signedInWithExpiredAccess()
            app.navAuth.authState().first { it == NavAuthState.Member }
            val result = cases.getValue("chat").call(app.koin)
            assertIs<StapelResult.Err<*>>(result)
            assertIs<TransportFailure.Unauthenticated>(result.error.transportFailureOrNull(), "${result.error}")
            assertEquals(SessionState.Unauthenticated(SessionEnd.Revoked), app.koin.get<SessionManager>().state.value)
            // The navigation's auth source turns anonymous: member screens give way to sign-in.
            app.navAuth.authState().first { it == NavAuthState.Anonymous }
            assertEquals(stapel.navigation.DestinationId("auth.login"), app.policy.signIn)
            val text = app.errorTexts.message(result.error, LocaleTag("en"))
            assertFalse("connection" in text.lowercase(), text)
        }
    }

    @Test
    fun aGraphWithoutSessionWiringFailsAtStartNamingTheBricks() {
        val bare = assertFailsWith<IllegalStateException> {
            stapelKoin(
                listOf(runtimeModule(PlatformContext()), networkModule(testEnvironment()), cacheModule(), realtimeModule(), chatModule()),
                global = false,
            )
        }
        assertTrue("stapel-chat" in bare.message.orEmpty() && "sessionModule()" in bare.message.orEmpty(), bare.message)

        val declaredNone = assertFailsWith<IllegalStateException> { app(Server()) { withoutSessions() } }
        assertTrue(listOf("stapel-auth", "stapel-chat", "stapel-profiles", "stapel-cdn", "stapel-notifications", "stapel-workspaces", "stapel-gdpr").all { it in declaredNone.message.orEmpty() }, declaredNone.message)

        val noSignIn = assertFailsWith<IllegalStateException> {
            stapelApp(PlatformContext()) {
                environment(testEnvironment())
                bricks(ProfilesBrick())
                overrides(module { single<TokenVault> { InMemoryTokenVault() } })
                global(false)
            }
        }
        assertTrue("no TokenRefresher is bound" in noSignIn.message.orEmpty(), noSignIn.message)
    }

    @Test
    fun anAppWithoutSessionsDeclaresItAndBuilds() {
        stapelApp(PlatformContext()) {
            environment(testEnvironment())
            withoutSessions()
            global(false)
        }.use { app -> assertTrue(app.koin.getOrNull<SessionManager>() == null) }
    }

    private companion object {
        const val UPLOAD_PATH = "/cdn/api/v1/upload/avatar/"
        val JSON = listOf("Content-Type" to "application/json")
    }
}
