package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.model.OutboxEntry
import stapel.chat.thread.ChatThread
import stapel.realtime.testing.FakeConnection
import stapel.realtime.testing.ServerFrames
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.TransportFailure
import stapel.runtime.NetworkStatus
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A send that failed for a reason that may pass is sent again by itself, with the socket left alive. */
@OptIn(ExperimentalCoroutinesApi::class)
class OutboxRetryTest {
    private class Open(val fx: Fixture, val thread: ChatThread, val socket: FakeConnection) {
        val sent: List<SendMessageRequest> get() = fx.calls(Ops.SEND).map { it.body as SendMessageRequest }
        val entry: OutboxEntry get() = thread.state.value.pending.single()
    }

    /** An open thread whose socket is live and whose sends are answered with a 503. */
    private suspend fun TestScope.openThread(): Open {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.api.on(Ops.SEND) { unavailable() }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val socket = fx.server.nextConnection().accept()
        socket.awaitHello()
        socket.push(ServerFrames.welcome(STREAM, 0))
        socket.push(ServerFrames.replayDone(STREAM, 0))
        runCurrent()
        return Open(fx, thread, socket)
    }

    private fun unavailable(): FakeAnswer = refusal("error.503.unavailable", 503)

    private fun committed(seq: Int, id: String): FakeAnswer = FakeAnswer.Value(rest(seq, sender = ME, clientMsgId = id))

