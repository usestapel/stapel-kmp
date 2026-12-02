package stapel.chat.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.api.model.MessageResponse
import kotlin.time.Instant

/**
 * One message as this library holds it, from the REST history or a socket journal frame (the two carry
 * the same shape under different id names: `id` over REST, `message_id` on the socket).
 *
 * @property id the message id; a client upserts by it.
 * @property conversationId the conversation.
 * @property senderId the author, or null for a system line.
 * @property seq the message's place in the thread: the sort key, allocated once, never changes.
 * @property revSeq its place in the revision journal: re-allocated on every edit and delete.
 * @property kind `text` or `system` (a system line's [body] is a marker key, not a sentence).
 * @property body the text.
 * @property replyTo the id of the message replied to, or null.
 * @property attachments render metadata per attachment (`preview_b64`, `aspect`, `duration_ms`, …).
 * @property clientMsgId the sender's idempotency key, echoed back so an optimistic bubble is reconciled.
 * @property edited whether it was edited.
 * @property editedAt when it was last edited.
 * @property deleted a tombstone: the id to purge.
 * @property deletedAt when it was deleted.
 * @property createdAt when it was posted.
 */
@Serializable
public data class ChatMessage(
    val id: String,
    val conversationId: String,
    val senderId: String?,
    val seq: Long,
    val revSeq: Long,
    val kind: String,
    val body: String,
    val replyTo: String? = null,
    val attachments: List<AttachmentResponse> = emptyList(),
    val clientMsgId: String? = null,
    val edited: Boolean = false,
    val editedAt: Instant? = null,
    val deleted: Boolean = false,
    val deletedAt: Instant? = null,
    val createdAt: Instant,
)

/** The REST message as a [ChatMessage]. */
public fun MessageResponse.toChatMessage(): ChatMessage = ChatMessage(
    id = id,
    conversationId = conversationId,
    senderId = senderId,
    seq = seq.toLong(),
    revSeq = revSeq.toLong(),
    kind = kind,
    body = body,
    replyTo = replyTo,
    attachments = attachments.orEmpty(),
    clientMsgId = clientMsgId,
    edited = edited == true,
    editedAt = editedAt,
    deleted = deleted == true,
    deletedAt = deletedAt,
    createdAt = createdAt,
)

/**
 * A message the person sent that the server has not confirmed yet: the optimistic bubble. Kept in the
 * outbox (durable when the cache is) until the committed row with the same [clientMsgId] arrives, over the
 * REST answer or the socket echo, whichever is first.
 *
 * @property clientMsgId the idempotency key: a retry after a dropped connection returns the first row.
 * @property conversationId the conversation.
 * @property body the text.
 * @property replyTo the id replied to, or null.
 * @property attachments attachment descriptors as the send endpoint takes them (`{key, type, …}`).
 * @property createdAt when it was composed, on this device's clock (display order of pending bubbles).
 * @property failure the error code of a refusal that retrying will not change (too long, not a
 *   participant, …): the REST error code (`error.400.…`) when the send endpoint refused it, the socket
 *   error code (`too_long`, `send_refused`, …) when an `error` frame carrying this [clientMsgId] did; null
 *   while it is waiting to be sent.
 */
@Serializable
public data class OutboxEntry(
    val clientMsgId: String,
    val conversationId: String,
    val body: String,
    val replyTo: String? = null,
    val attachments: List<JsonElement> = emptyList(),
    val createdAt: Instant,
    val failure: String? = null,
)

/**
 * Someone else's live activity in the open thread (`typing`, `recording_audio`, … — an open registry).
 *
 * @property userId who.
 * @property state the activity name.
 * @property until when it lapses on its own (the server's `ttl_s`): there is no "stopped typing" event.
 */
public data class Activity(
    val userId: String,
    val state: String,
    val until: Instant,
)
