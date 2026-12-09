package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.ConversationResponseAccessMode
import stapel.chat.api.model.ConversationResponseState
import stapel.chat.api.model.LastMessageResponsePreviewReason
import stapel.chat.api.model.ListConversationsMembership
import stapel.chat.api.model.ListConversationsSubject
import stapel.chat.api.model.PaginatedConversationResponseList
import stapel.chat.api.model.PatchedUpdateRoomRequestState
import stapel.chat.api.wire.ChatWire
import stapel.chat.internal.ChatSocket
import stapel.chat.internal.ChatSpecs
import stapel.chat.model.ChatKickReason
import stapel.chat.model.OutboxEntry
import stapel.chat.model.SendRefusal
import stapel.chat.model.ThreadAccess
import stapel.chat.model.refusal
import stapel.chat.model.toChatMessage
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.thread.ThreadSnapshot
import stapel.mvi.PresenterContext
import stapel.realtime.StreamState
import stapel.realtime.testing.FakeConnection
import stapel.realtime.testing.ServerFrames
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Moderation and room lifecycle of stapel-chat 0.15: hidden and moved messages, closed rooms, refused
 * writes, revoked access, and values a newer backend may send.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModerationTest {
    private suspend fun FakeConnection.live(seq: Long, payload: JsonObject) = push(ServerFrames.live(STREAM, seq, payload))

    private fun roomUpdated(state: String, hidden: Boolean = false, changed: String = "state") = JsonObject(
        mapOf(
            "conversation_id" to JsonPrimitive(CONV), "title" to JsonPrimitive("Topic"), "description" to JsonPrimitive(""),
            "state" to JsonPrimitive(state), "hidden" to JsonPrimitive(hidden), "pinned" to JsonPrimitive(false),
            "changed" to JsonArray(listOf(JsonPrimitive(changed))),
        ),
    )

    private suspend fun Fixture.openLive(vararg history: stapel.chat.api.model.MessageResponse, row: ConversationResponse = conversation(lastSeq = history.size)): Pair<stapel.chat.thread.ChatThread, FakeConnection> {
        api.on(Ops.GET) { FakeAnswer.Value(row) }
        api.on(Ops.HISTORY) { FakeAnswer.Value(page(*history.reversedArray())) }
        val thread = chat.thread(CONV)
        thread.open()
        val c = server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, row.lastSeq.toLong()))
        return thread to c
    }

    // ---- hidden ----------------------------------------------------------------------------------------

    @Test
    fun aHiddenMessageStaysAsAPlaceholderAndAnUnhideRestoresItByRevision() = runTest {
        val fx = Fixture(this).apply { signIn() }
        val (thread, c) = fx.openLive(rest(1), rest(2), rest(3))
        c.live(4, wire(seq = 2, revSeq = 4, hidden = true))
        runCurrent()
        val hidden = thread.state.value.messages.single { it.id == "m2" }
        assertEquals(listOf("m1", "m2", "m3"), thread.state.value.messages.map { it.id }, "kept in its place")
        assertTrue(hidden.hidden)
        assertEquals("", hidden.body)
        assertEquals(emptyList(), hidden.attachments)
        assertFalse(hidden.replyable)

        // The unhide is a fresh revision of an old seq: applied by rev_seq, placed by seq.
        c.live(5, wire(seq = 2, revSeq = 5, body = "m2 again"))
        runCurrent()
        val back = thread.state.value.messages.single { it.id == "m2" }
        assertFalse(back.hidden)
        assertEquals("m2 again", back.body)
        assertEquals(listOf(1L, 2L, 3L), thread.state.value.messages.map { it.seq })
    }

    @Test
    fun aLateCopyNeverUndoesAHideOrAnUnhide() {
        val held = ThreadSnapshot(CONV).upsertAll(listOf(rest(1).toChatMessage(), rest(2).toChatMessage()))
        val hide = ChatSocket.message(wire(seq = 2, revSeq = 4, hidden = true))!!
        val hiddenNow = held.upsert(hide, 4)
        // An older REST page (rev 2, with the body) arrives after the hide: ignored.
        assertTrue(hiddenNow.upsertAll(listOf(rest(2).toChatMessage())).messages.single { it.id == "m2" }.hidden)
        // The unhide (rev 5) wins; a replayed hide (rev 4) after it changes nothing.
        val unhidden = hiddenNow.upsert(ChatSocket.message(wire(seq = 2, revSeq = 5))!!, 5)
        assertFalse(unhidden.upsert(hide, 4).messages.single { it.id == "m2" }.hidden)
        assertEquals(5L, unhidden.cursor)
    }

    @Test
    fun theAuthorsRestCopyOfAHiddenMessageShowsThePlaceholderToo() {
        val own = rest(2, sender = ME, body = "original").copy(hidden = true, attachments = listOf(stapel.chat.api.model.AttachmentResponse(key = "image/a", type = "image")))
        val message = own.toChatMessage()
        assertTrue(message.hidden)
        assertEquals("", message.body)
        assertEquals(emptyList(), message.attachments)
    }

    @Test
    fun aHiddenMessageCannotBeRepliedToOrEditedAndTargetsOnItAreDropped() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 3)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(3, sender = ME), rest(2), rest(1))) }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()

        presenter.dispatch(ThreadIntent.ComposerChanged("draft"))
        presenter.dispatch(ThreadIntent.ReplyTo("m2"))
        runCurrent()
        assertEquals("m2", presenter.state.value.replyTo)
        c.live(4, wire(seq = 2, revSeq = 4, hidden = true))
        runCurrent()
        assertNull(presenter.state.value.replyTo, "a reply target that got hidden is dropped")
        presenter.dispatch(ThreadIntent.ReplyTo("m2"))
        runCurrent()
        assertNull(presenter.state.value.replyTo, "a hidden message is not replyable")

        presenter.dispatch(ThreadIntent.StartEdit("m3"))
        runCurrent()
        assertEquals("m3", presenter.state.value.editing)
        c.live(5, wire(seq = 3, revSeq = 5, sender = ME, hidden = true))
        runCurrent()
        assertNull(presenter.state.value.editing, "an edit of a message that got hidden ends")
        assertEquals("draft", presenter.state.value.composer, "and the draft comes back")
        presenter.dispatch(ThreadIntent.StartEdit("m3"))
        runCurrent()
        assertNull(presenter.state.value.editing, "a hidden own message is not editable")
    }

    @Test
    fun aHiddenMessageIsNotWhereTheThreadLands() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 3, myRead = 1)) }
        fx.api.on(Ops.HISTORY) {
            FakeAnswer.Value(page(rest(3), rest(2).copy(hidden = true, body = ""), rest(1)))
        }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        assertEquals(3L, presenter.state.value.firstUnreadSeq)
    }

    @Test
    fun hidingOrUnhidingTheLastLineRefetchesTheInbox() = runTest {
        val fx = Fixture(this).apply { signIn() }
        var fetches = 0
        fx.api.on(Ops.LIST) { fetches++; FakeAnswer.Value(rows(CONV)) }
        backgroundScope.launch { fx.chat.inbox.conversations.collect { } }
        runCurrent()
        fx.chat.inbox.start()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        val stream = ChatWire.Sockets.inboxStream(ME)
        val before = fetches
        c.push(inboxSignal(stream, wire(seq = 1, revSeq = 2, hidden = true)))
        runCurrent()
        assertEquals(before + 1, fetches, "a hide refetches (the server draws preview_reason hidden)")
        c.push(inboxSignal(stream, wire(seq = 1, revSeq = 3)))
        runCurrent()
        assertEquals(before + 2, fetches, "an unhide is a revision of an older seq: refetch")
        c.push(inboxSignal(stream, wire(seq = 1, revSeq = 4, deleted = true, movedTo = "x9")))
        runCurrent()
        assertEquals(before + 3, fetches, "a moved message's tombstone refetches")
    }

    // ---- moved -----------------------------------------------------------------------------------------

    @Test
    fun aMovedMessageLeavesTheThreadForGoodWithItsReplyTargetAndUnreadPlace() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 3, myRead = 1)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(3), rest(2), rest(1))) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        presenter.dispatch(ThreadIntent.ReplyTo("m2"))
        runCurrent()
        assertEquals(2L, presenter.state.value.firstUnreadSeq)

        // What the wire sends for a move: the original as a tombstone (deleted, empty) naming its copy.
        c.live(4, wire(seq = 2, revSeq = 4, deleted = true, movedTo = "x9"))
        runCurrent()
        val state = presenter.state.value
        assertEquals(listOf("m1", "m3"), state.thread.messages.map { it.id })
        assertTrue("m2" in state.thread.purged)
        assertNull(state.replyTo, "a reply target that moved away is dropped")
        assertEquals(3L, state.firstUnreadSeq, "the moved message no longer counts as unread here")
        presenter.dispatch(ThreadIntent.ReplyTo("m2"))
        runCurrent()
        assertNull(presenter.state.value.replyTo)
    }

    @Test
    fun aMovedTombstoneIsPurgedEvenWithoutTheDeletedFlagAndStaysPurged() {
        val held = ThreadSnapshot(CONV).upsertAll(listOf(rest(1).toChatMessage(), rest(2).toChatMessage()))
        val moved = held.upsert(ChatSocket.message(wire(seq = 2, revSeq = 3, movedTo = "x9"))!!, 3)
        assertEquals(listOf("m1"), moved.messages.map { it.id })
        assertEquals(listOf("m1"), moved.upsertAll(listOf(rest(2).toChatMessage())).messages.map { it.id }, "a late page cannot resurrect it")
    }

    // ---- closed rooms and refused writes ---------------------------------------------------------------

    @Test
    fun aClosedRoomIsReadOnlyAndAReopenGivesTheComposerBack() = runTest {
        val fx = Fixture(this).apply { signIn() }
        // The server's row: can_post is false while closed, and the room signal does not carry it.
        var row = conversation(lastSeq = 1)
        fx.api.on(Ops.GET) { FakeAnswer.Value(row) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1))) }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        assertEquals(ThreadAccess.Writable, presenter.state.value.thread.access)

        row = row.copy(state = ConversationResponseState.Closed, canPost = false)
        val reads = fx.calls(Ops.GET).size
        c.push(ServerFrames.signal(STREAM, ChatWire.ServerFrames.CHAT_ROOM_UPDATED, roomUpdated("closed")))
        runCurrent()
        assertEquals(ThreadAccess.RoomClosed, presenter.state.value.thread.access)
        assertEquals(reads + 1, fx.calls(Ops.GET).size, "a state change re-reads the row (can_post is per reader)")
        assertEquals(ConversationResponseState.Closed, presenter.state.value.thread.conversation?.state)
        presenter.dispatch(ThreadIntent.ComposerChanged("anyone?"))
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertFalse(presenter.state.value.canSend)
        assertEquals(0, fx.calls(Ops.SEND).size, "nothing is sent into a closed room")
        assertEquals("anyone?", presenter.state.value.composer, "the draft stays")

        row = row.copy(state = ConversationResponseState.Open, canPost = true)
        c.push(ServerFrames.signal(STREAM, ChatWire.ServerFrames.CHAT_ROOM_UPDATED, roomUpdated("open")))
        runCurrent()
        assertEquals(ThreadAccess.Writable, presenter.state.value.thread.access, "the reopen's re-read brings can_post back")
        assertTrue(presenter.state.value.canSend)
        val renames = fx.calls(Ops.GET).size
        c.push(ServerFrames.signal(STREAM, ChatWire.ServerFrames.CHAT_ROOM_UPDATED, roomUpdated("open", changed = "title")))
        runCurrent()
        assertEquals(renames, fx.calls(Ops.GET).size, "a rename is drawn from the signal alone")
    }

    @Test
    fun theRowSaysClosedOrNotYoursToPostIn() {
        assertEquals(ThreadAccess.RoomClosed, ThreadAccess.of(conversation().copy(state = ConversationResponseState.Closed, canPost = false)))
        assertEquals(ThreadAccess.WriteForbidden, ThreadAccess.of(conversation().copy(canPost = false)))
        assertEquals(ThreadAccess.Writable, ThreadAccess.of(conversation().copy(state = ConversationResponseState.Open, canPost = true)))
        assertEquals(ThreadAccess.Writable, ThreadAccess.of(conversation()), "an explicit thread carries neither")
    }

    @Test
    fun aRestRefusalForAClosedRoomFailsTheSendOnceRereadsTheRowAndIsNeverRetried() = runTest {
        val fx = Fixture(this).apply { signIn() }
        val (thread, c) = fx.openLive()
        runCurrent()
        // Someone closed the room since the thread was read.
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0).copy(state = ConversationResponseState.Closed)) }
        fx.api.on(Ops.SEND) { refusal(SendRefusal.REST_ROOM_CLOSED, 403) }
        thread.send("too late")
        runCurrent()
        val failed = thread.state.value.pending.single()
        assertEquals(SendRefusal.RoomClosed(SendRefusal.REST_ROOM_CLOSED), failed.refusal)
        assertEquals(ThreadAccess.RoomClosed, thread.state.value.access, "the refusal re-read the row")

        // Reconnects and explicit flushes do not send it again.
        c.push(ServerFrames.welcome(STREAM, 0))
        thread.flush()
        runCurrent()
        assertEquals(1, fx.calls(Ops.SEND).size)
        assertEquals(failed, thread.state.value.pending.single())
    }

    @Test
    fun socketRefusalsOfTheRoomAreFailuresWithTheirCodeNotRetries() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val (thread, c) = fx.openLive(row = conversation(lastSeq = 0))
        runCurrent()
        val first = thread.send("one")
        val second = thread.send("two")
        runCurrent()
        val sends = fx.calls(Ops.SEND).size
        c.push(ServerFrames.signal(STREAM, "error", JsonObject(mapOf("code" to JsonPrimitive("room_closed"), "message" to JsonPrimitive("closed"), "client_msg_id" to JsonPrimitive(first)))))
        c.push(ServerFrames.signal(STREAM, "error", JsonObject(mapOf("code" to JsonPrimitive("write_forbidden"), "message" to JsonPrimitive("no"), "client_msg_id" to JsonPrimitive(second)))))
        runCurrent()
        val byId = thread.state.value.pending.associateBy(OutboxEntry::clientMsgId)
        assertEquals(SendRefusal.RoomClosed("room_closed"), byId.getValue(first).refusal)
        assertEquals(SendRefusal.WriteForbidden("write_forbidden"), byId.getValue(second).refusal)
        c.push(ServerFrames.welcome(STREAM, 0))
        runCurrent()
        assertEquals(sends, fx.calls(Ops.SEND).size, "a refused entry is not sent again")
    }

    // ---- revoked access --------------------------------------------------------------------------------

    @Test
    fun revokedAccessEndsTheThreadReleasesItsStreamAndDropsEverythingLocal() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.LIST) { FakeAnswer.Value(rows("other", CONV)) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        backgroundScope.launch { fx.chat.inbox.conversations.collect { } }
        runCurrent()
        val (thread, c) = fx.openLive(rest(1), rest(2))
        thread.send("waiting")
        runCurrent()
        assertEquals(1, fx.chat.outbox.entries().size)

        c.push(ServerFrames.kick(STREAM, ChatWire.KickReasons.ACCESS_REVOKED))
        c.close(ChatWire.CloseCodes.REVOKED)
        runCurrent()
        val state = thread.state.value
        assertEquals(ThreadAccess.Ended(ChatKickReason.AccessRevoked), state.access)
        assertEquals(emptyList(), state.messages, "nothing of it stays on screen")
        assertEquals(emptyList(), state.pending)
        assertNull(fx.cache.peek(ChatSpecs.thread(CONV)), "the cached thread is dropped")
        assertEquals(listOf("other"), fx.cache.peek(ChatSpecs.conversations)!!.data.map { it.id }, "off the inbox")
        assertEquals(emptyList(), fx.chat.outbox.entries(), "its waiting sends are dropped")
        assertNull(fx.server.pendingConnection(), "no reconnect")

        assertEquals(StreamState.Closed, thread.state.value.stream?.state, "the subscription was let go")

        // The stream was let go: a later handle (a new core) subscribes again without a clash.
        thread.close()
        val again = fx.chat.thread(CONV)
        again.open()
        fx.server.nextConnection().accept().awaitHello()
        again.close()
    }

    @Test
    fun anotherKickEndsTheThreadButKeepsItsHistory() = runTest {
        val fx = Fixture(this).apply { signIn() }
        val (thread, c) = fx.openLive(rest(1))
        c.push(ServerFrames.kick(STREAM, ChatWire.KickReasons.LEFT_CONVERSATION))
        c.close(ChatWire.CloseCodes.REVOKED)
        runCurrent()
        assertEquals(ThreadAccess.Ended(ChatKickReason.LeftConversation), thread.state.value.access)
        assertEquals(listOf("m1"), thread.state.value.messages.map { it.id })
        assertTrue(fx.cache.peek(ChatSpecs.thread(CONV)) != null)
    }

    // ---- inbox rooms -----------------------------------------------------------------------------------

    @Test
    fun aRoomCardChangeRedrawsItsRowAndAHiddenRoomLeavesTheList() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.LIST) { FakeAnswer.Value(rows("other", CONV)) }
        backgroundScope.launch { fx.chat.inbox.conversations.collect { } }
        runCurrent()
        fx.chat.inbox.start()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        val stream = ChatWire.Sockets.inboxStream(ME)
        c.push(ServerFrames.signal(stream, ChatWire.ServerFrames.CHAT_INBOX_ROOM_UPDATED, roomUpdated("closed")))
        runCurrent()
        val row = fx.cache.peek(ChatSpecs.conversations)!!.data.single { it.id == CONV }
        assertEquals(ConversationResponseState.Closed, row.state)
        assertEquals("Topic", row.title)
        c.push(ServerFrames.signal(stream, ChatWire.ServerFrames.CHAT_INBOX_ROOM_UPDATED, roomUpdated("closed", hidden = true, changed = "hidden")))
        runCurrent()
        assertEquals(listOf("other"), fx.cache.peek(ChatSpecs.conversations)!!.data.map { it.id })
    }

    // ---- a newer backend -------------------------------------------------------------------------------

    @Test
    fun everyNewEnumDecodesAnUnknownValueToItsUnknownCase() = runTest {
        val row = WireJson.decodeFromString(
            ConversationResponse.serializer(),
            """{"id":"c1","kind":"group","scope_key":"s","support_status":"","last_seq":1,"unread_count":0,
               "created_at":"2026-08-24T10:00:00Z","updated_at":"2026-08-24T10:00:00Z",
               "state":"archived","access_mode":"invite_only",
               "last_message":{"seq":1,"kind":"text","created_at":"2026-08-24T10:00:00Z","preview_reason":"redacted"}}""",
        )
        assertEquals(ConversationResponseState.Unknown("archived"), row.state)
        assertEquals(ConversationResponseAccessMode.Unknown("invite_only"), row.accessMode)
        assertEquals(LastMessageResponsePreviewReason.Unknown("redacted"), row.lastMessage?.previewReason)
        assertEquals(PatchedUpdateRoomRequestState.Unknown("frozen"), PatchedUpdateRoomRequestState.of("frozen"))
        assertEquals(ListConversationsMembership.Unknown("guest"), ListConversationsMembership.of("guest"))
        assertEquals(ListConversationsSubject.Unknown("some"), ListConversationsSubject.of("some"))
        assertEquals(ChatKickReason.Unknown("banned"), ChatKickReason.of("banned"))
        assertEquals(ChatKickReason.Unknown(""), ChatKickReason.of(null))
        assertEquals(SendRefusal.Other("slow_mode"), SendRefusal.of("slow_mode"))
        assertEquals(ThreadAccess.Writable, ThreadAccess.of(row), "an unknown room state is not a lock: the server refuses if it must")

        // Over the socket: an unknown room state and an unknown kick reason change state, never crash.
        val fx = Fixture(this).apply { signIn() }
        val (thread, c) = fx.openLive(rest(1))
        // The state change is re-read; the server's row says the same.
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 1).copy(state = ConversationResponseState.Unknown("archived"))) }
        c.push(ServerFrames.signal(STREAM, ChatWire.ServerFrames.CHAT_ROOM_UPDATED, roomUpdated("archived")))
        runCurrent()
        assertEquals(ConversationResponseState.Unknown("archived"), thread.state.value.conversation?.state)
        assertEquals(ThreadAccess.Writable, thread.state.value.access)
        c.push(ServerFrames.kick(STREAM, "banned"))
        c.close(ChatWire.CloseCodes.REVOKED)
        runCurrent()
        assertIs<ThreadAccess.Ended>(thread.state.value.access)
        assertEquals(ChatKickReason.Unknown("banned"), (thread.state.value.access as ThreadAccess.Ended).reason)
    }

    private fun rows(vararg ids: String) = PaginatedConversationResponseList(
        items = ids.map { conversation().copy(id = it) }, hasNext = false, hasPrev = false, count = ids.size,
    )

    private fun inboxSignal(stream: String, message: JsonObject) = ServerFrames.signal(
        stream, ChatWire.ServerFrames.CHAT_INBOX,
        JsonObject(mapOf("conversation_id" to JsonPrimitive(CONV), "conversation_kind" to JsonPrimitive("direct"), "last_seq" to JsonPrimitive(1), "message" to message)),
    )
}
