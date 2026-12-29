package stapel.realtime

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.network.CredentialOrigins
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCredential
import stapel.runtime.LogLevel
import stapel.testing.RecordingLogger
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// Against the WebSocket server of the Karma config (gradle/karma.config.d/stapel.js), on `localhost` like the
// test page: the same site, so the browser sends the page's cookies on the handshake.

@JsFun("() => window.location.origin")
private external fun origin(): String

@JsFun("(c) => { document.cookie = c; }")
private external fun setCookie(cookie: String)

@JsFun("(url) => fetch(url).then(r => r.text())")
private external fun fetchText(url: String): kotlin.js.Promise<JsString>

/** Every later `new WebSocket(url, protocols)` of the page is noted; the real one still opens. */
@JsFun(
    """() => {
    const real = globalThis.WebSocket;
    globalThis.__stapelSockets = [];
    globalThis.WebSocket = new Proxy(real, {
        construct(target, args) {
            globalThis.__stapelSockets.push(args.length < 2 ? 'bare' : JSON.stringify(args[1]));
            return new target(...args);
        },
    });
    globalThis.__stapelRealSocket = real;
}""",
)
private external fun noteSockets()

@JsFun("() => { globalThis.WebSocket = globalThis.__stapelRealSocket; }")
private external fun stopNotingSockets()

@JsFun("() => globalThis.__stapelSockets.join(' ')")
private external fun notedSockets(): String

private suspend fun wsOrigin(): String {
    val text = fetchText(origin() + "/stapel-test/ports").await().toString()
    val port = Json.parseToJsonElement(text).jsonObject["ws"]!!.jsonPrimitive.content
    assertTrue(port != "0", "the WebSocket server is listening")
    return "ws://localhost:$port"
}

private fun originOf(ws: String) = CredentialOrigins(setOf("http://" + ws.removePrefix("ws://").substringBefore('/')), allowCleartext = true)

private fun request(url: String, bearer: String? = null) = SocketRequest(originOf(url).target(url)!!, bearer)

class BrowserTransportTest {
    @BeforeTest
    fun pageHasACookie() = setCookie("stapel_ws_page=present; Path=/; SameSite=Lax")

    @AfterTest
    fun cleanUp() = setCookie("stapel_ws_page=; Path=/; Max-Age=0")

    private suspend fun handshakeOf(socket: RealtimeSocket): JsonObject {
        val first = assertIs<SocketEvent.Text>(socket.receive())
        return Json.parseToJsonElement(first.text).jsonObject
    }

    @Test
    fun withoutABearerTheHandshakeCarriesThePageCookiesAndNoSubprotocol() = runTest {
        val open = platformRealtimeTransport().open(request(wsOrigin() + "/ws/echo?protocol=1"))
        val socket = assertIs<SocketOpen.Opened>(open, "$open").socket
        val handshake = handshakeOf(socket)
        assertTrue(handshake["cookie"]?.jsonPrimitive?.content.orEmpty().contains("stapel_ws_page=present"), "$handshake")
        assertEquals("null", handshake["protocol"].toString())
        assertEquals(origin(), handshake["origin"]?.jsonPrimitive?.content, "the backend's origin gate reads this")
        assertTrue(socket.send("hello there"))
        assertEquals("hello there", assertIs<SocketEvent.Text>(socket.receive()).text)
        socket.close()
    }

    @Test
    fun aBearerTravelsAsTheBearerSubprotocolPair() = runTest {
        val open = platformRealtimeTransport().open(request(wsOrigin() + "/ws/echo?protocol=1", bearer = "t0ken"))
        val socket = assertIs<SocketOpen.Opened>(open, "$open").socket
        assertEquals("bearer, t0ken", handshakeOf(socket)["protocol"]?.jsonPrimitive?.content)
        socket.close()
    }

