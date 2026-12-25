package stapel.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.api.model.PatchedEditMessageRequest
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.model.SendRefusal
import stapel.chat.model.catalogCode
import stapel.chat.api.error.ChatErrorCatalog
import stapel.chat.api.wire.ChatWire
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.chat.model.refusal
import stapel.chat.presentation.ThreadEffect
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.presentation.readMarkerOf
import stapel.mvi.PresenterContext
import stapel.realtime.testing.ServerFrames
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.wire.Maybe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a one-to-one thread must hold: the other person's markers, what was being written, one message per send. */
@OptIn(ExperimentalCoroutinesApi::class)
class DirectThreadTest {
    private fun Fixture.answers(peerRead: () -> Int = { 0 }) {
        api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 9, peerRead = peerRead())) }
        api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(9, sender = ME), rest(8), rest(7, sender = ME))) }
        api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
    }

    private fun readBy(user: String, seq: Long) = ServerFrames.signal(
        STREAM, "chat.read",
        JsonObject(mapOf("conversation_id" to JsonPrimitive(CONV), "user_id" to JsonPrimitive(user), "last_read_seq" to JsonPrimitive(seq))),
    )

    /** A thread screen's presenter with a life of its own: [Screen.leave] is the screen going away. */
    private class Screen(val presenter: ThreadPresenter, private val scope: CoroutineScope) {
        fun leave() = scope.cancel()
    }

    private fun TestScope.screen(fx: Fixture, conversation: String = CONV): Screen {
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext.job))
        return Screen(ThreadPresenter(fx.chat, conversation, PresenterContext(scope)), scope)
    }

    private fun TestScope.dispatch(screen: Screen, vararg intents: ThreadIntent) {
        intents.forEach { screen.presenter.dispatch(it) }
        runCurrent()
    }

    @Test
    fun aRehydrationReadBeforeTheOthersMarkerMovedDoesNotMoveItBack() = runTest {
        val fx = Fixture(this).apply { signIn(); answers { 7 } }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(readBy(PEER, 9))
        runCurrent()
        assertEquals(9L, readMarkerOf(thread.state.value, PEER))
        // The row the server answers was read before the marker moved.
        c.push(ServerFrames.resync(STREAM, gap = 1, window = 1, serverSeq = 9))
        c.awaitHello()
        assertEquals(9L, readMarkerOf(thread.state.value, PEER), "what they read stays read")
    }

    @Test
    fun aRefreshedConversationRowDoesNotMoveTheOthersMarkerBack() = runTest {
        val fx = Fixture(this).apply { signIn(); answers { 7 } }
        val first = fx.chat.thread(CONV)
        first.open()
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(readBy(PEER, 9))
        runCurrent()
        first.close()
        runCurrent()
        // Opened again from the cache: the row is refreshed over REST, still with the older marker.
        val again = fx.chat.thread(CONV)
        again.open()
        runCurrent()
        assertEquals(2, fx.calls(Ops.GET).size)
        assertEquals(9L, readMarkerOf(again.state.value, PEER))
    }

    @Test
    fun aDraftOutlivesItsScreenAndBelongsToItsConversation() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        val screen = screen(fx)
        runCurrent()
        dispatch(screen, ThreadIntent.ReplyTo("m8"), ThreadIntent.ComposerChanged("half a thought"))
        screen.leave()
        runCurrent()

        val other = screen(fx, "c2")
        runCurrent()
        assertEquals("", other.presenter.state.value.composer, "another conversation has its own draft")
        other.leave()

        val again = screen(fx)
        assertEquals("half a thought", again.presenter.state.value.composer, "there from the first frame")
        runCurrent()
        assertEquals("half a thought", again.presenter.state.value.composer)
        assertEquals("m8", again.presenter.state.value.replyTo)
    }

    @Test
    fun aSentDraftIsGoneAndAnEditLeftUnsavedGivesTheDraftUnderItBack() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val screen = screen(fx)
        runCurrent()
        dispatch(screen, ThreadIntent.ComposerChanged("sent"), ThreadIntent.Send)
        dispatch(screen, ThreadIntent.ComposerChanged("next"), ThreadIntent.StartEdit("m9"), ThreadIntent.ComposerChanged("edited"))
        screen.leave()
        runCurrent()
        val again = screen(fx)
        runCurrent()
        assertEquals("next", again.presenter.state.value.composer, "neither the sent text nor the edit is a draft")
        assertNull(again.presenter.state.value.editing)
        dispatch(again, ThreadIntent.ComposerChanged(""))
        again.leave()
        runCurrent()
        assertEquals("", screen(fx).presenter.state.value.composer, "an emptied composer keeps nothing")
    }

    @Test
    fun aFailedEditKeepsItsTextAndIsSavedByTheNextSend() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        fx.api.on(Ops.EDIT) { refusal("error.503.chat_blocks_unavailable", 503) }
        val screen = screen(fx)
        val effects = mutableListOf<ThreadEffect>()
        backgroundScope.launch { screen.presenter.effects.toList(effects) }
        runCurrent()
        dispatch(screen, ThreadIntent.ComposerChanged("draft"), ThreadIntent.StartEdit("m9"), ThreadIntent.ComposerChanged("better"), ThreadIntent.Send)
        val failed = screen.presenter.state.value
        assertEquals("m9", failed.editing, "still editing")
        assertEquals("better", failed.composer, "the text is kept")
        assertTrue(failed.canSend, "and can be saved again")
        assertIs<ThreadEffect.Failed>(effects.single())

        fx.api.on(Ops.EDIT) { FakeAnswer.Value(rest(9, revSeq = 10, sender = ME, body = "better")) }
        dispatch(screen, ThreadIntent.Send)
        val saved = screen.presenter.state.value
        assertNull(saved.editing)
        assertEquals("draft", saved.composer, "the draft under the edit comes back once it is saved")
        assertEquals("better", saved.thread.messages.last().body)
        assertEquals(listOf("better", "better"), fx.calls(Ops.EDIT).map { ((it.body as PatchedEditMessageRequest).body as Maybe.Present).value })
        assertEquals(0, fx.calls(Ops.SEND).size)
    }

    @Test
    fun anEditBeingSavedIsNotSavedTwice() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        fx.api.on(Ops.EDIT) { FakeAnswer.Value(rest(9, revSeq = 10, sender = ME, body = "better")) }
        val gate = fx.hold(Ops.EDIT)
        val screen = screen(fx)
        runCurrent()
        dispatch(screen, ThreadIntent.StartEdit("m9"), ThreadIntent.ComposerChanged("better"), ThreadIntent.Send, ThreadIntent.Send)
        assertTrue(screen.presenter.state.value.savingEdit)
        assertTrue(!screen.presenter.state.value.canSend)
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, fx.calls(Ops.EDIT).size)
        assertNull(screen.presenter.state.value.editing)
    }

    @Test
    fun aRefusedSendSaysNoReasonAndItsRetryIsTheSameMessage() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        fx.api.on(Ops.SEND) { refusal("error.403.chat_send_refused", 403) }
        val screen = screen(fx)
        runCurrent()
        dispatch(screen, ThreadIntent.ComposerChanged("hello"), ThreadIntent.Send)
        val entry = assertIs<ThreadItem.Pending>(screen.presenter.state.value.items.last()).entry
        assertIs<SendRefusal.Refused>(entry.refusal)
        assertTrue(screen.presenter.state.value.thread.access.canWrite, "the server names no state of the room")

        fx.api.on(Ops.SEND) { FakeAnswer.Value(rest(10, sender = ME, body = "hello", clientMsgId = entry.clientMsgId)) }
        dispatch(screen, ThreadIntent.Retry(entry.clientMsgId), ThreadIntent.Retry(entry.clientMsgId))
        assertEquals(setOf<String?>(entry.clientMsgId), fx.calls(Ops.SEND).map { (it.body as SendMessageRequest).clientMsgId }.toSet())
        assertEquals(1, screen.presenter.state.value.items.count { it is ThreadItem.Message && it.message.body == "hello" })
        assertEquals(0, screen.presenter.state.value.items.count { it is ThreadItem.Pending })
    }

    @Test
    fun aSendDiscardedWhileAnEarlierOneIsOnItsWayIsNotSent() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        fx.api.on(Ops.SEND) { call ->
            val body = call.body as SendMessageRequest
            FakeAnswer.Value(rest(if (body.body == "one") 10 else 11, sender = ME, body = body.body.orEmpty(), clientMsgId = body.clientMsgId))
        }
        fx.chat.outbox.add(stapel.chat.model.OutboxEntry("a", CONV, "one", null, emptyList(), T0, accountId = ME))
        fx.chat.outbox.add(stapel.chat.model.OutboxEntry("b", CONV, "two", null, emptyList(), T0, accountId = ME))
        val gate = fx.hold(Ops.SEND)
        val thread = fx.chat.thread(CONV)
        backgroundScope.launch { thread.flush() }
        runCurrent()
        thread.discard("b")
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf<String?>("one"), fx.calls(Ops.SEND).map { (it.body as SendMessageRequest).body })
    }

    @Test
    fun aDraftNeverCrossesToAnotherAccountOnADirectSwitch() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val a = screen(fx)
        runCurrent()
        dispatch(a, ThreadIntent.ComposerChanged("a secret"))
        fx.viewer = "account-b"
        fx.signIn()
        // The first account's presenter is still alive and hears late intents.
        dispatch(a, ThreadIntent.OnScreen(false), ThreadIntent.ComposerChanged("a secret, continued"))
        val b = screen(fx)
        assertEquals("", b.presenter.state.value.composer)
        dispatch(a, ThreadIntent.ComposerChanged("still the first person"), ThreadIntent.Send)
        assertEquals("", b.presenter.state.value.composer)
        assertEquals("", screen(fx).presenter.state.value.composer, "and stays empty")
        assertEquals(0, fx.calls(Ops.SEND).size, "one person's words are never sent as another's")
    }

    @Test
    fun whatIsTypedBeforeTheSessionIsKnownIsKeptOnceItIs() = runTest {
        val fx = Fixture(this).apply { viewer = null; answers() }
        val early = screen(fx)
        dispatch(early, ThreadIntent.ComposerChanged("typed early"))
        fx.viewer = ME
        fx.signIn()
        dispatch(early, ThreadIntent.OnScreen(false))
        assertEquals("typed early", screen(fx).presenter.state.value.composer)
    }

    @Test
    fun anUntouchedSecondScreenOfTheConversationKeepsTheDraft() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        val lower = screen(fx)
        val upper = screen(fx)
        runCurrent()
        dispatch(upper, ThreadIntent.ComposerChanged("typed above"))
        upper.leave()
        dispatch(lower, ThreadIntent.OnScreen(true))
        assertEquals("typed above", screen(fx).presenter.state.value.composer)
        dispatch(lower, ThreadIntent.ComposerChanged("typed below"), ThreadIntent.ComposerChanged(""))
        assertEquals("", screen(fx).presenter.state.value.composer, "a screen that wrote the draft may empty it")
    }

    @Test
    fun aWaitingTextDiscardedAfterAFailedTryIsNotSent() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val screen = screen(fx)
        runCurrent()
        dispatch(screen, ThreadIntent.ComposerChanged("never mind"), ThreadIntent.Send)
        val id = screen.presenter.state.value.thread.pending.single().clientMsgId
        dispatch(screen, ThreadIntent.Discard(id))
        val before = fx.calls(Ops.SEND).size
        fx.chat.thread(CONV).flush()
        assertEquals(before, fx.calls(Ops.SEND).size)
    }

    @Test
    fun aRefusalKeepsTheParametersOfItsText() = runTest {
        val fx = Fixture(this).apply { signIn(); answers() }
        fx.api.on(Ops.SEND) {
            FakeAnswer.Refusal(ErrorEnvelope(ErrorCode("error.403.chat_attachment_not_owned"), 403, ErrorParams(mapOf("index" to "2")), serverText = "x"))
        }
        val screen = screen(fx)
        runCurrent()
        dispatch(screen, ThreadIntent.ComposerChanged("hello"), ThreadIntent.Send)
        val entry = screen.presenter.state.value.thread.pending.single()
        assertEquals(mapOf("index" to "2"), entry.failureParams)
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        dispatch(screen, ThreadIntent.Retry(entry.clientMsgId))
        val waiting = screen.presenter.state.value.thread.pending.single()
        assertNull(waiting.failure)
        assertEquals(emptyMap(), waiting.failureParams)
    }

    @Test
    fun everySocketRefusalOfASendNamesItsCatalogText() {
        val sends = with(ChatWire.Errors) {
            listOf(ATTACHMENT_NOT_OWNED, ATTACHMENTS_DISABLED, EMPTY, INVALID_ATTACHMENT, INVALID_REPLY, NOT_FOUND, ROOM_CLOSED, SEND_REFUSED, TOO_LONG, UNAUTHORIZED, UNKNOWN_ATTACHMENT_TYPE, WRITE_FORBIDDEN)
        }
        for (code in sends) {
            val named = SendRefusal.of(code).catalogCode
            assertNotNull(ChatErrorCatalog.spec(ErrorCode(named)), "$code -> $named")
        }
        assertEquals("error.400.chat_body_too_long", SendRefusal.of("error.400.chat_body_too_long").catalogCode, "a REST code is its own")
    }
}
