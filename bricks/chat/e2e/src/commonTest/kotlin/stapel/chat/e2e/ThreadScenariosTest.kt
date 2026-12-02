package stapel.chat.e2e

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.thread.ChatThread
import stapel.chat.thread.ThreadState
import stapel.realtime.RealtimeWire
import stapel.realtime.StreamState
import stapel.realtime.socketUrl
import stapel.result.state.Resource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** The chat domain (StapelChat, ChatThread, ChatInbox) end to end over the platform engine. */
class ThreadScenariosTest {
    private suspend fun ChatThread.live(): ThreadState {
        open().ok("open thread")
        return state.await { it.stream?.state == StreamState.Live }
    }

    private suspend fun Device.post(conversationId: String, body: String): Long =
        api.createConversationsMessages(conversationId, SendMessageRequest(body = body, clientMsgId = Uuid.random().toString()))
            .ok("$name: send '$body'").seq.toLong()

    /** Journal frames (`replay`/`live`) the device received on [url], as (type, envelope seq). */
    private fun Device.journal(url: String): List<Pair<String, Long>> = sockets.texts(url)
        .mapNotNull { RealtimeWire.decode(it) }
        .filter { it.type == "replay" || it.type == "live" }
        .map { it.type to checkNotNull(it.envelopeSeq) }

