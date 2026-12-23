package stapel.chat.e2e

import stapel.chat.api.model.CreateConversationRequestMembership
import stapel.chat.api.model.CreateConversationRequestKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.ConversationResponseState
import stapel.chat.api.model.CreateConversationRequest
import stapel.chat.api.model.HideMessageRequest
import stapel.chat.api.model.MoveMessageRequest
import stapel.chat.api.model.PatchedUpdateRoomRequest
import stapel.chat.api.model.PatchedUpdateRoomRequestState
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.api.wire.ChatWire
import stapel.chat.api.wire.MessagePayload
import stapel.chat.model.ChatKickReason
import stapel.chat.model.SendRefusal
import stapel.chat.model.ThreadAccess
import stapel.chat.model.refusal
import stapel.chat.thread.ChatThread
import stapel.chat.thread.ThreadState
import stapel.realtime.RealtimeWire
import stapel.realtime.StreamState
import stapel.realtime.socketUrl
import stapel.wire.Maybe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/**
 * stapel-chat 0.15 moderation and room lifecycle against the real backend. The stand's deployment is
 * standalone (no mandate seam), so the shipped scope provider admits every signed-in account to room
 * management and moderation (`mandate_admits`): one device hides, moves and closes, the other watches.
 */
class ModerationScenariosTest {
    private val strict = Json { ignoreUnknownKeys = false; explicitNulls = false }

    private suspend fun ChatThread.live(): ThreadState {
        open().ok("open thread")
        return state.await { it.stream?.state == StreamState.Live }
    }

    private suspend fun Device.room(title: String): ConversationResponse =
        api.createConversations(CreateConversationRequest(kind = CreateConversationRequestKind.Group, membership = CreateConversationRequestMembership.Scope, title = title)).ok("$name: create room")

    private suspend fun Device.post(conversationId: String, body: String) =
        api.createConversationsMessages(conversationId, SendMessageRequest(body = body, clientMsgId = Uuid.random().toString())).ok("$name: send '$body'")

    @Test
    fun aHiddenMessageIsAPlaceholderForReadersAndAnUnhideRestoresItAsANewRevision() = e2e {
        withDevices(2) { (a, b) ->
            val room = a.room("Moderated")
            val tb = b.chat.thread(room.id)
            tb.live()
            val sent = a.post(room.id, "something rude")
            val shown = tb.state.await { s -> s.messages.any { it.id == sent.id } }.messages.single { it.id == sent.id }

            val hidden = a.api.conversationsMessagesHide(room.id, sent.id, HideMessageRequest(reason = "e2e")).ok("hide")
            fact("hide answer (moderator's REST copy): hidden=${hidden.hidden} body='${hidden.body}' rev=${hidden.revSeq}")
            val placeholder = tb.state.await { s -> s.messages.any { it.id == sent.id && it.hidden } }.messages.single { it.id == sent.id }
            assertEquals("", placeholder.body)
            assertEquals(emptyList(), placeholder.attachments)
            assertEquals(shown.seq, placeholder.seq, "a hidden message keeps its place")
            assertTrue(placeholder.revSeq > shown.revSeq, "a hide is a new revision")
            // What the socket carried: the tombstone shape with hidden true, decoding strictly.
            val url = socketUrl(b.baseUrl, room.socketPath!!)
            val frame = b.sockets.texts(url).mapNotNull { RealtimeWire.decode(it) }
                .last { it.type == ChatWire.ServerFrames.LIVE && it.payload["message_id"]?.jsonPrimitive?.content == sent.id }
            val payload = strict.decodeFromJsonElement(MessagePayload.serializer(), frame.payload)
            fact("hide frame: hidden=${payload.hidden} body='${payload.body}' deleted=${payload.deleted} hidden_by='${payload.hiddenBy}' rev=${payload.revSeq} env=${frame.envelopeSeq}")
            assertTrue(payload.hidden)
            assertFalse(payload.deleted)

            a.api.conversationsMessagesUnhide(room.id, sent.id).ok("unhide")
            val back = tb.state.await { s -> s.messages.any { it.id == sent.id && !it.hidden } }.messages.single { it.id == sent.id }
            assertEquals("something rude", back.body)
            assertTrue(back.revSeq > placeholder.revSeq, "the unhide is applied by revision")
            assertEquals(shown.seq, back.seq)
            fact("unhide: seq=${back.seq} rev ${shown.revSeq} -> ${placeholder.revSeq} -> ${back.revSeq}")
            tb.close()
        }
    }