    @Test
    fun aServerThatSelectsNoProtocolFailsABearerHandshakeInTheBrowser() = runTest {
        // The browser fails a handshake that offered protocols and got none back: a backend that accepts without
        // selecting `bearer` cannot take the subprotocol channel from a page.
        val open = platformRealtimeTransport().open(request(wsOrigin() + "/ws/echo?protocol=0", bearer = "t0ken"))
        assertIs<SocketOpen.Failed>(open, "$open")
        val plain = platformRealtimeTransport().open(request(wsOrigin() + "/ws/echo?protocol=0"))
        assertIs<SocketOpen.Opened>(plain, "without a bearer the same server is reachable: $plain").socket.close()
    }

    @Test
    fun theServersCloseCodeAndReasonReachTheClient() = runTest {
        val socket = assertIs<SocketOpen.Opened>(platformRealtimeTransport().open(request(wsOrigin() + "/ws/echo"))).socket
        handshakeOf(socket)
        assertTrue(socket.send("close:4401:token expired"))
        assertEquals(SocketEvent.Closed(4401, "token expired"), socket.receive())
        assertEquals(SocketEvent.Closed(4401, "token expired"), socket.receive(), "closed stays closed")
        assertTrue(!socket.send("late"), "a closed socket sends nothing")
    }

    @Test
    fun aRefusedUpgradeIsAFailure() = runTest {
        val refused = platformRealtimeTransport().open(request(wsOrigin() + "/ws/refuse"))
        assertIs<SocketOpen.Failed>(refused, "a page is not told the HTTP status of a refused upgrade: $refused")
    }

    @Test
    fun anUnreachableServerIsAFailure() = runTest {
        assertIs<SocketOpen.Failed>(platformRealtimeTransport().open(request("ws://127.0.0.1:9/")))
    }

    // The realtime client over the browser socket: the close-code dispositions as on the other platforms.

    private class CookieSession : RequestAuthenticator {
        var rotation = 1L
        var refreshes = 0

        override suspend fun accessToken(): String? = null

        override suspend fun credential(): SessionCredential = SessionCredential.Cookies(rotation, 1, "a")

        override suspend fun refresh(failedToken: String?): RefreshVerdict {
            refreshes++
            if (failedToken == SessionCredential.Cookies(rotation).stamp) rotation++
            return RefreshVerdict.Refreshed(SessionCredential.Cookies(rotation).stamp)
        }
    }

    private suspend fun withClient(
        auth: RequestAuthenticator,
        transport: RealtimeTransport = platformRealtimeTransport(),
        logger: RecordingLogger = RecordingLogger(),
        block: suspend (RealtimeClient) -> Unit,
    ) =
        withContext(Dispatchers.Default) {
            val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
            val client = RealtimeClient(
                RealtimeDependencies(transport, auth, originOf(wsOrigin()), scope, Clock.System, Random(1), logger = logger),
                RealtimeConfig(backoff = BackoffPolicy(base = 10.milliseconds, max = 50.milliseconds)),
            )
            try {
                withTimeout(30.seconds) { block(client) }
            } finally {
                client.close()
                scope.cancel()
            }
        }

    private fun key(): String = "k" + Random.nextLong(1, Long.MAX_VALUE)

    @Test
    fun a4401SpendsOneRefreshAndTheStreamComesBackLive() = runTest {
        val auth = CookieSession()
        val url = wsOrigin() + "/ws/rt/${key()}?closes=4401"
        withClient(auth) { client ->
            val sub = client.subscribe("s", url) { }
            sub.status.first { it.state == StreamState.Live && auth.refreshes == 1 }
            assertEquals(2L, auth.rotation, "the refresh rotated the cookie session")
        }
    }

