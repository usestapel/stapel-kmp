package stapel.chat

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.realtime.StreamState
import stapel.realtime.testing.ServerFrames
import stapel.result.StapelResult
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A thread screen left and opened again at once: the old screen's handle is still open (the swipe back's
 * exit animation) or still finishing its open while the new one starts. One conversation has one stream
 * subscription however many handles hold it, and a handle closed before its open finished never subscribes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ThreadLifecycleTest {
    private fun Fixture.answers(lastSeq: Int = 1) {
        api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = lastSeq)) }
        api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1))) }
    }

    /** What a thread screen's presenter does with its handle: open, hold while shown, close when it goes. */
    private fun kotlinx.coroutines.CoroutineScope.screen(fx: Fixture) = fx.chat.thread(CONV).let { handle ->
        handle to launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                handle.open()
                awaitCancellation()
            } finally {
                handle.close()
            }
        }
    }

    @Test
    fun twoHandlesOfOneConversationShareOneSubscription() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        val (first, firstScreen) = screen(fx)
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, 1))
        c.push(ServerFrames.replayDone(STREAM, 1))
        runCurrent()

        // The next screen opens while the previous one still holds its handle.
        val (second, secondScreen) = screen(fx)
        runCurrent()
        assertNull(fx.server.pendingConnection(), "no second socket for the same stream")
        assertEquals(StreamState.Live, second.state.value.stream?.state)

        firstScreen.cancel()
        runCurrent()
        c.push(ServerFrames.live(STREAM, 2, wire(2)))
        runCurrent()
        assertEquals(listOf(1L, 2L), second.state.value.messages.map { it.seq }, "the remaining handle still receives")
        assertEquals(listOf(1L, 2L), first.state.value.messages.map { it.seq })
        assertEquals(1, fx.server.connections.size)

        secondScreen.cancel()
        runCurrent()
        // The last handle let the stream go: the next open subscribes afresh.
        val (_, thirdScreen) = screen(fx)
        fx.server.nextConnection().accept().awaitHello()
        assertEquals(2, fx.server.connections.size)
        thirdScreen.cancel()
    }

    @Test
    fun aScreenLeftWhileItsRefreshIsInFlightNeverSubscribesLate() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        // A thread seen before: it opens from the cache and refreshes the conversation row.
        val seen = fx.chat.thread(CONV)
        assertTrue(seen.open() is StapelResult.Ok)
        fx.server.nextConnection().accept().awaitHello()
        seen.close()
        runCurrent()

        val slowRefresh = fx.hold(Ops.GET)
        val (_, oldScreen) = screen(fx)
        runCurrent()
        oldScreen.cancel() // swiped back while the refresh is in flight
        runCurrent()

        val (fresh, freshScreen) = screen(fx) // opened again at once; its refresh answers first
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        runCurrent()

        slowRefresh.complete(Unit) // the old screen's answer arrives after all
        runCurrent()
        assertNull(fx.server.pendingConnection(), "the left screen did not subscribe")
        assertEquals(2, fx.server.connections.size)
        c.push(ServerFrames.welcome(STREAM, 1))
        c.push(ServerFrames.replayDone(STREAM, 1))
        runCurrent()
        assertEquals(StreamState.Live, fresh.state.value.stream?.state)
        freshScreen.cancel()
    }

    @Test
    fun aHandleClosedBeforeItsOpenFinishedLeavesNoSubscription() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        val slow = fx.hold(Ops.GET)
        val (_, screen) = screen(fx)
        runCurrent()
        screen.cancel()
        runCurrent()
        slow.complete(Unit)
        runCurrent()
        assertNull(fx.server.pendingConnection(), "nothing subscribed for a screen that is gone")

        // The same conversation can be opened again and subscribes normally.
        val again = fx.chat.thread(CONV)
        assertTrue(again.open() is StapelResult.Ok)
        fx.server.nextConnection().accept().awaitHello()
        again.close()
    }
}
