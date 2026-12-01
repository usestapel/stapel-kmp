package stapel.chat.internal

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.model.ChatMessage
import kotlin.time.Instant

/**
 * The socket shapes of stapel-chat 0.13.0 (`realtime.message_payload` and the `broadcast_*` signals).
 * They are not part of the pinned OpenAPI contract (it describes REST only), so they are written here by
 * hand from the backend's wire documentation and pinned by `SocketPayloadTest`.
 */
internal object ChatWire {
    val json: Json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    const val SIGNAL_READ: String = "chat.read"
    const val SIGNAL_DELIVERED: String = "chat.delivered"
    const val SIGNAL_ACTIVITY: String = "chat.activity"
    const val SIGNAL_PRESENCE: String = "chat.presence.changed"
    const val SIGNAL_INBOX: String = "chat.inbox"
    const val SIGNAL_CLEARED: String = "chat.conversation.cleared"

    fun conversationStream(conversationId: String): String = "chat:conv:$conversationId"

    fun userStream(userId: String): String = "chat:user:$userId"

    fun message(payload: JsonObject): ChatMessage? = try {
        json.decodeFromJsonElement(SocketMessage.serializer(), payload).toChatMessage()
    } catch (e: kotlinx.serialization.SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    inline fun <reified T> decode(payload: JsonObject, serializer: kotlinx.serialization.KSerializer<T>): T? = try {
        json.decodeFromJsonElement(serializer, payload)
    } catch (e: kotlinx.serialization.SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}

@Serializable
internal class SocketMessage(
    @SerialName("message_id") val messageId: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String? = null,
    @SerialName("seq") val seq: Long,
    @SerialName("rev_seq") val revSeq: Long,
    @SerialName("kind") val kind: String,
    @SerialName("body") val body: String = "",
    @SerialName("reply_to") val replyTo: String? = null,
    @SerialName("attachments") val attachments: List<AttachmentResponse> = emptyList(),
    @SerialName("client_msg_id") val clientMsgId: String? = null,
    @SerialName("edited") val edited: Boolean = false,
    @SerialName("edited_at") val editedAt: Instant? = null,
    @SerialName("deleted") val deleted: Boolean = false,
    @SerialName("deleted_at") val deletedAt: Instant? = null,
    @SerialName("created_at") val createdAt: Instant,
) {
    fun toChatMessage(): ChatMessage = ChatMessage(
        id = messageId, conversationId = conversationId, senderId = senderId, seq = seq, revSeq = revSeq, kind = kind,
        body = body, replyTo = replyTo, attachments = attachments, clientMsgId = clientMsgId, edited = edited,
        editedAt = editedAt, deleted = deleted, deletedAt = deletedAt, createdAt = createdAt,
    )
}

@Serializable
internal class ReadSignal(
    @SerialName("user_id") val userId: String,
    @SerialName("last_read_seq") val lastReadSeq: Long,
)

@Serializable
internal class DeliveredSignal(
    @SerialName("user_id") val userId: String,
    @SerialName("last_delivered_seq") val lastDeliveredSeq: Long,
)

@Serializable
internal class ActivitySignal(
    @SerialName("user_id") val userId: String,
    @SerialName("state") val state: String,
    @SerialName("ttl_s") val ttlSeconds: Long = 0,
)

@Serializable
internal class PresenceSignal(
    @SerialName("user_id") val userId: String,
    @SerialName("online") val online: Boolean,
    @SerialName("last_seen_at") val lastSeenAt: Instant? = null,
    @SerialName("online_until") val onlineUntil: Instant? = null,
)

@Serializable
internal class InboxSignal(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("last_seq") val lastSeq: Long = 0,
    @SerialName("message") val message: JsonObject? = null,
)
