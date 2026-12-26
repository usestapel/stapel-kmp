package stapel.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.koin.dsl.module
import stapel.app.di.StapelApp
import stapel.app.di.stapelApp
import stapel.auth.StapelAuth
import stapel.auth.api.AuthApiClient
import stapel.auth.ui.di.AuthBrick
import stapel.cache.QuerySpec
import stapel.cache.StapelCache
import stapel.cdn.di.cdnModule
import stapel.chat.StapelChat
import stapel.chat.ui.di.ChatBrick
import stapel.network.Delivery
import stapel.network.ExpectedAccount
import stapel.network.ExpectedAccountServices
import stapel.network.ExpectedAccountState
import stapel.network.HttpTransport
import stapel.network.SessionMode
import stapel.network.WireBody
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.network.cookieScopedTransport
import stapel.network.deliver
import stapel.network.di.NetworkQualifiers
import stapel.network.di.apiOrigins
import stapel.notifications.push.di.notificationsPushModule
import stapel.profiles.api.ProfilesApi
import stapel.profiles.api.model.PatchedProfileUpdateRequest
import stapel.profiles.ui.di.ProfilesBrick
import stapel.realtime.RealtimeClient
import stapel.realtime.RealtimeTransport
import stapel.realtime.SocketOpen
import stapel.realtime.SocketRequest
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.transportFailureOrNull
import stapel.runtime.AppLifecycle
import stapel.runtime.AppPhase
import stapel.runtime.PlatformContext
import stapel.session.SessionConfig
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.testing.FakeAppLifecycle
import stapel.testing.testEnvironment
import stapel.wire.ApiTransport
import stapel.wire.CacheKey
import stapel.wire.DeferredWrite
import stapel.wire.Maybe
import stapel.wire.WireJson
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * Another account's cookies under a running app, on the assembled graph of a web app: the real session, pipeline,
 * cache, chat and generated clients; only the wire is a fake. What the first account had queued is never sent as
 * the second one, and goes out as the first once it is back.
 */
class AssembledIdentitySwitchTest {
    private data class Write(val path: String, val asUser: String, val expected: String?, val text: String)

    /** Authenticates by the `who` cookie alone, as a browser's cookies do: the client is not told when it changes. */
    private inner class Server(private val checksHeader: Boolean, private val reportsFlag: Boolean = true) : HttpTransport {
        var who: String? = "a"

        /** Writes are answered with a 503 while true. */
        var down = true
        val arrived = mutableListOf<Write>()

        /** Writes the server carried out. */
        val done = mutableListOf<Write>()
        private var seq = 0

        override suspend fun send(request: WireRequest): WireOutcome {
            val path = "/" + request.url.substringAfter("://").substringAfter('/').substringBefore('?')
            val user = who
            return synchronized(this) { answer(request, path, user) }
        }

        private fun answer(request: WireRequest, path: String, user: String?): WireOutcome = when {
            path == "/auth/api/v1/jwt/status/" -> ok(
                if (user == null) {
                    """{"authenticated":false,"message":"No tokens found"}"""
                } else {
                    """{"authenticated":true,"profile":{"id":"$user","email":null,"display_name":"$user"},"tokens":""" +
                        """{"access_token_valid":true,"refresh_token_valid":true,"access_token_exp":1900000000,"refresh_token_exp":1900000000}}"""
                },
            )
            path == "/auth/api/v1/token/refresh/" -> if (user == null) envelope(401, "error.401.refresh_not_provided") else ok("""{"access":"${jwt(user)}","refresh":"r-$user"}""")
            path == "/auth/api/v1/logout/" -> ok("""{"message":"ok"}""").also { who = null }
            path.endsWith("/api/version/") -> ok("""{"capabilities":{"expected_account":$reportsFlag}}""")
            request.method != "GET" && user != null -> write(request, path, user)
            else -> envelope(404, "error.404.not_found")
        }

        private fun write(request: WireRequest, path: String, user: String): WireOutcome {
            val body = (request.body as? WireBody.Bytes)?.text().orEmpty()
            val write = Write(path, user, request.header(ExpectedAccount.DEFAULT_HEADER), body)
            arrived += write
            if (down) return envelope(503, "error.503.unavailable")
            if (checksHeader && write.expected != null && write.expected != user) return envelope(409, ExpectedAccount.DEFAULT_MISMATCH_CODE)
            done += write
            if (path != MESSAGES) return envelope(400, "error.400.test")
            val sent = WireJson.parseToJsonElement(body).jsonObject
            seq++
            return ok(
                """{"id":"m$seq","conversation_id":"c1","seq":$seq,"rev_seq":$seq,"kind":"text","body":${sent["body"]},"created_at":"2026-08-24T10:00:00Z",""" +
                    """"sender_id":"$user","client_msg_id":"${sent.getValue("client_msg_id").jsonPrimitive.content}","deleted":false,"attachments":[]}""",
                201,
            )
        }

        fun arrivedNow(): List<Write> = synchronized(this) { arrived.toList() }

        fun doneNow(): List<Write> = synchronized(this) { done.toList() }

        override fun close() {}
    }

