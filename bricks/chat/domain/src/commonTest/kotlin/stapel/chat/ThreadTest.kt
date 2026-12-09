package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.api.model.ActivityResponse
import stapel.chat.api.model.MarkReadRequest
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.internal.ChatSpecs
import stapel.realtime.StreamState
import stapel.realtime.testing.FakeConnection
import stapel.realtime.testing.ServerFrames
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadTest {
    private suspend fun FakeConnection.live(seq: Long, payload: JsonObject) = push(ServerFrames.live(STREAM, seq, payload))

    @Test
    fun anEmptyCacheHydratesWithTheConversationsLastSeqReadBeforeThePageAsTheCursor() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 9)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(3), rest(2), rest(1), older = "1")) }
        val thread = fx.chat.thread(CONV)
        assertTrue(thread.open() is StapelResult.Ok)
        val c = fx.server.nextConnection()
        assertEquals("wss://api.test/ws/chat/c1", c.request.url)
        c.accept()
        assertEquals(9L, c.awaitHello())
        assertEquals(listOf(1L, 2L, 3L), thread.state.value.messages.map { it.seq })
        assertTrue(thread.state.value.hasOlder)
        assertEquals(listOf("GET", "HISTORY"), fx.api.calls.map { if (it.first == Ops.GET) "GET" else "HISTORY" })
    }

    @Test
    fun liveFramesUpsertPurgeAndPersistTheCursor() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 2)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(2), rest(1))) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, 2))
        c.live(3, wire(3))
        c.live(4, wire(seq = 1, revSeq = 4, body = "edited"))
        c.live(5, wire(seq = 2, revSeq = 5, deleted = true))
        runCurrent()
        assertEquals(listOf("m1", "m3"), thread.state.value.messages.map { it.id })
        assertEquals("edited", thread.state.value.messages.first().body)
        val stored = fx.cache.peek(ChatSpecs.thread(CONV))!!.data
        assertEquals(5L, stored.cursor)
        thread.close()

        // Reopened from the cache: no history call, and the hello resumes from the stored cursor.
        val again = fx.chat.thread(CONV)
        again.open()
        assertEquals(listOf("m1", "m3"), again.state.value.messages.map { it.id })
        assertEquals(1, fx.calls(Ops.HISTORY).size)
        assertEquals(5L, fx.server.nextConnection().accept().awaitHello())
    }

    @Test
    fun aSendIsPendingAtOnceAndConfirmedByItsClientMsgId() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val id = thread.send("hello")
        assertEquals("cid-1", id)
        assertEquals(listOf("hello"), thread.state.value.pending.map { it.body })
        assertNull(thread.state.value.pending.single().failure, "offline is not a refusal")
        val body = fx.calls(Ops.SEND).single().body as SendMessageRequest
        assertEquals("cid-1", body.clientMsgId)

        // Back online: the welcome flushes the outbox, the committed row replaces the bubble.
        fx.api.on(Ops.SEND) { FakeAnswer.Value(rest(1, sender = ME, body = "hello", clientMsgId = "cid-1")) }
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, 0))
        runCurrent()
        assertEquals(2, fx.calls(Ops.SEND).size)
        assertEquals(emptyList(), thread.state.value.pending)
        assertEquals(listOf("hello"), thread.state.value.messages.map { it.body })
        // The socket echo of the same row changes nothing.
        c.live(1, wire(1, sender = ME, body = "hello", clientMsgId = "cid-1"))
        runCurrent()
        assertEquals(1, thread.state.value.messages.size)
    }

    @Test
    fun aStoredOutboxReadBeforeTheAccountIsKnownIsShownAndSentOnceItIs() = runTest {
        // Before a reload: a send waits offline and is stored in the account's partition.
        val stores = KeptStores()
        val before = Fixture(this, stores = stores).apply { signIn() }
        before.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0)) }
        before.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        before.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val first = before.chat.thread(CONV)
        first.open()
        first.send("held")
        first.close()
        before.cache.close()

        // After it: the thread opens from its address before the session has named the account.
        val after = Fixture(this, stores = stores)
        after.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0)) }
        after.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        after.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val thread = after.chat.thread(CONV)
        thread.open()
        assertEquals(emptyList(), thread.state.value.pending, "no account yet: nothing to show")
        after.signIn()
        runCurrent()
        assertEquals(listOf("held"), thread.state.value.pending.map { it.body }, "shown as soon as the account is known, the socket still down")
        val c = after.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, 0))
        runCurrent()
        assertEquals(listOf("held"), after.calls(Ops.SEND).map { (it.body as SendMessageRequest).body }, "and tried in its turn")
        assertEquals(listOf("held"), after.cache.peek(ChatSpecs.outbox)?.data?.map { it.body }, "still offline: still stored")

        after.api.on(Ops.SEND) { FakeAnswer.Value(rest(1, sender = ME, body = "held", clientMsgId = "cid-1")) }
        thread.flush()
        runCurrent()
        assertEquals(emptyList(), thread.state.value.pending)
        assertEquals(listOf("held"), thread.state.value.messages.map { it.body })
        assertEquals(emptyList(), after.cache.peek(ChatSpecs.outbox)?.data.orEmpty())
    }

    @Test
    fun anotherAccountNeverSeesTheOutboxOfThePreviousOne() = runTest {
        val fx = Fixture(this, stores = KeptStores()).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        thread.send("mine")
        thread.close()
        fx.cache.setAccount("someone-else")
        assertEquals(emptyList(), fx.chat.outbox.entries(), "the next account's outbox is its own")
        fx.cache.setAccount(ME)
        assertEquals(listOf("mine"), fx.chat.outbox.entries().map { it.body }, "and the first account's is kept for it")
    }

    @Test
    fun theSocketEchoAloneConfirmsAPendingSend() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Timeout(stapel.result.TimeoutPhase.Request)) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        thread.send("hi")
        c.live(1, wire(1, sender = ME, body = "hi", clientMsgId = "cid-1"))
        runCurrent()
        assertEquals(emptyList(), thread.state.value.pending)
    }

    @Test
    fun aRefusalMarksThatSendFailedAndLaterOnesStillGo() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.api.on(Ops.SEND) { call ->
            val req = call.body as SendMessageRequest
            if (req.body == "x".repeat(5)) refusal("error.400.chat_body_too_long", 400) else FakeAnswer.Value(rest(1, sender = ME, body = req.body!!, clientMsgId = req.clientMsgId))
        }
        val thread = fx.chat.thread(CONV)
        thread.open()
        thread.send("x".repeat(5))
        thread.send("ok")
        val pending = thread.state.value.pending
        assertEquals("error.400.chat_body_too_long", pending.single().failure)
        assertEquals(listOf("ok"), thread.state.value.messages.map { it.body })
        thread.discard(pending.single().clientMsgId)
        assertEquals(emptyList(), thread.state.value.pending)
    }

    @Test
    fun aSocketErrorCarryingAClientMsgIdMarksThatEntryFailed() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Timeout(stapel.result.TimeoutPhase.Request)) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        val first = thread.send("too long")
        val second = thread.send("later")
        fun refusal(code: String, clientMsgId: String?) = ServerFrames.signal(
            STREAM, "error",
            JsonObject(mapOf("code" to JsonPrimitive(code), "message" to JsonPrimitive(code), "client_msg_id" to (clientMsgId?.let(::JsonPrimitive) ?: JsonNull))),
        )
        // An error without client_msg_id (or a null one), or for an id not in the outbox, touches nothing.
        c.push(ServerFrames.error(STREAM, "bad_envelope"))
        c.push(refusal("too_long", null))
        c.push(refusal("too_long", "not-ours"))
        // "unavailable" is the backend's retryable refusal: the entry keeps waiting.
        c.push(refusal("unavailable", first))
        runCurrent()
        assertEquals(listOf(null, null), thread.state.value.pending.map { it.failure })
        c.push(refusal("too_long", first))
        runCurrent()
        assertEquals(listOf(first to "too_long", second to null), thread.state.value.pending.map { it.clientMsgId to it.failure })
        assertEquals("too_long", fx.chat.outbox.entries().first { it.clientMsgId == first }.failure, "the failure is durable")
    }

    @Test
    fun resyncRehydratesOverRestThenHellosWithTheNewCursor() = runTest {
        val fx = Fixture(this).apply { signIn() }
        var lastSeq = 3
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = lastSeq)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(3), rest(2), rest(1))) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val c = fx.server.nextConnection().accept()
        assertEquals(3L, c.awaitHello())
        lastSeq = 900
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(900), rest(899), older = "899")) }
        c.push(ServerFrames.resync(STREAM, gap = 897, window = 500, serverSeq = 900))
        assertEquals(900L, c.awaitHello())
        // The held history is replaced by the fresh page: an old message edited inside the gap would
        // otherwise survive with its stale body. Older history is paged from REST, which is current.
        assertEquals(listOf(899L, 900L), thread.state.value.messages.map { it.seq })
        assertTrue(thread.state.value.hasOlder)
        assertEquals(StreamState.Resync, thread.state.value.stream?.state)
    }

    @Test
    fun readMarkersGoOverTheSocketWhenOpenOverRestOtherwiseAndNeverBack() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 5, myRead = 2)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.api.on(Ops.READ) { FakeAnswer.Value(stapel.chat.api.model.MarkReadResponse(updated = true, delivered = false)) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        thread.markRead(4) // socket not open yet
        assertEquals(4, (fx.calls(Ops.READ).single().body as MarkReadRequest).uptoSeq)
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        thread.markRead(3)
        thread.markRead(2)
        assertNull(c.pendingFrame(), "a marker never moves back")
        thread.markRead(5)
        val frame = c.awaitFrame()
        assertEquals("read", frame.type)
        assertEquals(JsonPrimitive(5L), frame.payload["upto_seq"])
        assertEquals(1, fx.calls(Ops.READ).size)
    }

    @Test
    fun othersActivityIsShownUntilItsTtlAndPresenceIsTheirs() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        fun activity(user: String) = JsonObject(
            mapOf("conversation_id" to JsonPrimitive(CONV), "user_id" to JsonPrimitive(user), "state" to JsonPrimitive("typing"), "ttl_s" to JsonPrimitive(6)),
        )
        c.push(ServerFrames.signal(STREAM, "chat.activity", activity(ME)))
        c.push(ServerFrames.signal(STREAM, "chat.activity", activity(PEER)))
        c.push(
            ServerFrames.signal(
                STREAM, "chat.presence.changed",
                JsonObject(
                    mapOf(
                        "conversation_id" to JsonPrimitive(CONV), "user_id" to JsonPrimitive(PEER), "online" to JsonPrimitive(true),
                        "last_seen_at" to JsonPrimitive("2026-08-24T10:01:00Z"), "online_until" to JsonPrimitive("2026-08-24T10:02:00Z"),
                    ),
                ),
            ),
        )
        runCurrent()
        assertEquals(listOf(PEER), thread.state.value.activity.map { it.userId })
        assertEquals(true, thread.state.value.conversation!!.participants!!.first { it.userId == PEER }.online)
        assertEquals(false, thread.state.value.conversation!!.participants!!.first { it.userId == ME }.online)
        advanceTimeBy(7.seconds)
        assertEquals(emptyList(), thread.state.value.activity)
    }

    @Test
    fun aMessageFromSomeoneEndsTheirTypingAtOnceAndOnlyTheirs() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        fun activity(user: String) = JsonObject(
            mapOf("conversation_id" to JsonPrimitive(CONV), "user_id" to JsonPrimitive(user), "state" to JsonPrimitive("typing"), "ttl_s" to JsonPrimitive(6)),
        )
        c.push(ServerFrames.signal(STREAM, "chat.activity", activity(PEER)))
        c.push(ServerFrames.signal(STREAM, "chat.activity", activity("u3")))
        runCurrent()
        assertEquals(listOf(PEER, "u3"), thread.state.value.activity.map { it.userId })
        // The peer's message arrives one second later: their "typing…" goes with it, not five seconds after.
        advanceTimeBy(1.seconds)
        c.live(1, wire(1, sender = PEER))
        runCurrent()
        assertEquals(listOf(1L), thread.state.value.messages.map { it.seq })
        assertEquals(listOf("u3"), thread.state.value.activity.map { it.userId }, "someone else still typing keeps their line")
    }

    @Test
    fun aLapsedActivityGoesEvenWhenTheClockLagsTheTimer() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(
            ServerFrames.signal(
                STREAM, "chat.activity",
                JsonObject(mapOf("conversation_id" to JsonPrimitive(CONV), "user_id" to JsonPrimitive(PEER), "state" to JsonPrimitive("typing"), "ttl_s" to JsonPrimitive(6))),
            ),
        )
        runCurrent()
        assertEquals(listOf(PEER), thread.state.value.activity.map { it.userId })
        // The app's clock is a wall clock; the timer is not. One that has not quite reached the deadline
        // when the timer fires must not keep the line for good.
        fx.clockLag(1.seconds)
        advanceTimeBy(7.seconds)
        assertEquals(emptyList(), thread.state.value.activity)
    }

    @Test
    fun theViewersActivityIsThrottledToItsTtl() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Value(ActivityResponse(state = "typing", ttlS = 6)) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        thread.setActivity()
        thread.setActivity()
        assertEquals(1, fx.calls(Ops.ACTIVITY).size)
        advanceTimeBy(7.seconds)
        thread.setActivity()
        assertEquals(2, fx.calls(Ops.ACTIVITY).size)
        assertNotNull(thread.state.value.conversation)
    }
}