    private fun TestScope.after(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun aServerFaultWithTheSocketAliveWaitsAndSendsAgainWithTheSameId() = runTest {
        val open = openThread()
        val id = open.thread.send("hello")
        runCurrent()
        assertTrue(open.entry.waitingToRetry)
        assertEquals(1, open.entry.attempts)
        assertNotNull(open.entry.retryAt)
        assertNull(open.entry.failure)

        after(4_400)
        assertEquals(1, open.sent.size, "not before the pause is over")
        open.fx.api.on(Ops.SEND) { committed(1, id) }
        after(700)
        assertEquals(listOf(id, id), open.sent.map { it.clientMsgId })
        assertEquals(emptyList(), open.thread.state.value.pending)
        assertEquals(listOf(id), open.thread.state.value.messages.map { it.clientMsgId })
        after(5.minutes.inWholeMilliseconds)
        assertEquals(2, open.sent.size)
        open.thread.close()
    }

    @Test
    fun thePausesDoubleUpToOneMinute() = runTest {
        val open = openThread()
        val at = mutableListOf<Long>()
        open.fx.api.on(Ops.SEND) {
            at += testScheduler.currentTime
            unavailable()
        }
        open.thread.send("hello")
        after(5.minutes.inWholeMilliseconds)
        val gaps = at.zipWithNext { earlier, later -> later - earlier }
        // The jitter takes at most a tenth off a pause.
        for ((i, pause) in listOf(5, 10, 20, 40, 60, 60).withIndex()) {
            assertTrue(gaps[i] in pause * 900L..pause * 1000L, "pause ${i + 1} of $pause s was ${gaps[i]} ms")
        }
        open.thread.close()
    }

    @Test
    fun theNetworkComingBackSendsAtOnce() = runTest {
        val open = openThread()
        open.fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val id = open.thread.send("hello")
        runCurrent()
        open.fx.connectivity.set(NetworkStatus.Offline)
        runCurrent()
        assertEquals(1, open.sent.size)
        open.fx.api.on(Ops.SEND) { committed(1, id) }
        open.fx.connectivity.set(NetworkStatus.Online())
        runCurrent()
        assertEquals(2, open.sent.size)
        assertEquals(emptyList(), open.thread.state.value.pending)
        open.thread.close()
    }

    @Test
    fun aDiscardedEntryIsNotSentAgain() = runTest {
        val open = openThread()
        val id = open.thread.send("hello")
        after(1_000)
        open.thread.discard(id)
        after(5.minutes.inWholeMilliseconds)
        assertEquals(1, open.sent.size)
        assertEquals(emptyList(), open.thread.state.value.pending)
        open.thread.close()
    }

    @Test
    fun aRefusalEndsTheRetries() = runTest {
        val open = openThread()
        open.thread.send("hello")
        runCurrent()
        open.fx.api.on(Ops.SEND) { refusal("error.403.chat_not_participant", 403) }
        after(5_100)
        assertEquals(2, open.sent.size)
        assertEquals("error.403.chat_not_participant", open.entry.failure)
        assertFalse(open.entry.waitingToRetry)
        assertNull(open.entry.retryAt)
        after(5.minutes.inWholeMilliseconds)
        assertEquals(2, open.sent.size)
        open.thread.close()
    }

    @Test
    fun signingOutStopsTheRetries() = runTest {
        val open = openThread()
        open.thread.send("hello")
        runCurrent()
        open.fx.viewer = null
        open.fx.cache.setAccount(null)
        after(5.minutes.inWholeMilliseconds)
        assertEquals(1, open.sent.size)
    }

    @Test
    fun anotherAccountTakingOverStopsTheRetries() = runTest {
        val open = openThread()
        open.thread.send("hello")
        runCurrent()
        open.fx.viewer = "u3"
        open.fx.cache.setAccount("u3")
        after(5.minutes.inWholeMilliseconds)
        assertEquals(1, open.sent.size)
    }

    @Test
    fun aClosedThreadHasNoRetryTimerAndAnOpenedOneResumes() = runTest {
        val open = openThread()
        val id = open.thread.send("hello")
        runCurrent()
        open.thread.close()
        after(5.minutes.inWholeMilliseconds)
        assertEquals(1, open.sent.size)

        open.fx.api.on(Ops.SEND) { committed(1, id) }
        val again = open.fx.chat.thread(CONV)
        again.open()
        runCurrent()
        assertEquals(listOf(id, id), open.sent.map { it.clientMsgId })
        assertEquals(emptyList(), again.state.value.pending)
        again.close()
    }

    @Test
    fun aRateLimitIsWaitedOutEvenWhenTheNetworkComesBack() = runTest {
        val open = openThread()
        open.fx.api.on(Ops.SEND) {
            val envelope = ErrorEnvelope(ErrorCode("error.429.rate_limit"), 429, ErrorParams(emptyMap()), serverText = "slow down")
            FakeAnswer.Failure(TransportFailure.RateLimited(30.seconds, envelope))
        }
        val id = open.thread.send("hello")
        runCurrent()
        open.fx.connectivity.set(NetworkStatus.Offline)
        runCurrent()
        open.fx.connectivity.set(NetworkStatus.Online())
        val second = open.thread.send("again")
        runCurrent()
        assertEquals(1, open.sent.size, "neither the network nor a new message overrides Retry-After")
        assertTrue(open.thread.state.value.pending.all { it.waitingToRetry })
        after(29_000)
        assertEquals(1, open.sent.size)
        open.fx.api.on(Ops.SEND) { call -> (call.body as SendMessageRequest).clientMsgId!!.let { committed(if (it == id) 1 else 2, it) } }
        after(1_100)
        assertEquals(listOf(id, id, second), open.sent.map { it.clientMsgId })
        assertEquals(emptyList(), open.thread.state.value.pending)
        open.thread.close()
    }

    @Test
    fun tryAgainSendsAWaitingEntryAtOnceAndLaterOnesFollowInOrder() = runTest {
        val open = openThread()
        val first = open.thread.send("one")
        val second = open.thread.send("two")
        runCurrent()
        assertEquals(listOf(first, first), open.sent.map { it.clientMsgId }, "the later message never overtakes")
        assertTrue(open.thread.state.value.pending.all { it.waitingToRetry })
        open.fx.api.on(Ops.SEND) { call -> (call.body as SendMessageRequest).clientMsgId!!.let { committed(if (it == first) 1 else 2, it) } }
        open.thread.retry(second)
        runCurrent()
        assertEquals(listOf(first, first, first, second), open.sent.map { it.clientMsgId })
        assertEquals(emptyList(), open.thread.state.value.pending)
        open.thread.close()
    }

    @Test
    fun aRetryableRefusalOverTheSocketWaitsAndIsSentAgain() = runTest {
        val open = openThread()
        open.fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val id = open.thread.send("hello")
        runCurrent()
        val refused = JsonObject(mapOf("code" to JsonPrimitive("unavailable"), "client_msg_id" to JsonPrimitive(id)))
        open.socket.push(ServerFrames.signal(STREAM, "error", refused))
        runCurrent()
        assertNull(open.entry.failure)
        assertTrue(open.entry.waitingToRetry)
        open.fx.api.on(Ops.SEND) { committed(1, id) }
        after(10_100)
        assertEquals(emptyList(), open.thread.state.value.pending)
        open.thread.close()
    }

    @Test
    fun aTimedOutRequestWaitsToo() = runTest {
        val open = openThread()
        open.fx.api.on(Ops.SEND) { refusal("error.408.timeout", 408) }
        open.thread.send("hello")
        runCurrent()
        assertNull(open.entry.failure)
        assertTrue(open.entry.waitingToRetry)
        open.thread.close()
    }
}
