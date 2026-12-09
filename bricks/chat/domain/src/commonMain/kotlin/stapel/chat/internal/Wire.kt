package stapel.chat.internal

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.api.wire.ErrorSendPayload
import stapel.chat.api.wire.MessagePayload
import stapel.chat.model.ChatMessage

/**
 * Reading and writing the socket payloads. Their types (`stapel.chat.api.wire`) are generated from the
 * pinned `contracts/chat/wire.json`; this object only decodes them tolerantly (an undecodable frame is
 * dropped, never thrown into the realtime client) and maps a message onto [ChatMessage].
 */
internal object ChatSocket {
    val json: Json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    fun <T> decode(payload: JsonObject, serializer: KSerializer<T>): T? = try {
        json.decodeFromJsonElement(serializer, payload)
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    fun <T> encode(serializer: KSerializer<T>, value: T): JsonObject = json.encodeToJsonElement(serializer, value).jsonObject

    /** A `replay` / `live` payload (or `chat.inbox`'s `message`) as a [ChatMessage], or null when it does not decode. */
    fun message(payload: JsonObject): ChatMessage? = decode(payload, MessagePayload.serializer())?.let { message(it) }

    /** [payload] as a [ChatMessage], or null when one of its attachments is not a render descriptor. */
    fun message(payload: MessagePayload): ChatMessage? = try {
        payload.toChatMessage()
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /**
     * The `client_msg_id` of an `error` frame that answers a `send`, with its code; null for any other
     * error (which carries no `client_msg_id`, or a null one).
     */
    fun sendRefusal(payload: JsonObject): ErrorSendPayload? =
        decode(payload, ErrorSendPayload.serializer())?.takeIf { it.clientMsgId != null }
}

/** The socket message as a [ChatMessage]; attachments are REST's `AttachmentResponse` descriptors. */
internal fun MessagePayload.toChatMessage(): ChatMessage = ChatMessage(
    id = messageId,
    conversationId = conversationId,
    senderId = senderId,
    seq = seq,
    revSeq = revSeq,
    kind = kind,
    body = if (hidden) "" else body,
    replyTo = replyTo,
    attachments = if (hidden) emptyList() else attachments.map { ChatSocket.json.decodeFromJsonElement(AttachmentResponse.serializer(), it) },
    clientMsgId = clientMsgId,
    edited = edited,
    editedAt = editedAt,
    deleted = deleted,
    deletedAt = deletedAt,
    createdAt = createdAt,
    hidden = hidden,
    hiddenAt = hiddenAt,
    movedTo = movedTo,
    movedFrom = movedFrom,
)
