package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.cache.CacheStoreFactory
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.model.OutboxEntry
import stapel.chat.model.isLinkWithheld
import stapel.chat.thread.ChatThread
import stapel.realtime.testing.ServerFrames
import stapel.result.TransportFailure
import stapel.runtime.NetworkStatus
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val UNAVAILABLE = "error.503.chat_attachment_unavailable"

/** A server that cannot check an attachment is asked again for a while, not for ever. */
@OptIn(ExperimentalCoroutinesApi::class)
class AttachmentRetryTest {
    private class Open(val fx: Fixture, val thread: ChatThread) {
        val sent: List<String?> get() = fx.calls(Ops.SEND).map { (it.body as SendMessageRequest).clientMsgId }
        val entry: OutboxEntry get() = thread.state.value.pending.first()
    }

    private suspend fun TestScope.openThread(limit: Duration = 3.minutes, stores: CacheStoreFactory = KeptStores()): Open {
        val fx = Fixture(this, stores = stores, attachmentRetryLimit = limit).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.api.on(Ops.SEND) { refusal(UNAVAILABLE, 503) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val socket = fx.server.nextConnection().accept()
        socket.awaitHello()
        socket.push(ServerFrames.welcome(STREAM, 0))
        socket.push(ServerFrames.replayDone(STREAM, 0))
        runCurrent()
        return Open(fx, thread)
    }

    private fun committed(seq: Int, id: String): FakeAnswer = FakeAnswer.Value(rest(seq, sender = ME, clientMsgId = id))

    private fun TestScope.after(time: Duration) {
        advanceTimeBy(time)
        runCurrent()
    }

    @Test
    fun afterThreeMinutesTheMessageIsMarkedNotSentAndTheNextOneGoes() = runTest {
        val open = openThread()
        val first = open.thread.send("with a file")
        val second = open.thread.send("just words")
        open.fx.api.on(Ops.SEND) { call ->
            if ((call.body as SendMessageRequest).clientMsgId == second) committed(1, second) else refusal(UNAVAILABLE, 503)
        }
        after(178.seconds)
        assertNull(open.entry.failure, "still trying")
        assertFalse(second in open.sent, "the later message never overtakes")
        after(4.seconds)
        assertEquals(UNAVAILABLE, open.entry.failure, "given up")
        assertEquals(listOf(first), open.thread.state.value.pending.map { it.clientMsgId })
        assertEquals(second, open.sent.last(), "the queue goes on")
        val tries = open.sent.size
        after(10.minutes)
        assertEquals(tries, open.sent.size, "nothing is sent by itself any more")

        open.fx.api.on(Ops.SEND) { committed(2, first) }
        open.thread.retry(first)
        runCurrent()
        assertEquals(first, open.sent.last(), "the same client_msg_id")
        assertEquals(emptyList(), open.thread.state.value.pending)
        open.thread.close()
    }

    @Test
    fun thePersonsRetryHasTheWholeTimeAgain() = runTest {
        val open = openThread()
        val id = open.thread.send("with a file")
        after(182.seconds)
        assertEquals(UNAVAILABLE, open.entry.failure)
        open.thread.retry(id)
        after(178.seconds)
        assertNull(open.entry.failure)
        after(4.seconds)
        assertEquals(UNAVAILABLE, open.entry.failure)
        open.thread.close()
    }

    @Test
    fun onlyThisAnswerHasALimit() = runTest {
        val open = openThread()
        for (answer in listOf(refusal("error.503.chat_access_unavailable", 503), FakeAnswer.Failure(TransportFailure.Offline()))) {
            open.fx.api.on(Ops.SEND) { answer }
            val id = open.thread.send("hello")
            after(1.hours)
            assertTrue(open.entry.waitingToRetry, "$answer")
            assertEquals(0, open.entry.unavailableMs)
            open.thread.discard(id)
            runCurrent()
        }
        open.thread.close()
    }

    @Test
    fun timeOfflineIsNotCounted() = runTest {
        val open = openThread()
        open.thread.send("with a file")
        after(20.seconds)
        val counted = open.entry.unavailableMs
        assertTrue(counted in 1..20_000, "$counted")
        open.fx.connectivity.set(NetworkStatus.Offline)
        open.fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        after(30.minutes)
        open.fx.api.on(Ops.SEND) { refusal(UNAVAILABLE, 503) }
        open.fx.connectivity.set(NetworkStatus.Online())
        runCurrent()
        assertNull(open.entry.failure)
        assertEquals(counted, open.entry.unavailableMs)
        after(3.minutes)
        assertEquals(UNAVAILABLE, open.entry.failure)
        open.thread.close()
    }

    @Test
    fun aPauseInWhichTheNetworkWentIsNotCountedEither() = runTest {
        val open = openThread()
        open.thread.send("with a file")
        runCurrent()
        open.fx.connectivity.set(NetworkStatus.Offline)
        after(3.seconds)
        open.fx.connectivity.set(NetworkStatus.Online())
        runCurrent()
        assertEquals(2, open.sent.size)
        assertEquals(0, open.entry.unavailableMs)
        open.thread.close()
    }

    @Test
    fun aRestartGoesOnFromTheTimeAlreadyWaited() = runTest {
        val stores = KeptStores()
        val before = openThread(stores = stores)
        val id = before.thread.send("with a file")
        after(80.seconds)
        val counted = before.entry.unavailableMs
        assertTrue(counted in 60_000..80_000, "$counted")
        before.thread.close()
        after(5.hours)

        val open = openThread(stores = stores)
        assertEquals(setOf<String?>(id), open.sent.toSet(), "tried again as soon as the conversation is open")
        assertNull(open.entry.failure, "the hours the app was closed are not held against it")
        assertEquals(counted, open.entry.unavailableMs)
        val left = 3.minutes - counted.milliseconds
        after(left - 2.seconds)
        assertNull(open.entry.failure)
        after(4.seconds)
        assertEquals(UNAVAILABLE, open.entry.failure)
        open.thread.close()
    }

    @Test
    fun aHostSetsTheLimitOrTakesItAway() = runTest {
        val never = openThread(Duration.INFINITE)
        never.thread.send("with a file")
        after(2.hours)
        assertTrue(never.entry.waitingToRetry)
        never.thread.close()
        val short = openThread(10.seconds)
        short.thread.send("with a file")
        after(11.seconds)
        assertEquals(UNAVAILABLE, short.entry.failure)
        short.thread.close()
        assertFailsWith<IllegalArgumentException> { ChatConfig({ "" }, { null }, attachmentRetryLimit = (-1).seconds) }
    }

    @Test
    fun aWithheldLinkIsToldFromAnAttachmentThatHasNone() {
        val withheld = AttachmentResponse(key = "file/a", type = "file", name = "a.pdf", metaReason = "not_authorized", variants = emptyList())
        assertTrue(withheld.isLinkWithheld)
        assertFalse(withheld.copy(href = "/a.pdf").isLinkWithheld, "the link came")
        assertFalse(withheld.copy(metaReason = null).isLinkWithheld, "a server that gives no links")
        assertFalse(withheld.copy(metaReason = "cdn_unavailable").isLinkWithheld)
    }
}
