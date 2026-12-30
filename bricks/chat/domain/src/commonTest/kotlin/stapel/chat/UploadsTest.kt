package stapel.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import stapel.image.PixelSize
import stapel.image.edit.EditRect
import stapel.image.edit.ImageEdit
import stapel.chat.upload.PictureEdit
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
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
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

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
    private fun kotlinx.coroutines.test.TestScope.open(uploader: ScriptedUploader?, sendPictures: Boolean = true): Pair<Fixture, ThreadPresenter> {
        val fx = Fixture(this, sendPictures = sendPictures)
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1))) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val factory = uploader?.let { u -> ChatUploadsFactory { scope -> MediaUploaderQueue(u, scope, { stapel.wire.CallAccount("u1") }) } }
        return fx to ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope), factory)
    }

    private fun keysOf(call: stapel.wire.OperationCall<*>) =
        (call.body as SendMessageRequest).attachments.orEmpty().map { (it as JsonObject).getValue("key").jsonPrimitive.content }

    private fun notOwned() = refusal("error.403.chat_attachment_not_owned", 403)

    @Test
    fun aRefusedPictureIsUploadedAnewAndTheMessageGoesUnderItsOldId() = runTest {
        val uploader = ScriptedUploader()
        val (fx, presenter) = open(uploader)
        fx.api.on(Ops.SEND) { notOwned() }
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.ComposerChanged("look"))
        presenter.dispatch(ThreadIntent.Attach(listOf(picked("a.jpg"))))
        uploader.answer("a.jpg").complete(stored("refused"))
        runCurrent()
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        val refused = presenter.state.value.thread.pending.single()
        assertTrue(refused.needsNewAttachment)

        presenter.dispatch(ThreadIntent.Retry(refused.clientMsgId))
        runCurrent()
        assertEquals(listOf(listOf("image/refused")), fx.calls(Ops.SEND).map { keysOf(it) }, "a plain retry sends nothing")

        presenter.dispatch(ThreadIntent.ComposerChanged("a new thought"))
        presenter.dispatch(ThreadIntent.ChooseAgain(refused.clientMsgId))
        presenter.dispatch(ThreadIntent.ChooseAgain(refused.clientMsgId))
        runCurrent()
        assertEquals("look\na new thought", presenter.state.value.composer, "what was being written is kept")
        assertEquals(listOf("a.jpg", "a.jpg"), uploader.calls, "its file is still at hand and goes up anew, once")
        assertEquals(refused, presenter.state.value.thread.pending.single(), "it stays until the person sends")
        uploader.answer("a.jpg").complete(stored("fresh"))
        runCurrent()
        fx.api.on(Ops.SEND) { call -> FakeAnswer.Value(rest(2, sender = ME, clientMsgId = (call.body as SendMessageRequest).clientMsgId)) }
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals(listOf(listOf("image/refused"), listOf("image/fresh")), fx.calls(Ops.SEND).map { keysOf(it) })
        assertEquals(setOf<String?>(refused.clientMsgId), fx.calls(Ops.SEND).map { (it.body as SendMessageRequest).clientMsgId }.toSet())
        assertEquals(emptyList(), presenter.state.value.thread.pending)
        assertNull(presenter.state.value.resending)
    }

    @Test
    fun aRefusedPictureWhoseFileIsGoneGivesItsTextBackAndIsReplacedByAnother() = runTest {
        val uploader = ScriptedUploader()
        val (fx, presenter) = open(uploader)
        fx.api.on(Ops.SEND) { notOwned() }
        fx.signIn()
        runCurrent()
        val old = JsonObject(mapOf("key" to JsonPrimitive("image/old"), "type" to JsonPrimitive("image")))
        val thread = fx.chat.thread(CONV)
        val id = thread.send("look", attachments = listOf(old))
        runCurrent()
        presenter.dispatch(ThreadIntent.ChooseAgain(id))
        runCurrent()
        assertEquals("look", presenter.state.value.composer)
        assertEquals(id, presenter.state.value.resending)
        assertEquals(emptyList(), presenter.state.value.staged)
        // Emptied, the composer writes a message of its own; the refused one stays.
        presenter.dispatch(ThreadIntent.ComposerChanged(""))
        presenter.dispatch(ThreadIntent.ComposerChanged("something else"))
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals(2, presenter.state.value.thread.pending.size)
        presenter.dispatch(ThreadIntent.ChooseAgain(id))
        presenter.dispatch(ThreadIntent.Attach(listOf(picked("b.jpg"))))
        uploader.answer("b.jpg").complete(stored("b"))
        runCurrent()
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals(listOf("image/b"), keysOf(fx.calls(Ops.SEND).last()))
        assertEquals(1, fx.calls(Ops.SEND).count { "image/old" in keysOf(it) })
        thread.close()
    }

    @Test
    fun aMessageSentRightBeforeLeavingIsNotLost() = runTest {
        val (fx, _) = open(null)
        fx.signIn()
        runCurrent()
        val screen = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        val leaving = ThreadPresenter(fx.chat, CONV, PresenterContext(screen))
        runCurrent()
        val stored = fx.hold(Ops.SEND)
        leaving.dispatch(ThreadIntent.ComposerChanged("bye"))
        runCurrent()
        // The screen goes in the same moment the message is written to the outbox.
        val watch = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            leaving.state.first { it.composer.isEmpty() }
            screen.cancel()
        }
        leaving.dispatch(ThreadIntent.Send)
        runCurrent()
        watch.join()
        stored.complete(Unit)
        runCurrent()
        assertEquals(listOf<String?>("bye"), fx.calls(Ops.SEND).map { (it.body as SendMessageRequest).body })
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

    @Test
    fun attachAndSendSendsTheCaptionOnceThePictureIsStored() = runTest {
        val uploader = ScriptedUploader()
        val (fx, presenter) = open(uploader)
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.ComposerChanged("the receipt"))
        presenter.dispatch(ThreadIntent.ReplyTo("m1"))
        presenter.dispatch(ThreadIntent.AttachAndSend(listOf(picked("a.jpg"))))
        runCurrent()
        assertTrue(presenter.state.value.sendQueued)
        assertEquals(0, fx.calls(Ops.SEND).size, "nothing goes before the picture is stored")
        assertEquals("the receipt", presenter.state.value.composer)
        uploader.answer("a.jpg").complete(stored("a"))
        runCurrent()
        val sent = fx.calls(Ops.SEND).single().body as SendMessageRequest
        assertEquals("the receipt", sent.body)
        assertEquals("m1", sent.replyTo)
        assertEquals(listOf("image/a"), sent.attachments.orEmpty().map { (it as JsonObject).getValue("key").jsonPrimitive.content })
        val state = presenter.state.value
        assertFalse(state.sendQueued)
        assertEquals("", state.composer)
        assertEquals(emptyList(), state.staged)
    }

    @Test
    fun aQueuedSendIsDroppedByAFailureOrARemovalAndTheDraftStays() = runTest {
        val uploader = ScriptedUploader()
        val (fx, presenter) = open(uploader)
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.ComposerChanged("draft"))
        presenter.dispatch(ThreadIntent.AttachAndSend(listOf(picked("a.jpg"))))
        runCurrent()
        uploader.answer("a.jpg").complete(StapelResult.Err(TransportFailure.Offline()))
        runCurrent()
        assertFalse(presenter.state.value.sendQueued, "a failed upload drops the queued send")
        presenter.dispatch(ThreadIntent.RetryUpload(presenter.state.value.staged.single().id))
        runCurrent()
        uploader.answer("a.jpg").complete(stored("a"))
        runCurrent()
        assertEquals(0, fx.calls(Ops.SEND).size, "a retry after the failure does not send by itself")
        assertEquals("draft", presenter.state.value.composer)

        presenter.dispatch(ThreadIntent.AttachAndSend(listOf(picked("b.jpg"))))
        runCurrent()
        presenter.dispatch(ThreadIntent.RemoveUpload(presenter.state.value.staged.last().id))
        runCurrent()
        assertFalse(presenter.state.value.sendQueued, "removing a picture drops the queued send")
        assertEquals(0, fx.calls(Ops.SEND).size, "the remaining stored picture is not sent unasked")
    }

    @Test
    fun aReplacedPictureRestartsItsUploadInItsPlaceAndKeepsItsOriginal() = runTest {
        val uploader = ScriptedUploader()
        val (fx, presenter) = open(uploader)
        fx.signIn()
        runCurrent()
        val a = picked("a.jpg")
        presenter.dispatch(ThreadIntent.Attach(listOf(a, picked("b.jpg"))))
        runCurrent()
        uploader.answer("a.jpg").complete(stored("a"))
        uploader.answer("b.jpg").complete(stored("b"))
        runCurrent()
        val first = presenter.state.value.staged.first()
        assertSame(a, first.picked, "the queue keeps what it uploads")
        assertTrue(presenter.state.value.canSend)

        val edit = ImageEdit(PixelSize(4, 3), crop = EditRect(0f, 0f, 3f, 3f))
        val edited = PictureToSend(
            ImageSource("a-edited.jpg", "image/jpeg", 2) { Buffer().apply { write(byteArrayOf(9, 9)) } },
            LocalPicture("data:image/jpeg;base64,AA==", 3, 3),
            PictureEdit(a, edit),
        )
        presenter.dispatch(ThreadIntent.ReplaceUpload(first.id, edited))
        runCurrent()
        val replaced = presenter.state.value.staged
        assertEquals(listOf(first.id, replaced[1].id), replaced.map { it.id }, "same id, same place")
        assertEquals(listOf("a-edited.jpg", "b.jpg"), replaced.map { it.fileName })
        assertIs<StagePhase.Uploading>(replaced.first().phase, "the edited bytes upload from the start")
        assertFalse(presenter.state.value.canSend, "the send waits for the new upload")
        assertEquals(listOf("a.jpg", "b.jpg", "a-edited.jpg"), uploader.calls)
        assertSame(a, assertNotNull(replaced.first().picked).pristine, "the pristine pick travels with the edit")
        assertEquals(edit, replaced.first().picked?.edited?.edit)

        uploader.answer("a-edited.jpg").complete(stored("e"))
        runCurrent()
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        val sent = fx.calls(Ops.SEND).single().body as SendMessageRequest
        assertEquals(listOf("image/e", "image/b"), sent.attachments.orEmpty().map { (it as JsonObject).getValue("key").jsonPrimitive.content })
    }

    @Test
    fun anEditIsAlwaysOfThePristinePick() {
        val a = picked("a.jpg")
        val edit = ImageEdit(PixelSize(4, 3), crop = EditRect(0f, 0f, 3f, 3f))
        val once = PictureToSend(a.source, a.picture, PictureEdit(a, edit))
        assertFailsWith<IllegalArgumentException> { PictureEdit(once, edit) }
        assertSame(a, once.pristine)
        assertSame(a, a.pristine)
    }

    @Test
    fun aPictureRemovedWhileItUploadsIsNotSentWhateverItsUploadAnswers() = runTest {
        val uploader = ScriptedUploader()
        val (fx, presenter) = open(uploader)
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.AttachAndSend(listOf(picked("a.jpg"))))
        runCurrent()
        val upload = uploader.answer("a.jpg")
        presenter.dispatch(ThreadIntent.RemoveUpload(presenter.state.value.staged.single().id))
        runCurrent()
        upload.complete(stored("a"))
        runCurrent()
        assertEquals(emptyList(), presenter.state.value.staged)
        assertEquals(0, fx.calls(Ops.SEND).size)
    }

    @Test
    fun aSentPictureDiscardedWhileItWaitsIsNotSentAgain() = runTest {
        val uploader = ScriptedUploader()
        val (fx, presenter) = open(uploader)
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.AttachAndSend(listOf(picked("a.jpg"))))
        runCurrent()
        uploader.answer("a.jpg").complete(stored("a"))
        runCurrent()
        presenter.dispatch(ThreadIntent.Discard(presenter.state.value.thread.pending.single().clientMsgId))
        runCurrent()
        val before = fx.calls(Ops.SEND).size
        fx.chat.thread(CONV).flush()
        assertEquals(before, fx.calls(Ops.SEND).size)
    }

    @Test
    fun picturesAreNotOfferedWhereAttachmentsAreOff() = runTest {
        val (fx, presenter) = open(ScriptedUploader())
        fx.api.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities(attachments = false)) }
        fx.signIn()
        runCurrent()
        assertFalse(presenter.state.value.canAttach)
        presenter.dispatch(ThreadIntent.Attach(listOf(picked("a.jpg"))))
        runCurrent()
        assertEquals(emptyList(), presenter.state.value.staged)
    }

    @Test
    fun anAppThatSendsNoPicturesRefusesThemWithTheQueueBoundAndTheServerWilling() = runTest {
        val (fx, presenter) = open(ScriptedUploader(), sendPictures = false)
        fx.signIn()
        runCurrent()
        assertTrue(presenter.state.value.thread.shown)
        assertFalse(presenter.state.value.canAttach)
        presenter.dispatch(ThreadIntent.Attach(listOf(picked("a.jpg"))))
        presenter.dispatch(ThreadIntent.AttachAndSend(listOf(picked("b.jpg"))))
        runCurrent()
        assertEquals(emptyList(), presenter.state.value.staged)
        assertFalse(presenter.state.value.sendQueued)
        assertEquals(0, fx.calls(Ops.SEND).size)
        // Leaving an edit gives back what the app allows, not more.
        presenter.dispatch(ThreadIntent.StartEdit(null))
        runCurrent()
        assertFalse(presenter.state.value.canAttach)
    }

    @Test
    fun picturesAreNotOfferedUntilTheServerSaysTheyAreOn() = runTest {
        val (fx, presenter) = open(ScriptedUploader())
        val gate = fx.hold(Ops.CAPABILITIES)
        fx.signIn()
        assertFalse(presenter.state.value.canAttach)
        runCurrent()
        assertFalse(presenter.state.value.canAttach, "still loading")
        // An edit begun and left meanwhile gives back what was known, not more.
        presenter.dispatch(ThreadIntent.StartEdit(null))
        gate.complete(Unit)
        runCurrent()
        assertTrue(presenter.state.value.canAttach)
    }

    @Test
    fun capabilitiesThatCannotBeReadOfferNothingUntilALaterTryReadsThem() = runTest {
        val (fx, presenter) = open(ScriptedUploader())
        // A failed read is tried again only for a screen that is looked at.
        presenter.dispatch(ThreadIntent.OnScreen(true))
        fx.api.on(Ops.CAPABILITIES) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.signIn()
        runCurrent()
        assertFalse(presenter.state.value.canAttach)
        advanceTimeBy(65.seconds)
        assertFalse(presenter.state.value.canAttach)
        fx.api.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities()) }
        advanceTimeBy(35.seconds)
        assertTrue(presenter.state.value.canAttach)
    }

    @Test
    fun noMorePicturesAreStagedThanOneMessageTakes() = runTest {
        val (fx, presenter) = open(ScriptedUploader())
        fx.api.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities(maxAttachments = 2)) }
        fx.signIn()
        runCurrent()
        assertEquals(2, presenter.state.value.attachmentRoom)
        presenter.dispatch(ThreadIntent.Attach(listOf(picked("a.jpg"))))
        presenter.dispatch(ThreadIntent.Attach(listOf(picked("b.jpg"), picked("c.jpg"))))
        presenter.dispatch(ThreadIntent.AttachAndSend(listOf(picked("d.jpg"))))
        runCurrent()
        assertEquals(listOf("a.jpg", "b.jpg"), presenter.state.value.staged.map { it.fileName })
        assertEquals(0, presenter.state.value.attachmentRoom)
        assertFalse(presenter.state.value.sendQueued, "a picture that was not taken sends nothing")
        presenter.dispatch(ThreadIntent.RemoveUpload(presenter.state.value.staged.first().id))
        runCurrent()
        assertEquals(1, presenter.state.value.attachmentRoom)
    }
}