    @Test
    fun aSentMessageArrivesLiveInTheOtherThread() = e2e {
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val tb = b.chat.thread(conv.id)
            tb.live()
            val ta = a.chat.thread(conv.id)
            ta.live()

            ta.send("hello from a")
            val seen = tb.state.await { s -> s.messages.any { it.body == "hello from a" } }
            val m = seen.messages.single { it.body == "hello from a" }
            assertEquals(a.userId, m.senderId)
            // It came over the socket: b never re-read the history after opening.
            val url = socketUrl(b.baseUrl, conv.socketPath!!)
            assertTrue(b.journal(url).any { it.first == "live" && it.second == m.revSeq }, "no live frame for it on $ENGINE")
            // The sender's outbox empties once the committed row (REST answer or socket echo) is in.
            ta.state.await { it.pending.isEmpty() && it.messages.any { x -> x.id == m.id } }
            fact("live send: ${m.id} seq=${m.seq} rev=${m.revSeq}")
            ta.close()
            tb.close()
        }
    }

    @Test
    fun editAndDeleteArriveAsRevisionsAndTheTombstonePurges() = e2e {
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val tb = b.chat.thread(conv.id)
            tb.live()
            val ta = a.chat.thread(conv.id)
            ta.live()
            ta.send("draft")
            val original = tb.state.await { s -> s.messages.any { it.body == "draft" } }.messages.single { it.body == "draft" }

            ta.edit(original.id, "final").ok("edit")
            val edited = tb.state.await { s -> s.messages.any { it.id == original.id && it.body == "final" } }
                .messages.single { it.id == original.id }
            assertTrue(edited.edited)
            assertEquals(original.seq, edited.seq, "an edit keeps the thread position")
            assertTrue(edited.revSeq > original.revSeq, "an edit is a new revision")

            ta.delete(original.id).ok("delete")
            tb.state.await { s -> s.messages.none { it.id == original.id } }
            ta.state.await { s -> s.messages.none { it.id == original.id } }

            val url = socketUrl(b.baseUrl, conv.socketPath!!)
            val revisions = b.journal(url).filter { it.first == "live" }.map { it.second }
            fact("edit/delete: revisions on b's socket $revisions")
            assertEquals(3, revisions.distinct().size, "send, edit and tombstone each arrive once as a live revision")
            ta.close()
            tb.close()
        }
    }

    @Test
    fun aReconnectReplaysExactlyTheMissedRevisionsOnce() = e2e {
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val url = socketUrl(b.baseUrl, conv.socketPath!!)
            val first = b.chat.thread(conv.id)
            first.live()
            val m1 = a.post(conv.id, "before")
            first.state.await { s -> s.messages.any { it.seq == m1 } }
            first.close()
            val held = first.state.value.messages.maxOf { it.revSeq }

            // Offline on b's side: two new messages and an edit of the old one (three revisions, inside the window).
            val before = b.chat.thread(conv.id) // not opened yet: b's socket is closed
            a.post(conv.id, "while away 1")
            a.post(conv.id, "while away 2")
            val m1Id = first.state.value.messages.single { it.seq == m1 }.id
            a.api.patchConversationsMessages(conv.id, m1Id, stapel.chat.api.model.PatchedEditMessageRequest(stapel.wire.Maybe.Present("before (edited)")))
                .ok("edit while away")
            val tip = a.api.getConversations(conv.id).ok("tip").lastSeq.toLong()

            b.sockets.clear()
            val state = before.live()
            val all = before.state.await { s -> s.messages.size == 3 && s.messages.any { it.body == "before (edited)" } }
            val replayed = b.journal(url).filter { it.first == "replay" }.map { it.second }
            val hello = b.sockets.seen.value.filterIsInstance<Seen.Opened>().size
            fact("replay after reconnect: held=$held tip=$tip replayed=$replayed opens=$hello state=${state.stream}")
            assertEquals(((held + 1)..tip).toList(), replayed, "exactly the missed revisions, in order, once")
            assertEquals(listOf("before (edited)", "while away 1", "while away 2"), all.messages.map { it.body })
            assertEquals(all.messages.map { it.id }.distinct().size, all.messages.size)
            before.close()
        }
    }

    @Test
    fun aCursorOlderThanTheWindowResyncsAndTheThreadRecovers() = e2e {
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val first = b.chat.thread(conv.id)
            first.live()
            a.post(conv.id, "m0")
            first.state.await { s -> s.messages.size == 1 }
            first.close()

            val gap = Stand.REPLAY_WINDOW + 2
            repeat(gap) { a.post(conv.id, "gap ${it + 1}") }

            b.sockets.clear()
            val second = b.chat.thread(conv.id)
            second.open().ok("reopen")
            val url = socketUrl(b.baseUrl, conv.socketPath!!)
            val resync = b.sockets.seen.await { seen ->
                seen.any { it is Seen.Text && it.url == url && RealtimeWire.decode(it.text)?.type == "resync" }
            }.filterIsInstance<Seen.Text>().mapNotNull { RealtimeWire.decode(it.text) }.first { it.type == "resync" }
            val recovered = second.state.await { s -> s.stream?.state == StreamState.Live && s.messages.size == gap + 1 }
            fact("resync frame ${resync.payload}; recovered ${recovered.messages.size} messages, stream ${recovered.stream}")
            assertEquals(listOf("m0") + (1..gap).map { "gap $it" }, recovered.messages.map { it.body })
            // After recovering, the thread is live again: a new message still arrives.
            a.post(conv.id, "after resync")
            second.state.await { s -> s.messages.lastOrNull()?.body == "after resync" }
            second.close()
        }
    }

    @Test
    fun markersAndTypingArrive() = e2e {
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val ta = a.chat.thread(conv.id)
            ta.live()
            val tb = b.chat.thread(conv.id)
            tb.live()
            val seq = a.post(conv.id, "read me")
            tb.state.await { s -> s.messages.any { it.seq == seq } }

            tb.markDelivered(seq)
            ta.state.await { s -> s.conversation?.participants?.single { it.userId == b.userId }?.lastDeliveredSeq?.toLong() == seq }
            tb.markRead(seq)
            ta.state.await { s -> s.conversation?.participants?.single { it.userId == b.userId }?.lastReadSeq?.toLong() == seq }

            tb.setActivity("typing")
            val typing = ta.state.await { s -> s.activity.any { it.userId == b.userId && it.state == "typing" } }
            fact("markers: delivered+read at $seq; activity ${typing.activity}")
            // The viewer's own activity is never shown to itself.
            assertTrue(tb.state.value.activity.none { it.userId == b.userId })
            ta.close()
            tb.close()
        }
    }

    @Test
    fun olderHistoryPagesPastOnePage() = e2e {
        withDevices(1) { (a) ->
            val b = Device("pager", pageSize = 3)
            try {
                b.signIn()
                val conv = a.directWith(b)
                repeat(8) { a.post(conv.id, "m${it + 1}") }
                val t = b.chat.thread(conv.id)
                val opened = t.live()
                assertEquals(listOf("m6", "m7", "m8"), opened.messages.map { it.body })
                assertTrue(opened.hasOlder)
                t.loadOlder().ok("older 1")
                assertEquals((3..8).map { "m$it" }, t.state.value.messages.map { it.body })
                t.loadOlder().ok("older 2")
                val all = t.state.value
                assertEquals((1..8).map { "m$it" }, all.messages.map { it.body })
                assertFalse(all.hasOlder, "no older page after the first message")
                val seqs = all.messages.map { it.seq }
                assertEquals(seqs.sorted(), seqs)
                fact("paging: seqs $seqs")
                t.close()
            } finally {
                b.close()
            }
        }
    }

    @Test
    fun theInboxStreamNudgesTheConversationList() = e2e {
        withDevices(2) { (a, b) ->
            val conv = a.directWith(b)
            val first = a.post(conv.id, "opening line")
            val rows = kotlinx.coroutines.flow.MutableStateFlow<List<stapel.chat.api.model.ConversationResponse>?>(null)
            val collector = b.scope.launch {
                b.chat.inbox.conversations.mapNotNull { (it as? Resource.Ready)?.data }.collect { rows.value = it }
            }
            b.chat.inbox.start()
            b.chat.inbox.stream.filterNotNull().let { flow -> withTimeout(20.seconds) { flow.first { it.state == StreamState.Live } } }
            val initial = rows.await { r -> r?.any { it.id == conv.id && it.lastMessage?.seq?.toLong() == first } == true }!!
            val unreadBefore = initial.single { it.id == conv.id }.unreadCount

            a.post(conv.id, "nudge")
            val after = rows.await { r -> r?.firstOrNull()?.let { it.id == conv.id && it.lastMessage?.bodyPreview == "nudge" } == true }!!
            val row = after.first()
            val inboxFrames = b.sockets.seen.value.filterIsInstance<Seen.Text>()
                .mapNotNull { RealtimeWire.decode(it.text) }.filter { it.type == "chat.inbox" }
            fact("inbox: unread $unreadBefore → ${row.unreadCount}; chat.inbox frames ${inboxFrames.size}")
            assertNotNull(inboxFrames.firstOrNull())
            assertEquals(unreadBefore + 1, row.unreadCount)
            collector.cancel()
            b.chat.inbox.stop()
        }
    }
}