    @Test
    fun aTerminalCloseRefusesAndAFaultReconnects() = runTest {
        withClient(CookieSession()) { client ->
            val refused = client.subscribe("gone", wsOrigin() + "/ws/rt/${key()}?closes=4404") { }
            val status = refused.status.first { it.state == StreamState.Refused }
            assertEquals(RealtimeRefusal.StreamUnknown, status.refusal)

            val frames = mutableListOf<RealtimeFrame>()
            val restarted = client.subscribe("restart", wsOrigin() + "/ws/rt/${key()}?closes=1012,1011") { frames += it }
            restarted.status.first { it.state == StreamState.Live }
            // Two scripted closes (20 ms after each welcome) and two reconnects, then a socket that stays.
            delay(600)
            assertEquals(StreamState.Live, restarted.status.value.state)
            while (frames.none { it.type == "live" }) {
                restarted.send("echo", JsonObject(mapOf("n" to JsonPrimitive(1))))
                delay(100)
            }
            assertEquals(1L, frames.first { it.type == "live" }.envelopeSeq)
            assertNull(restarted.status.value.refusal)
        }
    }

    // A socket without its credential is authenticated by the page's cookies: in bearer mode none is constructed.

    private class BearerSession(var token: String?) : RequestAuthenticator {
        override suspend fun accessToken(): String? = token

        override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.NoSession
    }

    @Test
    fun aBearerSessionWithoutATokenConstructsNoSocket() = runTest {
        val url = wsOrigin() + "/ws/rt/${key()}"
        noteSockets()
        try {
            withClient(BearerSession(null)) { client ->
                val sub = client.subscribe("first", url) { }
                sub.status.first { it.state == StreamState.Refused || it.state == StreamState.Live }
                assertEquals("", notedSockets(), "the first connect")
                assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
            }
        } finally {
            stopNotingSockets()
        }
    }

    @Test
    fun aBearerSessionThatEndedConstructsNoSocketWithoutTheBearerPair() = runTest {
        val url = wsOrigin() + "/ws/rt/${key()}?closes=1012"
        noteSockets()
        try {
            val auth = BearerSession("t0ken")
            withClient(auth) { client ->
                // The session ends while the socket is open; the server drops it right after the welcome.
                val sub = client.subscribe("s", url) { if (it.type == "welcome") auth.token = null }
                sub.status.first { it.state == StreamState.Live }
                val after = sub.status.first { it.state == StreamState.Refused || (it.state == StreamState.Live && notedSockets().contains(' ')) }
                assertEquals("""["bearer","t0ken"]""", notedSockets(), "the reconnect")
                assertEquals(RealtimeRefusal.Session, after.refusal)
            }
        } finally {
            stopNotingSockets()
        }
    }

    @Test
    fun theKtorTransportRefusesABearerInABrowser() = runTest {
        val transport = KtorRealtimeTransport(HttpClient { install(WebSockets) })
        val url = wsOrigin() + "/ws/echo"
        noteSockets()
        try {
            val refused = runCatching { transport.open(request(url, bearer = "t0ken")) }
            assertEquals("", notedSockets(), "a socket was opened without the bearer it was given")
            assertIs<IllegalStateException>(refused.exceptionOrNull())
        } finally {
            stopNotingSockets()
        }
        val open = transport.open(request(url))
        assertIs<SocketOpen.Opened>(open, "a cookie session's socket: $open").socket.close()
    }

    @Test
    fun aStreamOverTheKtorTransportIsRefusedForABearerInABrowser() = runTest {
        val url = wsOrigin() + "/ws/rt/${key()}"
        val log = RecordingLogger()
        noteSockets()
        try {
            withClient(BearerSession("t0ken"), KtorRealtimeTransport(HttpClient { install(WebSockets) }), log) { client ->
                val refused = client.subscribe("s", url) { }.status.first { it.state != StreamState.Idle && it.state != StreamState.Connecting }
                assertEquals(StreamState.Refused to RealtimeRefusal.Protocol, refused.state to refused.refusal)
            }
            assertEquals("", notedSockets(), "a socket was opened without the bearer it was given")
        } finally {
            stopNotingSockets()
        }
        assertEquals(listOf(LogLevel.Error), log.records.map { it.level })
        assertTrue(log.contains("platformRealtimeTransport()"), "the log names the fix: ${log.records}")
    }
}
