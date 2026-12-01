package stapel.realtime.testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.realtime.RealtimeFrame
import stapel.realtime.RealtimeSocket
import stapel.realtime.RealtimeTransport
import stapel.realtime.RealtimeWire
import stapel.realtime.SocketEvent
import stapel.realtime.SocketOpen
import stapel.realtime.SocketRequest

/**
 * The server side of the realtime wire, scripted by a test. Every [open] parks until the test takes the
 * attempt with [nextConnection] and answers it ([FakeConnection.accept], [FakeConnection.reject],
 * [FakeConnection.fail]); an accepted connection is then driven frame by frame.
 *
 * ```kotlin
 * val server = FakeRealtimeServer()
 * val client = RealtimeClient(RealtimeDependencies(server, auth, backgroundScope, clock, Random(1)))
 * client.subscribe("chat:conv:7", "wss://host/ws/chat/7") { frames += it }
 * val c = server.nextConnection().accept()
 * assertEquals(0, c.awaitHello())
 * c.push(ServerFrames.welcome("chat:conv:7", serverSeq = 3))
 * ```
 */
public class FakeRealtimeServer : RealtimeTransport {
    private val attempts = Channel<FakeConnection>(Channel.UNLIMITED)
    private val all = mutableListOf<FakeConnection>()

    /** Every connection attempt so far, in order. */
    public val connections: List<FakeConnection> get() = all.toList()

    /** Parks until the test answers this attempt through [nextConnection]. */
    override suspend fun open(request: SocketRequest): SocketOpen {
        val connection = FakeConnection(request)
        all += connection
        attempts.send(connection)
        return connection.answer.await()
    }

    /** The next connection attempt (suspends until the client makes one). */
    public suspend fun nextConnection(): FakeConnection = attempts.receive()

    /** An attempt already made and not yet taken, or null. */
    public fun pendingConnection(): FakeConnection? = attempts.tryReceive().getOrNull()
}

/** One connection attempt and, once accepted, its socket. */
public class FakeConnection internal constructor(
    /** The handshake the client made (URL and headers, including `Authorization`). */
    public val request: SocketRequest,
) {
    internal val answer = CompletableDeferred<SocketOpen>()
    private val inbound = Channel<SocketEvent>(Channel.UNLIMITED)
    private val outbound = Channel<String>(Channel.UNLIMITED)
    private val sentLog = mutableListOf<String>()
    private var closedByServer = false

    /** True once the client closed this socket. */
    public var closedByClient: Boolean = false
        private set

    /** Every text frame the client sent on this socket, in order. */
    public val sent: List<String> get() = sentLog.toList()

    /** The bearer token of the handshake, or null. */
    public val bearer: String? get() = request.headers["Authorization"]?.removePrefix("Bearer ")

    /** Completes the upgrade. */
    public fun accept(): FakeConnection {
        answer.complete(SocketOpen.Opened(Socket()))
        return this
    }

    /** Refuses the upgrade with an HTTP [status] (a backend closing before `accept`). */
    public fun reject(status: Int = 403) {
        answer.complete(SocketOpen.Rejected(status))
    }

    /** Fails the connect without an answer (network down). */
    public fun fail() {
        answer.complete(SocketOpen.Failed("fake network failure"))
    }

    /** Pushes one raw text message to the client. */
    public fun push(text: String) {
        inbound.trySend(SocketEvent.Text(text))
    }

    /** Closes the socket from the server side with [code] (null = the connection died with no close frame). */
    public fun close(code: Int?, reason: String? = null) {
        if (closedByServer) return
        closedByServer = true
        inbound.trySend(SocketEvent.Closed(code, reason))
    }

    /** The next frame the client sends, decoded. */
    public suspend fun awaitFrame(): RealtimeFrame {
        val text = outbound.receive()
        return requireNotNull(RealtimeWire.decode(text)) { "client sent a non-envelope frame: $text" }
    }

    /** The next client frame, which must be `hello`; returns its `last_seq`. */
    public suspend fun awaitHello(): Long {
        val frame = awaitFrame()
        check(frame.type == "hello") { "expected hello, got ${frame.type}" }
        return (frame.payload["last_seq"] as JsonPrimitive).content.toLong()
    }

    /** A client frame that is already sent and not yet awaited, or null. */
    public fun pendingFrame(): RealtimeFrame? = outbound.tryReceive().getOrNull()?.let(RealtimeWire::decode)

    private inner class Socket : RealtimeSocket {
        override suspend fun receive(): SocketEvent = inbound.receive()

        override suspend fun send(text: String): Boolean {
            if (closedByClient || closedByServer) return false
            sentLog += text
            outbound.trySend(text)
            return true
        }

        override suspend fun close() {
            closedByClient = true
        }
    }
}

/** Builders of server frames, as the backend substrate writes them. */
public object ServerFrames {
    private fun frame(type: String, stream: String, payload: JsonObject, seq: Long? = null): String {
        if (seq == null) return RealtimeWire.encode(type, payload, stream)
        val base = RealtimeWire.decode(RealtimeWire.encode(type, payload, stream))!!
        return JsonObject(
            mapOf(
                "v" to JsonPrimitive(1),
                "type" to JsonPrimitive(base.type),
                "stream" to JsonPrimitive(stream),
                "payload" to payload,
                "seq" to JsonPrimitive(seq),
            ),
        ).toString()
    }

    private fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(
        pairs.associate { (k, v) ->
            k to when (v) {
                null -> kotlinx.serialization.json.JsonNull
                is Number -> JsonPrimitive(v)
                is Boolean -> JsonPrimitive(v)
                is String -> JsonPrimitive(v)
                is JsonObject -> v
                else -> error("unsupported value $v")
            }
        },
    )

    /** `welcome{server_seq}` of a resumable stream. */
    public fun welcome(stream: String, serverSeq: Long): String = frame("welcome", stream, obj("server_seq" to serverSeq))

    /** `welcome{ephemeral: true}` of an ephemeral stream. */
    public fun welcomeEphemeral(stream: String): String = frame("welcome", stream, obj("ephemeral" to true))

    /** A replayed journal row at envelope [seq]. */
    public fun replay(stream: String, seq: Long, payload: JsonObject): String = frame("replay", stream, payload, seq)

    /** `replay_done{up_to_seq}`. */
    public fun replayDone(stream: String, upToSeq: Long): String = frame("replay_done", stream, obj("up_to_seq" to upToSeq))

    /** A live journal row at envelope [seq]. */
    public fun live(stream: String, seq: Long, payload: JsonObject): String = frame("live", stream, payload, seq)

    /** `resync{gap, window, server_seq}`. */
    public fun resync(stream: String, gap: Long, window: Long, serverSeq: Long): String =
        frame("resync", stream, obj("gap" to gap, "window" to window, "server_seq" to serverSeq))

    /** `kick{reason}` (a close 4410 follows on the backend). */
    public fun kick(stream: String, reason: String): String = frame("kick", stream, obj("reason" to reason))

    /** `error{code, message}`. */
    public fun error(stream: String, code: String, message: String = code): String =
        frame("error", stream, obj("code" to code, "message" to message))

    /** The server heartbeat. */
    public fun ping(stream: String): String = frame("ping", stream, JsonObject(emptyMap()))

    /** A module signal (no `seq`), e.g. `chat.activity`. */
    public fun signal(stream: String, type: String, payload: JsonObject): String = frame(type, stream, payload)
}
