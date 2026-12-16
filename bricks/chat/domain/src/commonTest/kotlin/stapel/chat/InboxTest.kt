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
import kotlin.test.assertNotEquals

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

    @Test
    fun aThreadReadOnThisDeviceKeepsItsRowAtZeroWhicheverArrivesFirst() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.LIST) { FakeAnswer.Value(list(CONV)) }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 4, myRead = 4)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.api.on(Ops.READ) { FakeAnswer.Value(stapel.chat.api.model.MarkReadResponse(updated = true, delivered = false)) }
        backgroundScope.launch { fx.chat.inbox.conversations.collect { } }
        runCurrent()
        fx.chat.inbox.start()
        val inbox = fx.server.nextConnection().accept()
        inbox.awaitHello()
        val stream = ChatWire.Sockets.inboxStream(ME)
        fun signal(seq: Long) = ServerFrames.signal(
            stream, "chat.inbox",
            JsonObject(mapOf("conversation_id" to JsonPrimitive(CONV), "conversation_kind" to JsonPrimitive("direct"), "last_seq" to JsonPrimitive(seq), "message" to wire(seq))),
        )
        suspend fun unread() = fx.cache.peek(ChatSpecs.conversations)!!.data.single().unreadCount
        // The thread is open and shows the newest message: read before the inbox hears of it.
        val thread = fx.chat.thread(CONV)
        thread.open()
        thread.markRead(5)
        inbox.push(signal(5))
        runCurrent()
        assertEquals(0, unread(), "a message the open thread already read adds nothing")
        // The inbox hears first, then the open thread reads it.
        inbox.push(signal(6))
        runCurrent()
        assertEquals(1, unread())
        thread.markRead(6)
        runCurrent()
        assertEquals(0, unread(), "reading up to the row's last message clears its count")
        // Not visible (scrolled up): nothing is read, the count stays.
        inbox.push(signal(7))
        runCurrent()
        assertEquals(1, unread())
    }

    @Test
    fun nothingOfAPreviousSessionIsObservableAfterStop() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.LIST) { FakeAnswer.Value(list(CONV)) }
        backgroundScope.launch { fx.chat.inbox.conversations.collect { } }
        runCurrent()
        fx.chat.inbox.start()
        fx.server.nextConnection().accept()
        runCurrent()
        // The old session read the thread up to 5 on this device.
        fx.chat.inbox.noteRead(CONV, 5)
        fx.chat.inbox.stop()
        assertEquals(null, fx.chat.inbox.stream.value)
        // The next session: a message the old session's marker would have swallowed counts again.
        fx.chat.inbox.start()
        val inbox = fx.server.nextConnection().accept()
        inbox.awaitHello()
        inbox.push(
            ServerFrames.signal(
                ChatWire.Sockets.inboxStream(ME), "chat.inbox",
                JsonObject(mapOf("conversation_id" to JsonPrimitive(CONV), "conversation_kind" to JsonPrimitive("direct"), "last_seq" to JsonPrimitive(5), "message" to wire(5))),
            ),
        )
        runCurrent()
        assertEquals(1, fx.cache.peek(ChatSpecs.conversations)!!.data.single().unreadCount, "the previous session's read marker is gone")
    }

    private fun paged(next: String?, vararg ids: String) = PaginatedConversationResponseList(
        items = ids.map { conversation().copy(id = it) }, nextAnchor = next, hasNext = next != null, hasPrev = false, count = ids.size,
    )

    @Test
    fun loadMoreAppendsTheNextPageByItsAnchorWithoutRepeatingRowsAndStopsAtTheLast() = runTest {
        val fx = Fixture(this).apply { signIn() }
        val anchors = mutableListOf<String?>()
        fx.api.on(Ops.LIST) { call ->
            val anchor = call.query.firstOrNull { it.first == "anchor" }?.second
            anchors += anchor
            FakeAnswer.Value(
                when (anchor) {
                    null -> paged("A1", "a", "b")
                    "A1" -> paged("A2", "b", "c")
                    else -> paged(null, "d")
                },
            )
        }
        backgroundScope.launch { fx.chat.inbox.conversations.collect { } }
        runCurrent()
        assertEquals(InboxPaging(hasMore = true), fx.chat.inbox.paging().value)
        fx.chat.inbox.loadMore()
        fx.chat.inbox.loadMore()
        assertEquals(listOf("a", "b", "c", "d"), fx.cache.peek(ChatSpecs.conversations)!!.data.map { it.id })
        assertEquals(InboxPaging(hasMore = false), fx.chat.inbox.paging().value)
        fx.chat.inbox.loadMore()
        assertEquals(listOf(null, "A1", "A2"), anchors, "nothing is asked past the last page")
    }

    @Test
    fun aFilteredListAsksTheServerForTheFilterAndKeepsItsOwnRowsAndPaging() = runTest {
        val fx = Fixture(this).apply { signIn() }
        val queries = mutableListOf<Map<String, String?>>()
        fx.api.on(Ops.LIST) { call ->
            val q = call.query.toMap()
            queries += q
            FakeAnswer.Value(if (q["pinned"] == "true") paged("P1", "pinned-1") else paged(null, "a", "b"))
        }
        val filter = ConversationFilter(pinned = true, membership = stapel.chat.api.model.ListConversationsMembership.Scope)
        backgroundScope.launch { fx.chat.inbox.conversations.collect { } }
        backgroundScope.launch { fx.chat.inbox.conversations(filter).collect { } }
        runCurrent()
        val filtered = queries.single { it["pinned"] != null }
        assertEquals(mapOf("pinned" to "true", "membership" to "scope"), filtered.filterValues { it != null && it != "50" })
        assertEquals(listOf("a", "b"), fx.cache.peek(ChatSpecs.conversations)!!.data.map { it.id })
        assertEquals(listOf("pinned-1"), fx.cache.peek(ChatSpecs.conversations(filter))!!.data.map { it.id })
        assertEquals(true, fx.chat.inbox.paging(filter).value.hasMore)
        assertEquals(false, fx.chat.inbox.paging().value.hasMore)
    }

    @Test
    fun theListPresenterLoadsMoreAndSwitchesFilters() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.LIST) { call ->
            val q = call.query.toMap()
            FakeAnswer.Value(
                when {
                    q["pinned"] == "true" -> paged(null, "pin")
                    q["anchor"] == "A1" -> paged(null, "b")
                    else -> paged("A1", "a")
                },
            )
        }
        val presenter = stapel.chat.presentation.ConversationListPresenter(fx.chat, stapel.mvi.PresenterContext(backgroundScope))
        runCurrent()
        assertEquals(listOf("a"), presenter.state.value.conversations.map { it.id })
        assertEquals(true, presenter.state.value.hasMore)
        presenter.dispatch(stapel.chat.presentation.ConversationListIntent.LoadMore)
        runCurrent()
        assertEquals(listOf("a", "b"), presenter.state.value.conversations.map { it.id })
        assertEquals(false, presenter.state.value.hasMore)
        presenter.dispatch(stapel.chat.presentation.ConversationListIntent.SetFilter(ConversationFilter(pinned = true)))
        runCurrent()
        assertEquals(listOf("pin"), presenter.state.value.conversations.map { it.id })
        assertEquals(ConversationFilter(pinned = true), presenter.state.value.filter)
    }

    // A stopped inbox (a sign-out, a membership that ended) empties the list presenter that outlives the screen.

    @Test
    fun aStoppedInboxEmptiesTheListPresenterAndAStartedOneFillsItAgain() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.LIST) { FakeAnswer.Value(list("a", CONV)) }
        val presenter = stapel.chat.presentation.ConversationListPresenter(fx.chat, stapel.mvi.PresenterContext(backgroundScope))
        runCurrent()
        assertEquals(true, fx.chat.inbox.running.value)
        assertEquals(listOf("a", CONV), presenter.state.value.conversations.map { it.id })
        fx.chat.inbox.stop()
        runCurrent()
        assertEquals(false, fx.chat.inbox.running.value)
        val emptied = presenter.state.value
        assertEquals(emptyList(), emptied.conversations, "rows of the ended session stayed in the presenter")
        assertEquals(false, emptied.loading)
        assertEquals(null, emptied.viewer)
        // The list shown again (or a pull to refresh) starts the inbox; the presenter follows it.
        presenter.dispatch(stapel.chat.presentation.ConversationListIntent.Refresh)
        runCurrent()
        assertEquals(true, fx.chat.inbox.running.value)
        assertEquals(listOf("a", CONV), presenter.state.value.conversations.map { it.id })
    }

    // The inbox stream's status follows the current subscription only.

    @Test
    fun aStoppedInboxIsNotOverwrittenByTheClosedSubscriptionsLastStatusAndTheNextStartIsFollowedAlone() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.LIST) { FakeAnswer.Value(list(CONV)) }
        fx.chat.inbox.start()
        fx.server.nextConnection().accept()
        runCurrent()
        assertNotEquals(stapel.realtime.StreamState.Closed, fx.chat.inbox.stream.value?.state)
        fx.chat.inbox.stop()
        runCurrent()
        assertEquals(null, fx.chat.inbox.stream.value, "the closed subscription's final status overwrote the stopped inbox")
        fx.chat.inbox.start()
        fx.server.nextConnection().accept()
        runCurrent()
        assertNotEquals(null, fx.chat.inbox.stream.value, "the new subscription's status is published")
        assertNotEquals(stapel.realtime.StreamState.Closed, fx.chat.inbox.stream.value?.state, "the old subscription's Closed overwrote the new one")
    }

    // Quiet refresh, read marks on filtered lists, workspace keys.

    private fun row(id: String, updated: kotlin.time.Instant = T0, pinned: Boolean? = null, unread: Int = 0, lastSeq: Int = 0) =
        conversation().copy(id = id, updatedAt = updated, pinned = pinned, unreadCount = unread, lastSeq = lastSeq)

    private fun pagedRows(next: String?, vararg rows: stapel.chat.api.model.ConversationResponse) = PaginatedConversationResponseList(
        items = rows.toList(), nextAnchor = next, hasNext = next != null, hasPrev = false, count = rows.size,
    )

    @Test
    fun aQuietRefreshMergesTheFreshHeadWithTheLoadedPagesInsteadOfDroppingThem() = runTest {
        val fx = Fixture(this).apply { signIn() }
        var head: PaginatedConversationResponseList = paged("A1", "a", "b")
        fx.api.on(Ops.LIST) { call -> FakeAnswer.Value(if (call.query.firstOrNull { it.first == "anchor" }?.second != null) paged(null, "c", "d") else head) }
        backgroundScope.launch { fx.chat.inbox.conversations.collect { } }
        runCurrent()
        fx.chat.inbox.loadMore()
        assertEquals(listOf("a", "b", "c", "d"), fx.cache.peek(ChatSpecs.conversations)!!.data.map { it.id })
        // A new row arrived and b was pushed below the head: the tail is kept, nothing repeats.
        head = paged("A1", "e", "a")
        fx.chat.inbox.refreshQuietly()
        assertEquals(listOf("e", "a", "b", "c", "d"), fx.cache.peek(ChatSpecs.conversations)!!.data.map { it.id })
        assertEquals(InboxPaging(hasMore = false), fx.chat.inbox.paging().value, "the held pages' anchor is kept")
        // The head is the whole list: whatever it lacks is gone.
        head = paged(null, "e", "c")
        fx.chat.inbox.refreshQuietly()
        assertEquals(listOf("e", "c"), fx.cache.peek(ChatSpecs.conversations)!!.data.map { it.id })
    }

    @Test
    fun aQuietRefreshDropsAHeldRowTheHeadProvesGoneAndKeepsOneItMerelyPushedDown() {
        val newer = T0 + kotlin.time.Duration.parse("1h")
        val held = listOf(row("gone", updated = newer + kotlin.time.Duration.parse("1h")), row("a", updated = newer), row("tail", updated = T0))
        val head = listOf(row("a", updated = newer))
        // `gone` ranks above the head's last row yet is missing from it; `tail` ranks below: it was only pushed down.
        assertEquals(listOf("a", "tail"), mergeHead(held, head, headIsAll = false).map { it.id })
        // A pinned row is never proved gone by an unpinned head's recency.
        val pinned = listOf(row("pin", updated = newer + kotlin.time.Duration.parse("1h"), pinned = true), row("a", updated = newer))
        assertEquals(listOf("a", "pin"), mergeHead(pinned, head, headIsAll = false).map { it.id })
    }

    @Test
    fun readingAThreadClearsItsCountInEveryHeldFilteredListToo() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.LIST) { FakeAnswer.Value(pagedRows(null, row(CONV, pinned = true, unread = 3, lastSeq = 4))) }
        val pinned = ConversationFilter(pinned = true)
        val unread = ConversationFilter(unread = true)
        backgroundScope.launch { fx.chat.inbox.conversations.collect { } }
        backgroundScope.launch { fx.chat.inbox.conversations(pinned).collect { } }
        backgroundScope.launch { fx.chat.inbox.conversations(unread).collect { } }
        runCurrent()
        fx.chat.inbox.noteRead(CONV, 4)
        assertEquals(0, fx.cache.peek(ChatSpecs.conversations)!!.data.single().unreadCount)
        assertEquals(0, fx.cache.peek(ChatSpecs.conversations(pinned))!!.data.single().unreadCount, "the pinned list kept the old badge")
        assertEquals(emptyList(), fx.cache.peek(ChatSpecs.conversations(unread))!!.data.map { it.id }, "a read row leaves the unread list")
    }

    @Test
    fun aWorkspaceSwitchNeverShowsThePreviousWorkspacesRooms() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.workspace = "w1"
        fx.api.on(Ops.LIST) { FakeAnswer.Value(list(if (fx.workspace == "w1") "room-of-w1" else "room-of-w2")) }
        val first = mutableListOf<List<String>>()
        val jobFirst = backgroundScope.launch { fx.chat.inbox.conversations.collect { r -> if (r is Resource.Ready) first += r.data.map { it.id } } }
        runCurrent()
        assertEquals(listOf("room-of-w1"), first.last())
        jobFirst.cancel()
        fx.workspace = "w2"
        val second = mutableListOf<List<String>>()
        backgroundScope.launch { fx.chat.inbox.conversations.collect { r -> if (r is Resource.Ready) second += r.data.map { it.id } } }
        runCurrent()
        assertEquals(listOf(listOf("room-of-w2")), second.distinct(), "the new workspace saw the previous one's rooms: $second")
        assertEquals(listOf("room-of-w1"), fx.cache.peek(ChatSpecs.conversations(ConversationFilter.None, "w1"))!!.data.map { it.id })
    }
}
