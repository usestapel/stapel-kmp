package stapel.chat.e2e

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.chat.api.wire.ChatWire
import stapel.chat.api.wire.ClientSendPayload
import stapel.chat.api.wire.ErrorSendPayload
import stapel.chat.api.wire.MessagePayload
import stapel.realtime.CloseCodes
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
import kotlin.time.Duration.Companion.seconds

/**
 * What the platform engine itself observes against the real server: the handshake with and without a
 * credential, the close codes an accepted socket receives, and how the realtime client classifies each.
 */
class TransportFactsTest {
    private fun url(baseUrl: String, path: String) = socketUrl(baseUrl, path)

    private suspend fun open(url: String, token: String?): SocketOpen =
        platformRealtimeTransport().open(SocketRequest(url, if (token != null) mapOf("Authorization" to "Bearer $token") else emptyMap()))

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
        RealtimeClient(RealtimeDependencies(RecordingTransport(), auth, device.scope, Clock.System, Random(1)))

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
            val client = RealtimeClient(RealtimeDependencies(b.sockets, auth, b.scope, Clock.System, Random(2)))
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
     * The backend half of "4401 on an accepted socket when the token expires": stapel-realtime's heartbeat
     * reads `scope["stapel_claims"]["exp"]`, but stapel-core 0.99.5's `jwt_provider.validate_token` returns
     * the user claims without `exp`/`iat`, so the check never fires and an accepted socket outlives its
     * token. This test pins what the server does today; when it starts closing 4401, it fails and must be
     * turned into the positive assertion (the client's 4401 path is unit-tested in stapel-realtime).
     */
    @Test
    fun serverDoesNotYetCloseAnAcceptedSocketWhoseTokenExpired() = e2e {
        val short = Stand.shortBaseUrl ?: run {
            fact("SKIPPED: -Pstapel.e2e.shortBaseUrl not given")
            return@e2e
        }
        withDevices(2, baseUrl = short) { (a, b) ->
            val conv = a.directWith(b)
            val socket = assertIs<SocketOpen.Opened>(open(url(short, conv.socketPath!!), a.accessToken())).socket
            socket.send(RealtimeWire.hello(conv.streamKey!!, 0))
            // Token 5 s, heartbeat every 2 s + 10 s pong window: an expiry close would land by ~14 s.
            val (frames, closed) = socket.readUntil(20.seconds) { false }
            socket.close()
            fact("accepted socket past its 5 s token: frames ${frames.map { it.type }}; close $closed")
            assertTrue(frames.count { it.type == "ping" } >= 2, "the server heartbeat ran")
            assertEquals(null, closed, "the server now closes on expiry: flip this test to assert 4401")
        }
    }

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
