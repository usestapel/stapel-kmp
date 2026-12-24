package stapel.chat.e2e

import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.api.wire.ChatWire
import stapel.chat.api.wire.ClientSendPayload
import stapel.chat.api.wire.ErrorSendPayload
import stapel.chat.api.wire.MessagePayload
import stapel.network.CredentialOrigins
import stapel.realtime.CloseCodes
import stapel.realtime.CredentialExpiry
import stapel.realtime.RealtimeClient
import stapel.realtime.RealtimeDependencies
import stapel.realtime.RealtimeFrame
import stapel.realtime.RealtimeRefusal
import stapel.realtime.RealtimeSocket
import stapel.realtime.RealtimeWire
import stapel.realtime.SocketEvent
import stapel.realtime.SocketOpen
import stapel.realtime.SocketRequest
import stapel.realtime.StreamState
import stapel.realtime.platformRealtimeTransport
import stapel.realtime.socketUrl
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the platform engine itself observes against the real server: the handshake with and without a
 * credential, the close codes an accepted socket receives, and how the realtime client classifies each.
 */
class TransportFactsTest {
    /** The stand itself, as the one origin that takes the credential. */
    private fun origins(url: String) =
        CredentialOrigins(setOf("http://" + url.substringAfter("://").substringBefore('/')), allowCleartext = true)

    private fun url(baseUrl: String, path: String) = socketUrl(baseUrl, path)

    private suspend fun open(url: String, token: String?): SocketOpen =
        platformRealtimeTransport().open(SocketRequest(checkNotNull(origins(url).target(url)), token))

    /** Reads frames until [stop] says so or the socket closes; returns everything read and the close, if any. */
    private suspend fun RealtimeSocket.readUntil(timeout: Duration, stop: (RealtimeFrame) -> Boolean): Pair<List<RealtimeFrame>, SocketEvent.Closed?> {
        val frames = mutableListOf<RealtimeFrame>()
        var closed: SocketEvent.Closed? = null
        withTimeoutOrNull(timeout) {
            while (true) {
                when (val e = receive()) {
                    is SocketEvent.Closed -> {
                        closed = e
                        return@withTimeoutOrNull
                    }
                    is SocketEvent.Text -> {
                        val f = RealtimeWire.decode(e.text) ?: continue
                        if (f.type == "ping") send(RealtimeWire.pong(f.stream))
                        frames += f
                        if (stop(f)) return@withTimeoutOrNull
                    }
                }
            }
        }
        return frames to closed
    }