    @Test
    fun aMovedMessageLeavesItsRoomForGoodAndItsCopyNamesTheOriginal() = e2e {
        withDevices(2) { (a, b) ->
            val from = a.room("From")
            val to = a.room("To")
            val tb = b.chat.thread(from.id)
            tb.live()
            val sent = a.post(from.id, "wrong room")
            tb.state.await { s -> s.messages.any { it.id == sent.id } }

            val copy = a.api.conversationsMessagesMove(from.id, sent.id, MoveMessageRequest(conversationId = to.id)).ok("move")
            val after = tb.state.await { s -> sent.id in s.purged }
            assertFalse(after.messages.any { it.id == sent.id }, "purged here")
            assertEquals(sent.id, copy.movedFrom, "the copy names the original")
            assertEquals("wrong room", copy.body)
            val url = socketUrl(b.baseUrl, from.socketPath!!)
            val frame = b.sockets.texts(url).mapNotNull { RealtimeWire.decode(it) }
                .last { it.type == ChatWire.ServerFrames.LIVE && it.payload["message_id"]?.jsonPrimitive?.content == sent.id }
            val tombstone = strict.decodeFromJsonElement(MessagePayload.serializer(), frame.payload)
            fact("move frame: deleted=${tombstone.deleted} moved_to=${tombstone.movedTo} body='${tombstone.body}'")
            assertTrue(tombstone.deleted)
            assertEquals(copy.id, tombstone.movedTo)
            // A late REST page does not bring it back.
            tb.loadOlder()
            assertFalse(tb.state.value.messages.any { it.id == sent.id })
            tb.close()
        }
    }

    @Test
    fun aClosedRoomIsReadOnlyLiveAndASendIntoItFailsOnceWithItsCode() = e2e {
        withDevices(2) { (a, b) ->
            val room = a.room("Closing")
            val tb = b.chat.thread(room.id)
            tb.live()
            assertEquals(ThreadAccess.Writable, tb.state.value.access)

            a.api.patchConversations(room.id, PatchedUpdateRoomRequest(state = Maybe.Present(PatchedUpdateRoomRequestState.Closed))).ok("close")
            val closed = tb.state.await { it.access == ThreadAccess.RoomClosed }
            assertEquals(ConversationResponseState.Closed, closed.conversation?.state)
            // The close leaves a system line in the history.
            val line = tb.state.await { s -> s.messages.any { it.kind == "system" && it.body.startsWith("chat.room.closed") } }
                .messages.last { it.kind == "system" }
            fact("closed: access=${closed.access} system line '${line.body}'")

            tb.send("anyone?")
            val refused = tb.state.await { s -> s.pending.any { it.failure != null } }.pending.single()
            fact("send into a closed room: failure=${refused.failure}")
            assertEquals(SendRefusal.RoomClosed(SendRefusal.REST_ROOM_CLOSED), refused.refusal)
            tb.flush()
            assertEquals(refused, tb.state.value.pending.single(), "not retried")
            val history = b.api.listConversationsMessages(room.id).ok("history").items
            assertFalse(history.any { it.body == "anyone?" }, "nothing stored")

            a.api.patchConversations(room.id, PatchedUpdateRoomRequest(state = Maybe.Present(PatchedUpdateRoomRequestState.Open))).ok("reopen")
            tb.state.await { it.access == ThreadAccess.Writable }
            tb.close()
        }
    }

    @Test
    fun aKickEndsTheOpenThreadAndLetsItsStreamGo() = e2e {
        // The stand cannot revoke access (that needs a subject type with an access policy and the host's
        // chat.refresh_room_access call); leaving sends the same kick + 4410 with another reason.
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val kept = a.post(conv.id, "before leaving")
            val tb = b.chat.thread(conv.id)
            tb.live()
            tb.state.await { s -> s.messages.any { it.id == kept.id } }
            b.api.deleteConversations(conv.id).ok("leave")
            val refused = tb.state.await { it.access is ThreadAccess.Ended }
            assertEquals(ThreadAccess.Ended(ChatKickReason.LeftConversation), refused.access)
            // First the refusal is drawn, then the released subscription reports Closed.
            val ended = tb.state.await { it.stream?.state == StreamState.Closed }
            fact("kick: access=${refused.access} stream ${refused.stream?.state} -> ${ended.stream?.state}")
            assertTrue(ended.messages.any { it.id == kept.id }, "leaving keeps the history (only access_revoked drops it)")
            tb.close()
            // A new handle subscribes again (no "already has a subscription").
            val again = b.chat.thread(conv.id)
            again.live()
            again.close()
        }
    }
}
