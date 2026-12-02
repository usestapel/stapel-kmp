package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.api.model.PaginatedConversationResponseList
import stapel.chat.internal.ChatSpecs
import stapel.chat.api.wire.ChatWire
import stapel.chat.internal.ChatSocket
import stapel.realtime.testing.ServerFrames
import stapel.result.state.Resource
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class InboxTest {
    private fun list(vararg ids: String) = PaginatedConversationResponseList(
        items = ids.map { conversation().copy(id = it) }, hasNext = false, hasPrev = false, count = ids.size,
    )

    @Test
    fun aNewMessageFromSomeoneElseRaisesTheBadgeAndOwnOrSystemLinesDoNot() {
        val row = conversation()
        assertEquals(1, applyInbox(row, ChatSocket.message(wire(1))!!, ME).unreadCount)
        assertEquals(0, applyInbox(row, ChatSocket.message(wire(1, sender = ME))!!, ME).unreadCount)
        assertEquals(0, applyInbox(row, ChatSocket.message(wire(1, sender = null))!!, ME).unreadCount)
        val drawn = applyInbox(row, ChatSocket.message(wire(1, body = "Is the bicycle still there?\nsecond line"))!!, ME)
        assertEquals("Is the bicycle still there?", drawn.lastMessage?.bodyPreview)
        // A signal older than the row's last line changes nothing.
        assertEquals(drawn, applyInbox(drawn, ChatSocket.message(wire(0))!!, ME))
    }

    @Test
    fun theInboxStreamIsTheViewersAndItsSignalsReorderTheCachedPage() = runTest {
        val fx = Fixture(this).apply { signIn() }
        var fetches = 0
        fx.api.on(Ops.LIST) { fetches++; FakeAnswer.Value(list("a", CONV)) }
        val seen = mutableListOf<Resource<List<stapel.chat.api.model.ConversationResponse>>>()
        backgroundScope.launch { fx.chat.inbox.conversations.collect { seen += it } } // the screen is observing
        runCurrent()
        assertEquals(listOf("a", CONV), (seen.last { it is Resource.Ready } as Resource.Ready).data.map { it.id })
        fx.chat.inbox.start()
        val c = fx.server.nextConnection()
        assertEquals("wss://api.test/ws/chat/inbox", c.request.url)
        c.accept()
        c.awaitHello()
        val stream = ChatWire.Sockets.inboxStream(ME)
        c.push(ServerFrames.signal(stream, "chat.inbox", JsonObject(mapOf("conversation_id" to JsonPrimitive(CONV), "conversation_kind" to JsonPrimitive("direct"), "last_seq" to JsonPrimitive(1), "message" to wire(1)))))
        runCurrent()
        val rows = fx.cache.peek(ChatSpecs.conversations)!!.data
        assertEquals(listOf(CONV, "a"), rows.map { it.id })
        assertEquals(1, rows.first().unreadCount)
        val before = fetches
        // A (re)welcome refetches: signals missed while away are owed by nobody.
        c.push(ServerFrames.welcomeEphemeral(stream))
        runCurrent()
        assertEquals(before + 1, fetches)
    }
}
