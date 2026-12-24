package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadPresenter
import stapel.mvi.PresenterContext
import stapel.realtime.testing.FakeConnection
import stapel.realtime.testing.ServerFrames
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.wire.OperationCall
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Finding the message a link or a push names: held, then replayed, then older by its own position. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkedMessageTest {
    private fun OperationCall<*>.arg(name: String): String? = query.firstOrNull { it.first == name }?.second

    /** A server with messages 1..[last]; history pages end where the asked anchor and limit say. */
    private fun Fixture.history(last: Int) {
        api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = last)) }
        api.on(Ops.HISTORY) { call ->
            val anchor = call.arg("anchor")?.toInt() ?: (last + 1)
            val limit = call.arg("limit")!!.toInt()
            val seqs = (anchor - 1 downTo maxOf(1, anchor - limit)).toList()
            FakeAnswer.Value(page(*seqs.map { rest(it) }.toTypedArray(), older = seqs.lastOrNull()?.takeIf { it > 1 }?.toString()))
        }
        api.on(Ops.MESSAGE) { call ->
            val seq = call.pathParams.last().removePrefix("m").toIntOrNull()
            if (seq == null || seq > last) refusal("error.404.chat_message_not_found", 404) else FakeAnswer.Value(rest(seq))
        }
    }

    private suspend fun TestScope.shown(fx: Fixture): ThreadPresenter {
        fx.signIn()
        return ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope)).also { runCurrent() }
    }

    private suspend fun FakeConnection.settle(upTo: Long) {
        push(ServerFrames.replayDone(STREAM, upTo))
    }

    private fun ThreadPresenter.holds(id: String) = state.value.thread.messages.any { it.id == id }

    private fun Fixture.olderPages() = calls(Ops.HISTORY).count { it.arg("anchor") != null }

    @Test
    fun aMessageNotReplayedYetIsWaitedForWithoutPagingHistory() = runTest {
        val fx = Fixture(this).apply { history(500) }
        val presenter = shown(fx)
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        presenter.dispatch(ThreadIntent.ShowMessage("m501"))
        runCurrent()
        assertEquals("m501", presenter.state.value.focus)
        c.push(ServerFrames.welcome(STREAM, 501))
        runCurrent()
        assertEquals("m501", presenter.state.value.focus, "the replay is not over")
        c.push(ServerFrames.replay(STREAM, 501, wire(501)))
        c.settle(501)
        runCurrent()
        assertTrue(presenter.holds("m501"))
        assertEquals("m501", presenter.state.value.focus, "held for the screen to scroll to")
        assertEquals(0, fx.olderPages())
        assertEquals(0, fx.calls(Ops.MESSAGE).size)
        presenter.dispatch(ThreadIntent.MessageShown)
        runCurrent()
        assertNull(presenter.state.value.focus)
    }

    @Test
    fun aThreadWithNoOlderHistoryKeepsTheRequestUntilTheReplaySettles() = runTest {
        val fx = Fixture(this).apply { history(3) }
        val presenter = shown(fx)
        presenter.dispatch(ThreadIntent.ShowMessage("m4"))
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        runCurrent()
        assertEquals("m4", presenter.state.value.focus)
        c.push(ServerFrames.welcome(STREAM, 4))
        c.push(ServerFrames.replay(STREAM, 4, wire(4)))
        runCurrent()
        assertTrue(presenter.holds("m4"))
        assertEquals("m4", presenter.state.value.focus)
    }

    @Test
    fun anOlderMessageIsReachedByItsPositionInOneRequest() = runTest {
        val fx = Fixture(this).apply { history(500) }
        val presenter = shown(fx)
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, 500))
        c.settle(500)
        presenter.dispatch(ThreadIntent.ShowMessage("m300"))
        runCurrent()
        assertTrue(presenter.holds("m300"))
        assertEquals("m300", presenter.state.value.focus)
        assertEquals(1, fx.olderPages())
        assertEquals((300L..500L).toList(), presenter.state.value.thread.messages.map { it.seq }.filter { it >= 300 }, "no hole above it")
    }

    @Test
    fun aMessageTooFarBackIsGivenUpWithoutPaging() = runTest {
        val fx = Fixture(this).apply { history(5000) }
        val presenter = shown(fx)
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, 5000))
        c.settle(5000)
        presenter.dispatch(ThreadIntent.ShowMessage("m7"))
        runCurrent()
        assertNull(presenter.state.value.focus)
        assertEquals(0, fx.olderPages())
    }

    @Test
    fun aMessageTheServerDoesNotHaveIsGivenUp() = runTest {
        val fx = Fixture(this).apply { history(500) }
        val presenter = shown(fx)
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, 500))
        c.settle(500)
        presenter.dispatch(ThreadIntent.ShowMessage("gone"))
        runCurrent()
        assertNull(presenter.state.value.focus)
        assertEquals(0, fx.olderPages())
    }

    @Test
    fun withoutASocketAnOlderMessageIsStillFoundAndANewOneIsStillWaitedFor() = runTest {
        val fx = Fixture(this).apply { history(500) }
        val presenter = shown(fx)
        presenter.dispatch(ThreadIntent.ShowMessage("m300"))
        advanceTimeBy(10.seconds)
        assertTrue(presenter.holds("m300"))

        fx.api.on(Ops.MESSAGE) { FakeAnswer.Failure(TransportFailure.Offline()) }
        presenter.dispatch(ThreadIntent.ShowMessage("m501"))
        advanceTimeBy(60.seconds)
        assertEquals("m501", presenter.state.value.focus)
        assertTrue(presenter.state.value.thread.loadingOlder.not())
    }
}
