package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.chat.api.model.PatchedEditMessageRequest
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.model.toChatMessage
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.presentation.itemsOf
import stapel.chat.presentation.readMarkerOf
import stapel.chat.thread.ThreadState
import stapel.mvi.PresenterContext
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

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

    @Test
    fun aReplySendsReplyToAndClearsTheReplyTarget() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1))) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        presenter.dispatch(ThreadIntent.ReplyTo("m1"))
        presenter.dispatch(ThreadIntent.ComposerChanged("yes"))
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertNull(presenter.state.value.replyTo)
        assertEquals("m1", (fx.calls(Ops.SEND).single().body as SendMessageRequest).replyTo)
        assertEquals("m1", (presenter.state.value.items.last() as ThreadItem.Pending).entry.replyTo)
    }

    @Test
    fun anEditTakesTheComposerSavesWithPatchAndGivesTheDraftBack() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1, sender = ME, body = "helo"), rest(2))) }
        fx.api.on(Ops.EDIT) { FakeAnswer.Value(rest(1, revSeq = 3, sender = ME, body = "hello")) }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        presenter.dispatch(ThreadIntent.ComposerChanged("draft"))
        runCurrent()
        presenter.dispatch(ThreadIntent.StartEdit("m2"))
        runCurrent()
        assertNull(presenter.state.value.editing, "another person's message is not editable")
        presenter.dispatch(ThreadIntent.StartEdit("m1"))
        runCurrent()
        assertEquals("helo", presenter.state.value.composer)
        presenter.dispatch(ThreadIntent.StartEdit(null))
        runCurrent()
        assertEquals("draft", presenter.state.value.composer, "cancel gives the draft back")
        presenter.dispatch(ThreadIntent.StartEdit("m1"))
        runCurrent()
        presenter.dispatch(ThreadIntent.ComposerChanged("hello"))
        runCurrent()
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertNull(presenter.state.value.editing)
        assertEquals("draft", presenter.state.value.composer)
        val patch = fx.calls(Ops.EDIT).single().body as PatchedEditMessageRequest
        assertEquals("hello", patch.body.let { (it as stapel.wire.Maybe.Present).value })
        assertEquals(0, fx.calls(Ops.SEND).size, "an edit never sends a new message")
    }

    @Test
    fun theLandingPointIsTheOldestUnreadFromOthersAsTheThreadOpenedAndReadingDoesNotMoveIt() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 6, myRead = 2)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1), rest(2), rest(3, sender = ME), rest(4), rest(5), rest(6, deleted = true))) }
        fx.api.on(Ops.READ) { FakeAnswer.Value(stapel.chat.api.model.MarkReadResponse(updated = true, delivered = false)) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        assertEquals(4L, presenter.state.value.firstUnreadSeq, "own message 3 and the tombstone are not unread")
        presenter.dispatch(ThreadIntent.Viewed(5))
        runCurrent()
        assertEquals(5L, readMarkerOf(presenter.state.value.thread, ME), "the marker moved")
        assertEquals(4L, presenter.state.value.firstUnreadSeq, "the landing point did not")
    }

    @Test
    fun nothingUnreadLandsNowhere() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 2, myRead = 2)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1), rest(2))) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        assertNull(presenter.state.value.firstUnreadSeq)
    }
}