    @Test
    fun bearerHeaderHandshakeIsAccepted() = e2e {
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val socket = assertIs<SocketOpen.Opened>(open(url(a.baseUrl, conv.socketPath!!), a.accessToken())).socket
            socket.send(RealtimeWire.hello(conv.streamKey!!, 0))
            val (frames, closed) = socket.readUntil(10.seconds) { it.type == "replay_done" }
            socket.close()
            fact("bearer handshake: opened; frames ${frames.map { it.type }}; closed=$closed")
            val welcome = assertNotNull(frames.firstOrNull { it.type == "welcome" }, "no welcome in ${frames.map { it.type }}")
            assertEquals(conv.streamKey!!, welcome.stream)
            assertEquals(0L, welcome.payload["server_seq"]?.jsonPrimitive?.content?.toLong())
            assertTrue(frames.any { it.type == "replay_done" })
        }
    }

    @Test
    fun handshakeWithoutAValidCredentialIsRefusedBeforeAccept() = e2e {
        withDevices(3) { (a, b, stranger) ->
            val conv = a.directWith(b)
            val target = url(a.baseUrl, conv.socketPath!!)
            val cases = listOf(
                "no token" to null,
                "garbage token" to "garbage",
                "a non-participant's valid token" to stranger.accessToken(),
            )
            for ((name, token) in cases) {
                val outcome = open(target, token)
                fact("handshake with $name: $outcome")
                // The backend closes before `accept`; daphne answers the upgrade with HTTP 403 and the
                // application close code (4401 / 4403) never reaches the client.
                assertEquals(SocketOpen.Rejected(403), outcome, name)
            }
            // A stream with no row at all is refused the same way (the 4404/4403 distinction is lost too).
            val unknown = open(url(a.baseUrl, "ws/chat/00000000-0000-4000-8000-000000000000"), a.accessToken())
            fact("handshake to an unknown conversation: $unknown")
            assertEquals(SocketOpen.Rejected(403), unknown)
        }
    }

    @Test
    fun realtimeClientClassifiesRefusedHandshakes() = e2e {
        withDevices(3) { (a, b, stranger) ->
            val conv = a.directWith(b)
            val target = url(a.baseUrl, conv.socketPath!!)

            // No credential at all: one refresh is asked for, there is no session, so the stream ends Session.
            val none = FixedAuthenticator(null)
            val noneClient = client(none, a)
            val s1 = noneClient.subscribe(conv.streamKey!!, target) {}
            val st1 = s1.status.await { it.state == StreamState.Refused }
            fact("no credential → $st1 after ${none.refreshes} refresh(es)")
            assertEquals(RealtimeRefusal.Session, st1.refusal)
            assertEquals(1, none.refreshes)
            noneClient.close()

            // A credential the server will not take: one refresh, the same answer, then HandshakeRefused.
            val garbage = FixedAuthenticator("garbage")
            val garbageClient = client(garbage, a)
            val s2 = garbageClient.subscribe(conv.streamKey!!, target) {}
            val st2 = s2.status.await { it.state == StreamState.Refused }
            fact("garbage credential → $st2 after ${garbage.refreshes} refresh(es)")
            assertEquals(RealtimeRefusal.HandshakeRefused, st2.refusal)
            assertEquals(1, garbage.refreshes)
            garbageClient.close()

            // A signed-in account that is not a participant: its session refreshes for real, then refused.
            val s3 = stranger.realtime.subscribe(conv.streamKey!!, target) {}
            val st3 = s3.status.await { it.state == StreamState.Refused }
            val handshakes = stranger.sockets.seen.value.filterIsInstance<Seen.Rejected>()
            fact("non-participant → $st3; handshakes $handshakes")
            assertEquals(RealtimeRefusal.HandshakeRefused, st3.refusal)
            assertEquals(listOf(403, 403), handshakes.map { it.status })
        }
    }

    private fun client(auth: FixedAuthenticator, device: Device): RealtimeClient =
        RealtimeClient(RealtimeDependencies(RecordingTransport(), auth, origins(device.baseUrl), device.scope, Clock.System, Random(1)))

    @Test
    fun leavingTheConversationKicksTheOpenSocketWith4410() = e2e {
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val target = url(b.baseUrl, conv.socketPath!!)
            val sub = b.realtime.subscribe(conv.streamKey!!, target) {}
            sub.status.await { it.state == StreamState.Live }
            b.api.deleteConversations(conv.id).ok("leave")
            val refused = sub.status.await { it.state == StreamState.Refused }
            val seen = b.sockets.seen.value
            val kick = seen.filterIsInstance<Seen.Text>().map { RealtimeWire.decode(it.text) }.firstOrNull { it?.type == "kick" }
            val closed = seen.filterIsInstance<Seen.Closed>().firstOrNull()
            fact("leave → kick ${kick?.payload}; close $closed; stream $refused")
            assertNotNull(kick, "no kick frame")
            assertEquals(CloseCodes.REVOKED, closed?.code, "close code on $ENGINE")
            assertEquals(RealtimeRefusal.Revoked, refused.refusal)
            assertEquals((kick.payload["reason"] as? kotlinx.serialization.json.JsonPrimitive)?.content, refused.reason)

            // Leaving hides the thread; the participant row stays (stapel-chat `leave_conversation`), so a
            // deliberate new handshake is accepted again. The client does not make one: Revoked is terminal.
            val again = open(target, b.accessToken())
            fact("handshake after leaving: ${again::class.simpleName}")
            val reopened = assertIs<SocketOpen.Opened>(again)
            reopened.socket.close()
            assertEquals(1, b.sockets.seen.value.count { it is Seen.Opened }, "the client reconnected after Revoked")
        }
    }

    @Test
    fun anExpiredTokenAtTheHandshakeCostsOneRefreshAndTheStreamGoesLive() = e2e {
        val short = Stand.shortBaseUrl ?: run {
            fact("SKIPPED: -Pstapel.e2e.shortBaseUrl not given")
            return@e2e
        }
        withDevices(2, baseUrl = short) { (a, b) ->
            val conv = a.directWith(b)
            val target = url(short, conv.socketPath!!)
            val stale = b.accessToken()
            kotlinx.coroutines.delay(6.seconds) // past the stand's 5-second access token

            // The raw engine: an expired bearer is refused before accept, like any other bad credential.
            val raw = open(target, stale)
            fact("handshake with an expired token: $raw")
            assertEquals(SocketOpen.Rejected(403), raw)

            // The realtime client: refused upgrade → one real refresh through the session → reconnect → Live.
            val auth = StaleFirstAuthenticator(stale, b.sessions.authenticator)
            val client = RealtimeClient(RealtimeDependencies(b.sockets, auth, origins(short), b.scope, Clock.System, Random(2)))
            val sub = client.subscribe(conv.streamKey!!, target) {}
            val live = sub.status.await { it.state == StreamState.Live || it.state == StreamState.Refused }
            val handshakes = b.sockets.seen.value.filter { it is Seen.Opened || it is Seen.Rejected }
            fact("client with an expired token: refreshes=${auth.refreshes}, handshakes $handshakes, stream $live")
            assertEquals(StreamState.Live, live.state)
            assertEquals(1, auth.refreshes)
            assertEquals(listOf(Seen.Rejected::class, Seen.Opened::class), handshakes.map { it::class })
            client.close()
        }
    }

    /**
     * stapel-chat 0.15.1 (stapel-realtime 0.2.4, stapel-core 0.100): an accepted socket is closed 4401 at
     * the first heartbeat tick after its token's `exp` (the short instance ticks every 2 s); a frame sent
     * after `exp` closes 4401 and is not processed; a reconnect with the expired token is refused before
     * accept. Measures the delay between `exp` and the close each engine reports.
     */
    @Test
    fun anAcceptedSocketIsClosed4401AfterItsTokenExpires() = e2e {
        val short = Stand.shortBaseUrl ?: run {
            fact("SKIPPED: -Pstapel.e2e.shortBaseUrl not given")
            return@e2e
        }
        withDevices(2, baseUrl = short) { (a, b) ->
            val conv = a.directWith(b)
            val target = url(short, conv.socketPath!!)

            // A socket that only listens: cut at a tick after exp.
            val token = a.accessToken()
            val exp = assertNotNull(CredentialExpiry.Jwt.expiresAt(token), "the access token carries exp")
            val socket = assertIs<SocketOpen.Opened>(open(target, token)).socket
            socket.send(RealtimeWire.hello(conv.streamKey!!, 0))
            val (frames, closed) = socket.readUntil(20.seconds) { false }
            val closedAt = Clock.System.now()
            socket.close()
            fact("listening socket, token exp $exp: close $closed at exp${signed(closedAt - exp)}; frames ${frames.map { it.type }}")
            assertEquals(CloseCodes.UNAUTHENTICATED, closed?.code, "close code a server-initiated 4401 surfaces as on $ENGINE")
            assertTrue(closedAt >= exp, "closed before exp")
            // The server checks exp after each sleep of its heartbeat loop: HEARTBEAT_S (2 s), then the pong
            // window HEARTBEAT_TIMEOUT_S (10 s), in turn; the first check after exp closes, so at most 10 s here
            // (25 s with the defaults 25 / 10).
            assertTrue(closedAt - exp < 11.seconds, "closed ${closedAt - exp} after exp; the checks are at most 10 s apart")

            // The reconnect with the expired token is refused before accept.
            val again = open(target, token)
            fact("reconnect with the expired token: $again")
            assertEquals(SocketOpen.Rejected(403), again)

            // A frame sent after exp is not processed: the send is never stored.
            val bToken = b.accessToken()
            val bExp = assertNotNull(CredentialExpiry.Jwt.expiresAt(bToken))
            val writer = assertIs<SocketOpen.Opened>(open(target, bToken)).socket
            writer.send(RealtimeWire.hello(conv.streamKey!!, 0))
            writer.readUntil(10.seconds) { it.type == ChatWire.ServerFrames.REPLAY_DONE }
            val wait = bExp - Clock.System.now() + 100.milliseconds
            if (wait.isPositive()) kotlinx.coroutines.delay(wait)
            val late = kotlin.uuid.Uuid.random().toString()
            val sentAfterExp = writer.send(
                RealtimeWire.encode(
                    ChatWire.ClientFrames.SEND,
                    strict.encodeToJsonElement(ClientSendPayload.serializer(), ClientSendPayload(body = "after exp", clientMsgId = late)).jsonObject,
                    conv.streamKey,
                ),
            )
            val (answer, lateClose) = writer.readUntil(10.seconds) { false }
            writer.close()
            val history = a.api.listConversationsMessages(conv.id).ok("history").items
            fact("send frame after exp (written=$sentAfterExp): frames ${answer.map { it.type }}, close $lateClose; stored=${history.any { it.clientMsgId == late }}")
            assertEquals(CloseCodes.UNAUTHENTICATED, lateClose?.code)
            assertTrue(answer.none { it.type == ChatWire.ServerFrames.LIVE }, "a frame after exp was processed")
            assertTrue(history.none { it.clientMsgId == late }, "a send after exp was stored")
        }
    }

    /**
     * Renewal off (the reactive path alone): the server cuts the thread's socket with 4401, the client
     * spends one refresh through the session, reconnects with `hello{cursor}` and is Live again; a message
     * the other person sends while it is cut arrives exactly once.
     */
    @Test
    fun aCutExpiredSocketRefreshesReconnectsAndLosesNoMessage() = e2e {
        val short = Stand.shortBaseUrl ?: run {
            fact("SKIPPED: -Pstapel.e2e.shortBaseUrl not given")
            return@e2e
        }
        withDevices(2, baseUrl = short, renewal = false) { (a, b) ->
            val conv = a.directWith(b)
            val target = url(short, conv.socketPath!!)
            val tb = b.chat.thread(conv.id)
            tb.open().ok("open")
            tb.state.await { it.stream?.state == StreamState.Live }
            a.post(conv.id, "before the cut")
            val held = tb.state.await { s -> s.messages.any { it.body == "before the cut" } }.messages.maxOf { it.revSeq }

            val cut = b.sockets.seen.await(15.seconds) { seen -> seen.any { it is Seen.Closed } }.filterIsInstance<Seen.Closed>().first()
            val cutAt = Clock.System.now()
            a.post(conv.id, "while cut")
            val back = tb.state.await { s -> s.stream?.state == StreamState.Live && s.messages.any { it.body == "while cut" } }
            val hellos = b.sockets.seen.value.filterIsInstance<Seen.Sent>().filter { it.url == target }
                .mapNotNull { RealtimeWire.decode(it.text) }.filter { it.type == "hello" }
                .map { it.payload["last_seq"]?.jsonPrimitive?.content?.toLong() }
            val opens = b.sockets.seen.value.count { it is Seen.Opened && it.url == target }
            fact(
                "reactive: cut $cut, refreshes=${b.socketAuth.refreshes}, opens=$opens, hellos=$hellos (held $held), " +
                    "Live again ${Clock.System.now() - cutAt} after the cut",
            )
            assertEquals(CloseCodes.UNAUTHENTICATED, cut.code, "the cut's close code on $ENGINE")
            assertEquals(1, b.socketAuth.refreshes, "one refresh for the 4401")
            assertEquals(2, opens)
            assertEquals(held, hellos.last(), "the reconnect said hello with the last seen seq")
            assertEquals(1, back.messages.count { it.body == "while cut" }, "the message sent while cut arrives exactly once")
            assertEquals(1, back.messages.count { it.body == "before the cut" })
            tb.close()
        }
    }

    /**
     * Renewal on (the default): the thread's socket is renewed ahead of every 5-second token for four
     * lifetimes; the server never closes it with 4401, the stream never leaves Live, and every message the
     * other person sends meanwhile arrives exactly once.
     */
    @Test
    fun withRenewalAnOpenThreadOutlivesSeveralTokensWithoutA4401() = e2e {
        val short = Stand.shortBaseUrl ?: run {
            fact("SKIPPED: -Pstapel.e2e.shortBaseUrl not given")
            return@e2e
        }
        withDevices(2, baseUrl = short) { (a, b) ->
            val conv = a.directWith(b)
            val target = url(short, conv.socketPath!!)
            val tb = b.chat.thread(conv.id)
            tb.open().ok("open")
            tb.state.await { it.stream?.state == StreamState.Live }
            val states = mutableListOf<StreamState?>()
            val watcher = b.scope.launch { tb.state.collect { s -> if (states.lastOrNull() != s.stream?.state) states += s.stream?.state } }
            val started = Clock.System.now()
            val bodies = (1..8).map { "renewal $it" }
            for (body in bodies) {
                kotlinx.coroutines.delay(2500.milliseconds)
                a.post(conv.id, body)
            }
            val done = tb.state.await { s -> bodies.all { body -> s.messages.any { it.body == body } } }
            kotlinx.coroutines.delay(1.seconds)
            watcher.cancel()
            val seen = b.sockets.seen.value.filter { it.url == target }
            val closes = seen.filterIsInstance<Seen.Closed>()
            val opens = seen.count { it is Seen.Opened }
            fact(
                "renewal over ${Clock.System.now() - started}: opens=$opens, refreshes=${b.socketAuth.refreshes}, " +
                    "server closes $closes, stream states $states",
            )
            assertTrue(closes.none { it.code == CloseCodes.UNAUTHENTICATED }, "the server cut a socket with 4401: $closes")
            assertTrue(opens >= 5, "four lifetimes need at least four renewals, saw ${opens - 1}")
            assertEquals(listOf<StreamState?>(StreamState.Live), states.distinct(), "the stream left Live")
            bodies.forEach { body -> assertEquals(1, done.messages.count { it.body == body }, "'$body' exactly once") }
            tb.close()
        }
    }

    private suspend fun Device.post(conversationId: String, body: String) {
        api.createConversationsMessages(conversationId, SendMessageRequest(body = body, clientMsgId = kotlin.uuid.Uuid.random().toString()))
            .ok("$name: send '$body'")
    }

    private fun signed(d: Duration): String = if (d.isNegative()) " $d" else " +$d"

    @Test
    fun wireShapesDecodeAsDeclared() = e2e {
        // The generated socket payloads (from the pinned wire.json) against what the server actually sends:
        // the live payload has exactly the declared keys and decodes strictly (no unknown key, every
        // required key present with its declared type).
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val socket = assertIs<SocketOpen.Opened>(open(url(b.baseUrl, conv.socketPath!!), b.accessToken())).socket
            socket.send(RealtimeWire.hello(conv.streamKey!!, 0))
            socket.readUntil(10.seconds) { it.type == ChatWire.ServerFrames.REPLAY_DONE }
            val sent = kotlin.uuid.Uuid.random().toString()
            a.api.createConversationsMessages(conv.id, stapel.chat.api.model.SendMessageRequest(body = "shape", clientMsgId = sent))
                .ok("send")
            val (frames, _) = socket.readUntil(10.seconds) { it.type == ChatWire.ServerFrames.LIVE }
            socket.close()
            val live = frames.last { it.type == ChatWire.ServerFrames.LIVE }
            fact("live payload keys: ${live.payload.keys.sorted()}")
            val descriptor = MessagePayload.serializer().descriptor
            val declared = (0 until descriptor.elementsCount).map { descriptor.getElementName(it) }.toSet()
            assertEquals(declared, live.payload.keys, "live payload keys vs wire.json's message")
            val message = strict.decodeFromJsonElement(MessagePayload.serializer(), live.payload)
            assertEquals(sent, message.clientMsgId)
            // The envelope seq of a journal frame is the row's rev_seq (the resume cursor), not its seq.
            assertEquals(live.envelopeSeq, message.revSeq)
        }
    }

    @Test
    fun aRefusedSocketSendEchoesItsClientMsgId() = e2e {
        // stapel-chat 0.14: an error frame answering a send carries that send's client_msg_id (null when
        // the send carried none), so a client can match the refusal to its outbox entry.
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val socket = assertIs<SocketOpen.Opened>(open(url(a.baseUrl, conv.socketPath!!), a.accessToken())).socket
            socket.send(RealtimeWire.hello(conv.streamKey!!, 0))
            socket.readUntil(10.seconds) { it.type == ChatWire.ServerFrames.REPLAY_DONE }
            val id = kotlin.uuid.Uuid.random().toString()
            val empty = ClientSendPayload(body = "", clientMsgId = id)
            socket.send(RealtimeWire.encode(ChatWire.ClientFrames.SEND, strict.encodeToJsonElement(ClientSendPayload.serializer(), empty).jsonObject, conv.streamKey))
            val (frames, closed) = socket.readUntil(10.seconds) { it.type == ChatWire.ServerFrames.ERROR }
            socket.send(RealtimeWire.encode(ChatWire.ClientFrames.SEND, JsonObject(mapOf("body" to JsonPrimitive(""))), conv.streamKey))
            val (anonymous, _) = socket.readUntil(10.seconds) { it.type == ChatWire.ServerFrames.ERROR }
            socket.close()
            assertEquals(null, closed, "a refused send leaves the socket open")
            val error = frames.last { it.type == ChatWire.ServerFrames.ERROR }
            fact("refused send: ${error.payload}")
            val refusal = strict.decodeFromJsonElement(ErrorSendPayload.serializer(), error.payload)
            assertEquals(ChatWire.Errors.EMPTY, refusal.code)
            assertEquals(id, refusal.clientMsgId)
            val none = anonymous.last { it.type == ChatWire.ServerFrames.ERROR }
            assertTrue("client_msg_id" in none.payload.keys, "the key is always present on a send's error")
            assertEquals(null, strict.decodeFromJsonElement(ErrorSendPayload.serializer(), none.payload).clientMsgId)
        }
    }

    private companion object {
        /** No unknown keys, nulls as sent: the decoder that proves a payload is exactly the declared one. */
        val strict: Json = Json { ignoreUnknownKeys = false; explicitNulls = false }
    }
}
