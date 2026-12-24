package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.chat.presentation.ThreadEffect
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadPresenter
import stapel.mvi.PresenterContext
import stapel.realtime.testing.ServerFrames
import stapel.result.TransportFailure
import stapel.runtime.AppPhase
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What a thread screen does over its life: retries while looked at, a search given up, an account taking over. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreenLifeTest {
    private fun Fixture.history() {
        api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 500)) }
        api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(500), rest(499), older = "499")) }
        api.on(Ops.MESSAGE) { FakeAnswer.Value(rest(300)) }
        api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
    }

    private fun TestScope.screen(fx: Fixture) = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope)).also { runCurrent() }

    private fun TestScope.dispatch(presenter: ThreadPresenter, intent: ThreadIntent) {
        presenter.dispatch(intent)
        runCurrent()
    }

    @Test
    fun theCapabilitiesAreAskedAgainOnlyForAScreenInTheForegroundAndEverLessOften() = runTest {
        val fx = Fixture(this).apply { history(); api.on(Ops.CAPABILITIES) { FakeAnswer.Failure(TransportFailure.Offline()) }; signIn() }
        val presenter = screen(fx)
        fun reads() = fx.calls(Ops.CAPABILITIES).size
        fun pass(time: kotlin.time.Duration) {
            advanceTimeBy(time)
            runCurrent()
        }
        var seen = reads()
        pass(10.minutes)
        assertEquals(seen, reads(), "no chat screen is shown")

        dispatch(presenter, ThreadIntent.OnScreen(true))
        for (wait in listOf(30, 60, 120, 240, 300, 300)) {
            pass((wait - 5).seconds)
            assertEquals(seen, reads(), "before ${wait}s")
            pass(5.seconds)
            assertEquals(++seen, reads(), "after ${wait}s")
        }

        fx.lifecycle.set(AppPhase.Background)
        pass(30.minutes)
        assertEquals(seen, reads(), "the app is in the background")
        fx.lifecycle.set(AppPhase.Foreground)
        dispatch(presenter, ThreadIntent.OnScreen(false))
        pass(30.minutes)
        assertEquals(seen, reads(), "the screen is covered")
    }

    @Test
    fun aSearchGivenUpInTheMiddleOfAPageLeavesNothingLoading() = runTest {
        val fx = Fixture(this).apply { history(); signIn() }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, 500))
        c.push(ServerFrames.replayDone(STREAM, 500))
        runCurrent()
        fx.stalled += Ops.HISTORY
        val search = backgroundScope.launch { thread.find("m300") }
        runCurrent()
        assertTrue(thread.state.value.loadingOlder)
        search.cancel()
        runCurrent()
        assertFalse(thread.state.value.loadingOlder)
    }

    @Test
    fun aMessageSentWhileALinkIsStillBeingSoughtEndsTheSearch() = runTest {
        val fx = Fixture(this).apply { history(); api.on(Ops.MESSAGE) { FakeAnswer.Failure(TransportFailure.Offline()) }; signIn() }
        val presenter = screen(fx)
        dispatch(presenter, ThreadIntent.ShowMessage("m300"))
        assertEquals("m300", presenter.state.value.focus)
        dispatch(presenter, ThreadIntent.ComposerChanged("hello"))
        dispatch(presenter, ThreadIntent.Send)
        assertNull(presenter.state.value.focus)
    }

    @Test
    fun aLookupWithNoNetworkIsNotCalledAMessageNotFound() = runTest {
        val fx = Fixture(this).apply { history(); signIn() }
        val presenter = screen(fx)
        val effects = mutableListOf<ThreadEffect>()
        backgroundScope.launch { presenter.effects.toList(effects) }
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, 500))
        c.push(ServerFrames.replayDone(STREAM, 500))
        runCurrent()
        fun seek(id: String) {
            dispatch(presenter, ThreadIntent.ShowMessage(id))
            advanceTimeBy(10.minutes)
            runCurrent()
            assertNull(presenter.state.value.focus)
        }

        fx.api.on(Ops.MESSAGE) { FakeAnswer.Failure(TransportFailure.Offline()) }
        seek("m300")
        // The position is known, the pages up to it cannot be read.
        fx.api.on(Ops.MESSAGE) { FakeAnswer.Value(rest(300)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        seek("m300")
        assertEquals(emptyList(), effects.filterIsInstance<ThreadEffect.LinkedMessageMissing>())
        assertEquals(listOf(499L, 500L), presenter.state.value.thread.messages.map { it.seq }, "the thread is as it was")

        fx.api.on(Ops.MESSAGE) { refusal("error.404.chat_message_not_found", 404) }
        seek("gone")
        assertEquals(1, effects.filterIsInstance<ThreadEffect.LinkedMessageMissing>().size)
    }

    @Test
    fun anotherAccountGetsNothingOfTheDraftOfTheOneBefore() = runTest {
        val fx = Fixture(this).apply { history(); signIn() }
        val first = screen(fx)
        dispatch(first, ThreadIntent.ComposerChanged("first"))

        fx.viewer = "u3"
        fx.signIn()
        runCurrent()
        assertEquals("", first.state.value.composer, "the screen of the account before shows nothing of it")
        val second = screen(fx)
        assertEquals("", second.state.value.composer)
        dispatch(second, ThreadIntent.ComposerChanged("second"))
        assertEquals("second", second.state.value.composer)
        assertEquals("second", fx.chat.drafts["u3", CONV]?.text)
    }
}