    /** A second kind of deferred write, kept as any brick keeps one: an account-local entry of the cache. */
    @Serializable
    private data class NameLater(val name: String, override val accountId: String?, override val workspaceId: String? = null) : DeferredWrite

    private val names = QuerySpec(CacheKey.of("profiles", "name-later"), NameLater.serializer(), "n1", local = true)

    private suspend fun StapelApp.renameLater(name: String) {
        val entry = koin.get<StapelCache>().bind(names)
        entry.write(NameLater(name, entry.accountId))
    }

    /** Sends the stored rename, if the signed-in account has one; false when it is held. */
    private suspend fun StapelApp.renameNow(): Boolean {
        val kept = koin.get<StapelCache>().peek(names)?.data ?: return false
        return send(kept)
    }

    private suspend fun StapelApp.send(kept: NameLater): Boolean =
        kept.deliver { koin.get<ProfilesApi>().updateMyProfile(PatchedProfileUpdateRequest(displayName = Maybe.Present(kept.name))) } is Delivery.Settled

    private val lifecycle = FakeAppLifecycle()

    private fun app(server: Server): StapelApp = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        bricks(AuthBrick(), ProfilesBrick(), ChatBrick())
        modules(cdnModule(), notificationsPushModule())
        session(SessionConfig(mode = SessionMode.HttpOnlyCookies))
        overrides(module {
            single<HttpTransport> {
                cookieScopedTransport(apiOrigins(testEnvironment()), server, object : HttpTransport {
                    override suspend fun send(request: WireRequest): WireOutcome = fail("only the API origin is called: ${request.url}")

                    override fun close() {}
                })
            }
            single<AppLifecycle> { lifecycle }
            single<RealtimeTransport> { sockets }
        })
        global(false)
    }

    private fun comeBack() {
        lifecycle.set(AppPhase.Background)
        lifecycle.set(AppPhase.Foreground)
    }

    private suspend fun StapelApp.waitFor(account: String) {
        koin.get<SessionManager>().state.first { (it as? SessionState.Authenticated)?.accountId == account }
        koin.get<StapelCache>().let { cache -> while (cache.bind(names).accountId != account) delay(10) }
    }

    private suspend fun until(what: String, done: () -> Boolean) {
        repeat(500) {
            if (done()) return
            delay(10)
        }
        fail("never: $what")
    }

    /** a queues a message and a rename, the cookies become b's, [notice] is how the app learns it. */
    private fun scenario(checksHeader: Boolean, notice: suspend StapelApp.(Server) -> Unit) = test {
        val server = Server(checksHeader)
        app(server).use { app ->
            app.koin.get<StapelAuth>().session.restore()
            app.waitFor("a")
            val screen = app.koin.get<StapelChat>().thread("c1")
            screen.send(SECRET)
            app.renameLater("$SECRET name")
            val kept = app.koin.get<StapelCache>().peek(names)!!.data
            assertTrue(server.arrivedNow().isNotEmpty() && server.arrivedNow().all { it.asUser == "a" && it.expected == "a" })

            server.who = "b"
            app.notice(server)
            app.waitFor("b")
            // The chat follows the cache a moment later; a screen opened before that is still a's.
            app.koin.get<StapelChat>().accountChanges.first { it == 1 }
            server.down = false
            val before = server.arrivedNow().size
            // Everything that could still send it: the screen left open, the entry a brick holds in memory, b's own screen.
            screen.flush()
            assertEquals(false, app.send(kept))
            assertEquals(false, app.renameNow(), "b has nothing queued")
            app.koin.get<StapelChat>().thread("c1").send("from b")
            until("b's message") { server.doneNow().any { "from b" in it.text } }
            server.doneNow().forEach { assertTrue(it.asUser == "b" && SECRET !in it.text, "carried out as b: $it") }
            val since = server.arrivedNow().drop(before)
            since.forEach { assertTrue(it.expected == "b" && SECRET !in it.text, "sent after the switch: $it") }

            // a signs in again on this device.
            app.koin.get<StapelAuth>().session.logout()
            server.who = "a"
            app.koin.get<SessionManager>().adopt(TokenPair(jwt("a"), "r-a"), SessionKind.Authenticated)
            app.waitFor("a")
            app.koin.get<StapelChat>().accountChanges.first { it == 2 }
            app.koin.get<StapelChat>().thread("c1").flush()
            assertEquals(true, app.renameNow())
            val back = server.doneNow().filter { SECRET in it.text }
            assertEquals(setOf(MESSAGES, "/profiles/api/v1/me"), back.map { it.path.trimEnd('/') }.toSet())
            assertEquals(2, back.size, "each once: $back")
            assertTrue(back.all { it.asUser == "a" && it.expected == "a" }, "$back")
        }
    }

    @Test
    fun aReturnToTheTabFindsTheSwitch() = scenario(checksHeader = false) { comeBack() }

    @Test
    fun aRecheckFindsTheSwitch() = scenario(checksHeader = false) { koin.get<SessionManager>().recheck() }

    /** The app asks whose the cookies are right before a queued write, inside its delivery; nothing else noticed the switch. */
    @Test
    fun aQuestionInsideADeliveryFindsTheSwitch() = test {
        val server = Server(checksHeader = false).apply { down = false }
        app(server).use { app ->
            app.koin.get<StapelAuth>().session.restore()
            app.waitFor("a")
            server.who = "b"
            val kept = NameLater("$SECRET name", "a")
            val delivery = kept.deliver {
                val own = AuthApiClient(app.koin.get<ApiTransport>(NetworkQualifiers.Bare)).jwtStatus()
                assertIs<TransportFailure.Unexpected>((own as StapelResult.Err).error.transportFailureOrNull(), "a bare call says it is misplaced")
                app.koin.get<SessionManager>().recheck()
                app.koin.get<ProfilesApi>().updateMyProfile(PatchedProfileUpdateRequest(displayName = Maybe.Present(kept.name)))
            }
            assertTrue(server.arrivedNow().none { SECRET in it.text }, "a's write arrived under b's cookies")
            assertIs<Delivery.Held<*>>(delivery)
            app.waitFor("b")
        }
    }

    /** Nothing was observed yet: the server is what refuses a's write under b's cookies. */
    @Test
    fun theServersRefusalFindsTheSwitch() = scenario(checksHeader = true) { server ->
        server.down = false
        assertEquals(false, renameNow(), "the refused write is held")
    }

    /** One switch in the graph: what a service answers to the transport is what its sockets follow and what an app can show. */
    @Test
    fun aServicesSocketsAndWritesFollowTheSameSwitch() = test {
        for (reports in listOf(true, false)) {
            val server = Server(checksHeader = true, reportsFlag = reports).apply { down = false }
            app(server).use { app ->
                app.koin.get<StapelAuth>().session.restore()
                app.waitFor("a")
                val handshake = sockets.seen
                app.koin.get<RealtimeClient>().subscribe("chat:conv:c1", testEnvironment().websocketOrigin("chat") + "/ws/chat/c1") {}
                assertEquals(if (reports) "expected_account=a" else "", handshake.receive().substringAfter('?', ""))
                app.koin.get<StapelChat>().thread("c1").send("from a")
                until("the message") { server.arrivedNow().isNotEmpty() }
                assertEquals(if (reports) "a" else null, server.arrivedNow().first { it.path == MESSAGES }.expected)
                assertEquals(
                    if (reports) ExpectedAccountState.Active else ExpectedAccountState.InactiveNotReported,
                    app.koin.get<ExpectedAccountServices>().states.value["chat"],
                )
            }
        }
    }

    /** Every handshake waits for an answer that does not come; its address is in [seen]. */
    private class Sockets : RealtimeTransport {
        val seen = Channel<String>(Channel.UNLIMITED)

        override suspend fun open(request: SocketRequest): SocketOpen {
            seen.send(request.url)
            awaitCancellation()
        }
    }

    private val sockets = Sockets()

    @Test
    fun theSwitchIsAnEventAndTheOldAccountsAnswersLandNowhere() = test {
        val server = Server(checksHeader = false)
        app(server).use { app ->
            app.koin.get<StapelAuth>().session.restore()
            app.waitFor("a")
            val cache = app.koin.get<StapelCache>()
            val before = cache.bind(names)
            val other = cache.bind(QuerySpec(CacheKey.of("profiles", "answer"), NameLater.serializer(), "n1"))
            server.who = "b"
            comeBack()
            val events = app.koin.get<SessionManager>()
            app.waitFor("b")
            assertEquals(false, before.write(NameLater("late", "a")))
            assertEquals(false, other.write(NameLater("late", "a")))
            assertNull(cache.peek(names))
            assertEquals(2L, (events.state.value as SessionState.Authenticated).generation, "another session, not the old one renamed")
        }
    }

    private fun <T> test(block: suspend CoroutineScope.() -> T) {
        runBlocking { withTimeout(30.seconds) { block() } }
    }

    private fun ok(body: String, status: Int = 200) = WireOutcome.Response(status, JSON, body.encodeToByteArray())

    private fun envelope(status: Int, code: String) =
        WireOutcome.Response(status, JSON, """{"localizable_error":"$code","error":"test","error_language":"en","params":{}}""".encodeToByteArray())

    private fun jwt(user: String): String {
        val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
            .encode("""{"user_id":"$user","is_anonymous":false,"iat":1800000000,"exp":4000000000}""".encodeToByteArray())
        return "eyJhbGciOiJIUzI1NiJ9.$payload.sig"
    }

    private companion object {
        val JSON = listOf("Content-Type" to "application/json")
        const val SECRET = "a's secret"
        const val MESSAGES = "/chat/api/v1/conversations/c1/messages"
    }
}
