package stapel.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.upload.ChatUploadsFactory
import stapel.chat.upload.LocalPicture
import stapel.chat.upload.MediaUploaderQueue
import stapel.chat.upload.PictureToSend
import stapel.chat.upload.StagePhase
import stapel.image.ImageSource
import stapel.mvi.PresenterContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A media service each upload of which the test answers by file name. */
private class ScriptedUploader : MediaUploader {
    val answers = mutableMapOf<String, CompletableDeferred<StapelResult<StoredMedia, StapelError>>>()
    val calls = mutableListOf<String>()

    fun answer(name: String): CompletableDeferred<StapelResult<StoredMedia, StapelError>> = answers.getOrPut(name) { CompletableDeferred() }

    override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> {
        calls += file.fileName
        onProgress?.invoke(10, 100)
        return answer(file.fileName).await().also { answers.remove(file.fileName) }
    }
}

private fun picked(name: String, mime: String = "image/jpeg") =
    PictureToSend(ImageSource(name, mime, 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } }, LocalPicture("file:///$name", 4, 3))

private fun stored(name: String): StapelResult<StoredMedia, StapelError> = StapelResult.Ok(StoredMedia("image/$name", "cdn"))

@OptIn(ExperimentalCoroutinesApi::class)
class UploadsTest {
    private fun kotlinx.coroutines.test.TestScope.open(uploader: ScriptedUploader?): Pair<Fixture, ThreadPresenter> {
        val fx = Fixture(this)
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1))) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val factory = uploader?.let { u -> ChatUploadsFactory { scope -> MediaUploaderQueue(u, scope) } }
        return fx to ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope), factory)
    }

    @Test
    fun withoutAnUploadQueueNothingCanBeAttached() = runTest {
        val (fx, presenter) = open(null)
        fx.signIn()
        runCurrent()
        assertFalse(presenter.state.value.canAttach)
        presenter.dispatch(ThreadIntent.Attach(listOf(picked("a.jpg"))))
        runCurrent()
        assertEquals(emptyList(), presenter.state.value.staged)
    }

    @Test
    fun sendWaitsForEveryUploadAndCarriesTheRefsInStagedOrder() = runTest {
        val uploader = ScriptedUploader()
        val (fx, presenter) = open(uploader)
        fx.signIn()
        runCurrent()
        assertTrue(presenter.state.value.canAttach)
        presenter.dispatch(ThreadIntent.ComposerChanged("look"))
        presenter.dispatch(ThreadIntent.Attach(listOf(picked("a.jpg"), picked("b.gif", "image/gif"), picked("c.jpg"))))
        runCurrent()
        val staged = presenter.state.value.staged
        assertEquals(listOf("a.jpg", "b.gif", "c.jpg"), staged.map { it.fileName })
        assertEquals(0.1f, (staged.first().phase as StagePhase.Uploading).fraction)

        // Finish out of order; the send must still wait for all three and keep the picked order.
        uploader.answer("c.jpg").complete(stored("c"))
        uploader.answer("a.jpg").complete(stored("a"))
        runCurrent()
        assertFalse(presenter.state.value.canSend, "one picture still uploading")
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals(0, fx.calls(Ops.SEND).size, "send waits for a settled queue")
        assertEquals("look", presenter.state.value.composer)

        uploader.answer("b.gif").complete(stored("b"))
        runCurrent()
        assertTrue(presenter.state.value.canSend)
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        val sent = fx.calls(Ops.SEND).single().body as SendMessageRequest
        val attachments = sent.attachments.orEmpty().map { it as JsonObject }
        assertEquals(listOf("image/a", "image/b", "image/c"), attachments.map { it.getValue("key").jsonPrimitive.content })
        assertEquals(listOf("image", "gif", "image"), attachments.map { it.getValue("type").jsonPrimitive.content })
        assertEquals(setOf("key", "type"), attachments.flatMap { it.keys }.toSet(), "only the contract's fields")
        val state = presenter.state.value
        assertEquals("", state.composer)
        assertEquals(emptyList(), state.staged)
        assertEquals("file:///a.jpg", state.localPictures["image/a"]?.preview)
        assertEquals(3, (state.items.last() as ThreadItem.Pending).entry.attachments.size)
    }

    @Test
    fun aFailedUploadKeepsTheDraftUntilRetriedOrRemoved() = runTest {
        val uploader = ScriptedUploader()
        val (fx, presenter) = open(uploader)
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.ComposerChanged("draft"))
        presenter.dispatch(ThreadIntent.ReplyTo("m1"))
        presenter.dispatch(ThreadIntent.Attach(listOf(picked("a.jpg"), picked("b.jpg"))))
        runCurrent()
        uploader.answer("a.jpg").complete(stored("a"))
        uploader.answer("b.jpg").complete(StapelResult.Err(TransportFailure.Offline()))
        runCurrent()
        val failed = presenter.state.value.staged[1]
        assertIs<StagePhase.Failed>(failed.phase)
        assertTrue(failed.phase.retryable)

        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals(0, fx.calls(Ops.SEND).size)
        val kept = presenter.state.value
        assertEquals("draft", kept.composer)
        assertEquals("m1", kept.replyTo)
        assertEquals(2, kept.staged.size)

        presenter.dispatch(ThreadIntent.RetryUpload(failed.id))
        runCurrent()
        assertEquals(listOf("a.jpg", "b.jpg", "b.jpg"), uploader.calls)
        uploader.answer("b.jpg").complete(stored("b"))
        runCurrent()
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals(2, (fx.calls(Ops.SEND).single().body as SendMessageRequest).attachments?.size)
    }

    @Test
    fun aRemovedPictureLeavesTheSendAndARefusedOneIsNotRetried() = runTest {
        val uploader = ScriptedUploader()
        val (fx, presenter) = open(uploader)
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.Attach(listOf(picked("a.jpg"), picked("huge.jpg"))))
        runCurrent()
        uploader.answer("a.jpg").complete(stored("a"))
        val refused = object : StapelError {
            override val code = stapel.result.ErrorCode("error.413.file_too_large")
            override val status: Int = 413
            override val params = stapel.result.ErrorParams(emptyMap())
            override val remediation = stapel.result.Remediation.entries.first()
            override val envelope: stapel.result.ErrorEnvelope? = null
        }
        uploader.answer("huge.jpg").complete(StapelResult.Err(refused))
        runCurrent()
        val huge = presenter.state.value.staged[1]
        assertFalse((huge.phase as StagePhase.Failed).retryable)
        presenter.dispatch(ThreadIntent.RetryUpload(huge.id))
        runCurrent()
        assertEquals(2, uploader.calls.size, "a refusal is not retried")
        presenter.dispatch(ThreadIntent.RemoveUpload(huge.id))
        runCurrent()
        assertTrue(presenter.state.value.canSend, "pictures alone can be sent once the rest is stored")
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        val sent = fx.calls(Ops.SEND).single().body as SendMessageRequest
        assertEquals(1, sent.attachments?.size)
    }
}
