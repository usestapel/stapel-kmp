package stapel.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.api.model.LastMessageResponse
import stapel.chat.api.model.LastMessageResponseKind
import stapel.chat.api.model.PaginatedConversationResponseList
import stapel.chat.api.wire.ChatWire
import stapel.chat.internal.ChatSpecs
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.upload.ChatUploadsFactory
import stapel.chat.upload.MediaUploaderQueue
import stapel.chat.upload.PictureToSend
import stapel.chat.upload.StagePhase
import stapel.image.ImageSource
import stapel.mvi.PresenterContext
import stapel.realtime.testing.ServerFrames
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaSourceUnreadable
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ConsumerDefectsTest {
    private fun Fixture.threadAnswers() {
        api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1))) }
        api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
    }

    @Test
    fun aFailedFirstLoadIsRunAgainByReload() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.threadAnswers()
        fx.api.on(Ops.GET) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        assertNotNull(presenter.state.value.thread.error)
        assertFalse(presenter.state.value.thread.shown)
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        presenter.dispatch(ThreadIntent.Reload)
        runCurrent()
        assertNull(presenter.state.value.thread.error)
        assertTrue(presenter.state.value.thread.shown)
        val calls = fx.calls(Ops.HISTORY).size
        presenter.dispatch(ThreadIntent.Reload)
        runCurrent()
        assertEquals(calls, fx.calls(Ops.HISTORY).size, "a shown thread is not loaded again")
    }

    @Test
    fun aFailedFirstLoadKeepsTheConversationTheListHolds() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.threadAnswers()
        fx.api.on(Ops.LIST) { FakeAnswer.Value(PaginatedConversationResponseList(listOf(conversation().copy(title = "Garage")), hasNext = false, hasPrev = false, count = 1)) }
        backgroundScope.launch { fx.chat.inbox.conversations(ConversationFilter.None).collect {} }
        runCurrent()
        fx.api.on(Ops.GET) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        val failed = presenter.state.value.thread
        assertNotNull(failed.error)
        assertFalse(failed.shown, "the list's row is a title, not a loaded thread")
        assertEquals("Garage", failed.conversation?.title)
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation().copy(title = "Garage 2")) }
        presenter.dispatch(ThreadIntent.Reload)
        runCurrent()
        assertTrue(presenter.state.value.thread.shown)
        assertEquals("Garage 2", presenter.state.value.thread.conversation?.title, "the thread's own row wins")
    }

    @Test
    fun aTextOverTheBodyLimitIsKeptAndNotSent() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.threadAnswers()
        fx.api.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities().copy(maxBodyLength = 5)) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        assertEquals(5, presenter.state.value.maxBodyLength)
        presenter.dispatch(ThreadIntent.ComposerChanged("123456"))
        runCurrent()
        assertFalse(presenter.state.value.canSend)
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals("123456", presenter.state.value.composer, "kept as typed, never trimmed to fit")
        assertEquals(0, fx.calls(Ops.SEND).size)
        // Five code points in ten UTF-16 units: the server counts code points.
        presenter.dispatch(ThreadIntent.ComposerChanged("  " + "\uD83D\uDE00".repeat(5) + "  "))
        runCurrent()
        assertTrue(presenter.state.value.canSend)
    }

    @Test
    fun aQueuedMessageTheServerCallsTooLongFailsWithItsReasonAndIsSentOnce() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.threadAnswers()
        fx.api.on(Ops.SEND) { refusal("error.400.chat_body_too_long", 400) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        presenter.dispatch(ThreadIntent.ComposerChanged("long"))
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals("error.400.chat_body_too_long", presenter.state.value.thread.pending.single().failure)
        assertEquals(1, fx.calls(Ops.SEND).size)
    }

    @Test
    fun aLiveSystemLineGetsTheServersWordsByOneRereadOfTheRow() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.api.on(Ops.LIST) {
            FakeAnswer.Value(PaginatedConversationResponseList(items = listOf(conversation()), hasNext = false, hasPrev = false, count = 1))
        }
        val words = LastMessageResponse(seq = 2, kind = LastMessageResponseKind.System, createdAt = T0, bodyPreview = "The room was closed")
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 2).copy(lastMessage = words)) }
        backgroundScope.launch { fx.chat.inbox.conversations.collect { } }
        runCurrent()
        fx.chat.inbox.start()
        val socket = fx.server.nextConnection().accept()
        socket.awaitHello()
        val stream = ChatWire.Sockets.inboxStream(ME)
        fun line(seq: Long) = ServerFrames.signal(
            stream, "chat.inbox",
            JsonObject(
                mapOf(
                    "conversation_id" to JsonPrimitive(CONV), "conversation_kind" to JsonPrimitive("group"), "last_seq" to JsonPrimitive(seq),
                    "message" to JsonObject(wire(seq, sender = null) + mapOf("kind" to JsonPrimitive("system"), "body" to JsonPrimitive("chat.room.closed"))),
                ),
            ),
        )
        socket.push(line(1))
        socket.push(line(2))
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("The room was closed", fx.cache.peek(ChatSpecs.conversations)!!.data.single().lastMessage?.bodyPreview)
        assertEquals(1, fx.calls(Ops.GET).size, "one read for a burst")
    }

    @Test
    fun aPictureWhoseFileCannotBeReadFailsAndOffersNoRetry() = runTest {
        val fx = Fixture(this).apply { signIn() }
        fx.threadAnswers()
        val uploader = object : MediaUploader {
            override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> =
                StapelResult.Err(MediaSourceUnreadable("gone"))
        }
        val factory = ChatUploadsFactory { scope -> MediaUploaderQueue(uploader, scope, { stapel.wire.CallAccount("u1") }) }
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope), factory)
        runCurrent()
        val bytes = byteArrayOf(1)
        val source = ImageSource("a.jpg", "image/jpeg", 1) { kotlinx.io.Buffer().apply { write(bytes) } }
        presenter.dispatch(ThreadIntent.Attach(listOf(PictureToSend(source))))
        runCurrent()
        val phase = assertIs<StagePhase.Failed>(presenter.state.value.staged.single().phase)
        assertFalse(phase.retryable)
        assertIs<MediaSourceUnreadable>(phase.error)
    }
}
