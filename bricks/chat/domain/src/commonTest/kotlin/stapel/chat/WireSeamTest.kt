package stapel.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.api.model.MessageResponse
import stapel.chat.api.wire.ChatWire
import stapel.chat.api.wire.MessagePayload
import stapel.chat.internal.ChatSocket
import stapel.chat.model.ChatMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The seam between the socket message (generated from `wire.json`) and the REST message (generated from
 * `schema.json`): one [ChatMessage] holds both, so the two contracts must name the same fields once the
 * wire's own `rest_differences` are applied, and the mapping must carry every field.
 */
class WireSeamTest {
    private fun names(d: kotlinx.serialization.descriptors.SerialDescriptor): Set<String> =
        (0 until d.elementsCount).map { d.getElementName(it) }.toSet()

    @Test
    fun theSocketMessageAndTheRestMessageNameTheSameFields() {
        val socket = names(MessagePayload.serializer().descriptor).map { ChatWire.restRenamed[it] ?: it }.toSet()
        val rest = names(MessageResponse.serializer().descriptor)
        assertEquals(emptySet(), socket - rest, "on the socket only")
        assertEquals(emptySet(), rest - socket, "in REST only")
    }

    @Test
    fun everySocketFieldReachesTheChatMessage() {
        val attachment = JsonObject(mapOf("key" to JsonPrimitive("image/abc"), "type" to JsonPrimitive("image"), "href" to JsonPrimitive("/a")))
        val payload = JsonObject(
            mapOf(
                "message_id" to JsonPrimitive("m1"), "conversation_id" to JsonPrimitive(CONV), "sender_id" to JsonPrimitive(PEER),
                "seq" to JsonPrimitive(3), "rev_seq" to JsonPrimitive(7), "kind" to JsonPrimitive("text"), "body" to JsonPrimitive("b"),
                "reply_to" to JsonPrimitive("m0"), "attachments" to JsonArray(listOf(attachment)), "client_msg_id" to JsonPrimitive("c-1"),
                "edited" to JsonPrimitive(true), "edited_at" to JsonPrimitive("2026-08-24T10:01:00Z"),
                "deleted" to JsonPrimitive(false), "deleted_at" to JsonPrimitive("2026-08-24T10:02:00Z"),
                "created_at" to JsonPrimitive("2026-08-24T10:00:00Z"),
                "hidden" to JsonPrimitive(false), "hidden_at" to JsonNull,
                // Always empty on the socket (moderators read them over REST): nothing to carry.
                "hidden_by" to JsonPrimitive(""), "hide_reason" to JsonPrimitive(""),
                "moved_from" to JsonPrimitive("m9"), "moved_to" to JsonNull,
                "reply_preview" to JsonNull,
            ),
        )
        assertEquals(names(MessagePayload.serializer().descriptor), payload.keys, "the fixture sets every declared field")
        val expected = ChatMessage(
            id = "m1", conversationId = CONV, senderId = PEER, seq = 3, revSeq = 7, kind = "text", body = "b", replyTo = "m0",
            attachments = listOf(AttachmentResponse(key = "image/abc", type = "image", href = "/a")), clientMsgId = "c-1",
            edited = true, editedAt = Instant.parse("2026-08-24T10:01:00Z"), deleted = false,
            deletedAt = Instant.parse("2026-08-24T10:02:00Z"), createdAt = T0, movedFrom = "m9",
        )
        assertEquals(expected, ChatSocket.message(payload))

        // A hidden one: the flag and its time reach the message; content never does.
        val hidden = JsonObject(payload + mapOf("hidden" to JsonPrimitive(true), "hidden_at" to JsonPrimitive("2026-08-24T10:03:00Z")))
        assertEquals(
            expected.copy(body = "", attachments = emptyList(), hidden = true, hiddenAt = Instant.parse("2026-08-24T10:03:00Z")),
            ChatSocket.message(hidden),
        )
    }
}
