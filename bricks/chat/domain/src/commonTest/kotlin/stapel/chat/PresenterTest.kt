package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.chat.model.toChatMessage
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.presentation.itemsOf
import stapel.chat.thread.ThreadState
import stapel.mvi.PresenterContext
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

@OptIn(ExperimentalCoroutinesApi::class)
class PresenterTest {
    @Test
    fun readByAllNeedsEveryOtherParticipantsMarker() {
        val state = ThreadState(
            CONV,
            messages = listOf(rest(1, sender = ME).toChatMessage(), rest(2, sender = ME).toChatMessage(), rest(3).toChatMessage()),
            conversation = conversation(peerRead = 1),
        )
        val items = itemsOf(state, ME).map { it as ThreadItem.Message }
        assertEquals(listOf(true, false, false), items.map { it.readByAll })
        assertEquals(listOf(true, true, false), items.map { it.mine })
    }

    @Test
    fun sendClearsTheComposerAndShowsAPendingBubble() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1))) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        presenter.dispatch(ThreadIntent.ComposerChanged("  hi  "))
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        val state = presenter.state.value
        assertEquals("", state.composer)
        assertIs<ThreadItem.Message>(state.items.first())
        assertEquals("hi", (state.items.last() as ThreadItem.Pending).entry.body)
    }
}
