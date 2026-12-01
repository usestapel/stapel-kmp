package stapel.realtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Names of the realtime wire envelope v1, mirrored from the backend substrate (`stapel_realtime.envelope`)
 * and the web client (`@stapel/realtime` `frames.ts`).
 *
 * Every frame, both directions: `{"v": 1, "type": "<name>", "stream": "<key>", "payload": {…}, "seq": 42}`.
 * `seq` is present on journal frames only (`replay`, `live`); a frame whose type the protocol does not own
 * is a module signal (`chat.read`) and never carries one.
 */
public object RealtimeProtocol {
    /** Envelope version carried by every frame. */
    public const val WIRE_VERSION: Int = 1

    /** Client → server: subscribe or resume a stream, payload `{last_seq}`. */
    public const val HELLO: String = "hello"

    /** Heartbeat probe, either direction. */
    public const val PING: String = "ping"

    /** Heartbeat answer, either direction. */
    public const val PONG: String = "pong"

    /** Server → client: the stream is accepted; `{server_seq}` (resumable) or `{ephemeral: true}`. */
    public const val WELCOME: String = "welcome"

    /** A journal row replayed after a `hello` (carries `seq`). */
    public const val REPLAY: String = "replay"

    /** The replay is complete, `{up_to_seq}`; the stream is live from here. */
    public const val REPLAY_DONE: String = "replay_done"

    /** A journal row committed while connected (carries `seq`). */
    public const val LIVE: String = "live"

    /** Reserved by the protocol and never emitted: no signal may claim the name. */
    public const val EPHEMERAL: String = "ephemeral"

    /** The resume gap is wider than the server's replay window, `{gap, window, server_seq}`; not an error. */
    public const val RESYNC: String = "resync"

    /** Rights withdrawn, `{reason}`; a close 4410 follows. */
    public const val KICK: String = "kick"

    /** A refused frame, `{code, message}`; the socket stays open unless a close follows. */
    public const val ERROR: String = "error"

    /** `error` code: the frame was not a v1 envelope. */
    public const val ERROR_BAD_ENVELOPE: String = "bad_envelope"

    /** `error` code: a client frame type the consumer does not accept. */
    public const val ERROR_BAD_TYPE: String = "bad_type"

    /** `error` code: re-authorization failed on an accepted socket; a 4403 follows. */
    public const val ERROR_UNAUTHORIZED: String = "unauthorized"

    /** Every frame type the protocol owns; any other type is a module signal. */
    public val PROTOCOL_FRAME_TYPES: Set<String> =
        setOf(HELLO, PING, PONG, WELCOME, REPLAY, REPLAY_DONE, LIVE, EPHEMERAL, RESYNC, KICK, ERROR)
}

/**
 * One decoded inbound envelope.
 *
 * The two sequences are different numbers with the same name on the wire, so this type never exposes a
 * field called `seq`: [envelopeSeq] is the module's revision journal position (the resume cursor handed back
 * in `hello{last_seq}`), [payloadSeq] is the row's place in its own ordering (a message's position in a
 * thread, the sort key). An edit or a tombstone re-arrives with its existing [payloadSeq] and a new
 * [envelopeSeq].
 *
 * @property type protocol name (`live`) or the signal's own name (`chat.activity`).
 * @property stream the stream key this frame belongs to; null only from a server that omitted it.
 * @property payload the frame payload (an empty object when the frame had none).
 * @property envelopeSeq the resume cursor; null on ephemeral frames.
 */
public class RealtimeFrame(
    public val type: String,
    public val stream: String?,
    public val payload: JsonObject,
    public val envelopeSeq: Long?,
) {
    /** `payload.seq`: the module's ordering key inside the stream, or null when the payload has none. */
    public val payloadSeq: Long? get() = readLong(payload["seq"])

    /** True for journal frames: the structural difference is that [envelopeSeq] is present. */
    public val journal: Boolean get() = envelopeSeq != null

    /** True when the protocol does not own [type]: a module signal. */
    public val signal: Boolean get() = type !in RealtimeProtocol.PROTOCOL_FRAME_TYPES

    /** Debug form (payloads may hold message bodies, so only their keys are printed). */
    override fun toString(): String = "RealtimeFrame($type, stream=$stream, seq=$envelopeSeq, keys=${payload.keys})"
}

/** Encodes and decodes wire envelope v1 frames. */
public object RealtimeWire {
    private val json: Json = Json { ignoreUnknownKeys = true }

    /**
     * Decodes one inbound text message, or returns null when it is not a v1 envelope. Null is a decision:
     * an unreadable frame must not advance any cursor, because the gap it would hide is what resuming by
     * seq exists to close. An unknown `type` decodes (a signal's type is the module's word); an unknown `v`
     * does not.
     */
    public fun decode(text: String): RealtimeFrame? {
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: kotlinx.serialization.SerializationException) {
            return null
        } catch (e: IllegalArgumentException) {
            return null
        }
        val obj = element as? JsonObject ?: return null
        val version = (obj["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        if (version != RealtimeProtocol.WIRE_VERSION.toLong()) return null
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (type.isNullOrEmpty()) return null
        val payload = when (val raw = obj["payload"]) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> raw
            else -> return null
        }
        val stream = when (val raw = obj["stream"]) {
            null, JsonNull -> null
            is JsonPrimitive -> if (raw.isString) raw.content else return null
            else -> return null
        }
        val rawSeq = obj["seq"]
        val seq = if (rawSeq == null || rawSeq == JsonNull) null else readLong(rawSeq) ?: return null
        return RealtimeFrame(type, stream, payload, seq)
    }

    /** Encodes an outbound envelope as JSON text; [stream] is written when known. */
    public fun encode(type: String, payload: JsonObject = JsonObject(emptyMap()), stream: String? = null): String {
        val fields = linkedMapOf<String, JsonElement>(
            "v" to JsonPrimitive(RealtimeProtocol.WIRE_VERSION),
            "type" to JsonPrimitive(type),
            "payload" to payload,
        )
        if (stream != null) fields["stream"] = JsonPrimitive(stream)
        return JsonObject(fields).toString()
    }

    /** The subscribe/resume frame: [lastSeq] is the highest envelope seq held (`0` = replay everything). */
    public fun hello(stream: String, lastSeq: Long): String =
        encode(RealtimeProtocol.HELLO, JsonObject(mapOf("last_seq" to JsonPrimitive(maxOf(0L, lastSeq)))), stream)

    /** The heartbeat answer; not sending it is what makes the server close 4408. */
    public fun pong(stream: String?): String = encode(RealtimeProtocol.PONG, JsonObject(emptyMap()), stream)
}

internal fun readLong(value: JsonElement?): Long? {
    val primitive = value as? JsonPrimitive ?: return null
    if (primitive == JsonNull) return null
    if (primitive.isString) return primitive.content.trim().toLongOrNull()
    if (primitive.booleanOrNull != null) return null
    return primitive.longOrNull ?: primitive.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
}
