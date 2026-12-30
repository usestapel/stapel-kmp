package stapel.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.audio.RecordedAudio
import stapel.cache.CacheStoreFactory
import stapel.cache.MemoryCacheStoreFactory
import stapel.cache.WipeTarget
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.model.OutboxEntry
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.upload.ChatUploadsFactory
import stapel.chat.upload.LocalPicture
import stapel.chat.upload.PictureToSend
import stapel.image.ImageSource
import stapel.mvi.PresenterContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.wire.CallAccount
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val OTHER = "c2"

/** One upload at a time, answered by the test. */
private class HeldUploads : MediaUploader {
    val answer = CompletableDeferred<StapelResult<StoredMedia, StapelError>>()
    var stopped = 0

    override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> {
        try {
            return answer.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            stopped++
            throw e
        }
    }

    fun stored() = answer.complete(StapelResult.Ok(StoredMedia("image/a", "cdn")))
}

private val picture = PictureToSend(ImageSource("a.jpg", "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } }, LocalPicture("file:///a.jpg", 4, 3))

/** What is sent goes to the conversation it was sent in, once, wherever the person is when its file is stored. */
@OptIn(ExperimentalCoroutinesApi::class)
class SendStaysInItsConversationTest {
    private class App(val fx: Fixture, val uploads: HeldUploads, private val test: TestScope) {
        /** A thread screen as a navigation entry holds it: [Screen.leave] is the entry going. */
        fun open(conversation: String): Screen {
            val scope = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]))
            val factory = ChatUploadsFactory.over(uploads, { fx.viewer?.let(::CallAccount) })
            return Screen(ThreadPresenter(fx.chat, conversation, PresenterContext(scope), factory), scope).also { test.runCurrent() }
        }

        /** Each send: the conversation it was posted to, its text, its references and its id. */
        fun sent() = fx.calls(Ops.SEND).map { call ->
            val body = call.body as SendMessageRequest
            Sent(call.pathParams.first(), body.body, body.attachments.orEmpty().map { (it as JsonObject).getValue("key").jsonPrimitive.content }, body.clientMsgId)
        }
    }

    private data class Sent(val conversation: String, val body: String?, val keys: List<String>, val id: String?)

    private class Screen(val presenter: ThreadPresenter, private val scope: CoroutineScope) {
        val state get() = presenter.state.value
        val pending get() = state.thread.pending

        fun leave() = scope.cancel()
    }

    private suspend fun TestScope.app(stores: CacheStoreFactory = MemoryCacheStoreFactory(), recordings: AudioStorage? = null): App {
        val uploads = HeldUploads()
        val fx = Fixture(this, stores = stores, media = uploads, recordings = recordings)
        fx.api.on(Ops.GET) { call -> call.pathParams.first().let { id -> FakeAnswer.Value(conversation().copy(id = id, streamKey = "chat:conv:$id", socketPath = "/ws/chat/$id")) } }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1))) }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.api.on(Ops.READ) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.api.on(Ops.SEND) { call -> FakeAnswer.Value(rest(2, sender = ME, clientMsgId = (call.body as SendMessageRequest).clientMsgId)) }
        fx.signIn()
        runCurrent()
        return App(fx, uploads, this)
    }

    /** "Send" in the picture preview while the picture is still uploading. */
    private fun TestScope.sendPicture(screen: Screen, text: String = "look") {
        screen.presenter.dispatch(ThreadIntent.ComposerChanged(text))
        screen.presenter.dispatch(ThreadIntent.AttachAndSend(listOf(picture)))
        runCurrent()
        assertTrue(screen.state.sendQueued)
        assertEquals(emptyList(), screen.pending, "the composer shows it, not a row")
    }

    @Test
    fun aPictureStillUploadingWhenThePersonGoesToAnotherConversationLandsInTheFirstOnce() = runTest {
        val app = app()
        val first = app.open(CONV)
        sendPicture(first)
        first.leave()
        val other = app.open(OTHER)
        assertEquals("", other.state.composer)
        assertEquals(emptyList(), other.state.staged)
        app.uploads.stored()
        runCurrent()
        assertEquals(0, app.uploads.stopped, "the upload outlives its screen")
        assertEquals(listOf(CONV to listOf("image/a")), app.sent().map { it.conversation to it.keys })
        assertEquals("look", app.sent().single().body)
        assertEquals(emptyList(), other.pending)
        assertEquals(emptyList(), app.fx.chat.outbox.entries())
    }

    @Test
    fun comingBackWhileItUploadsShowsOneWaitingRowAndNoDraftOfIt() = runTest {
        val app = app()
        val first = app.open(CONV)
        sendPicture(first)
        first.leave()
        runCurrent()
        val back = app.open(CONV)
        val row = back.pending.single()
        assertEquals("look", row.body)
        assertNull(row.failure, "it waits, it is not refused")
        assertEquals("a.jpg", (row.attachments.single() as JsonObject).getValue("name").jsonPrimitive.content)
        assertEquals("", back.state.composer, "its text is not written twice")
        app.uploads.stored()
        runCurrent()
        assertEquals(listOf<String?>(row.clientMsgId), app.sent().map { it.id })
        assertEquals(emptyList(), back.pending)
        assertEquals(listOf(row.clientMsgId), back.state.thread.messages.mapNotNull { it.clientMsgId }, "it does not vanish until the socket brings it")
    }

    @Test
    fun anUploadThatEndsTheMomentTheScreenGoesMakesOneMessage() = runTest {
        for (storedFirst in listOf(true, false)) {
            val app = app()
            val first = app.open(CONV)
            sendPicture(first)
            val kept = app.fx.chat.outbox.entries().single().clientMsgId
            if (storedFirst) app.uploads.stored()
            first.leave()
            if (!storedFirst) app.uploads.stored()
            runCurrent()
            assertEquals(listOf(Sent(CONV, "look", listOf("image/a"), kept)), app.sent(), "stored first: $storedFirst")
            assertEquals(emptyList(), app.fx.chat.outbox.entries())
        }
    }

    @Test
    fun anUploadThatFailsAfterTheScreenWentLeavesTheMessageNotSentWithItsText() = runTest {
        val app = app()
        val first = app.open(CONV)
        sendPicture(first)
        first.leave()
        runCurrent()
        val back = app.open(CONV)
        app.uploads.answer.complete(StapelResult.Err(TransportFailure.Offline()))
        runCurrent()
        val row = back.pending.single()
        assertEquals(OutboxEntry.UPLOAD_INTERRUPTED, row.failure)
        assertTrue(row.needsNewAttachment && !row.canRetry)
        back.presenter.dispatch(ThreadIntent.Retry(row.clientMsgId))
        back.presenter.dispatch(ThreadIntent.ChooseAgain(row.clientMsgId))
        runCurrent()
        assertEquals("look", back.state.composer)
        assertEquals(emptyList(), app.sent(), "a picture without a reference is never posted")
    }

    @Test
    fun theAppClosedDuringTheUploadShowsTheMessageInTheFirstConversationAsNotSent() = runTest {
        val stores = KeptStores()
        sendPicture(app(stores).open(CONV))
        val again = app(stores)
        assertEquals(emptyList(), again.open(OTHER).pending)
        val back = again.open(CONV)
        val row = back.pending.single()
        assertEquals(OutboxEntry.UPLOAD_INTERRUPTED, row.failure)
        assertEquals("look", row.body)
        assertEquals(emptyList(), again.sent())
        back.presenter.dispatch(ThreadIntent.ChooseAgain(row.clientMsgId))
        back.presenter.dispatch(ThreadIntent.AttachAndSend(listOf(picture)))
        again.uploads.stored()
        runCurrent()
        assertEquals(listOf(Sent(CONV, "look", listOf("image/a"), row.clientMsgId)), again.sent())
        assertEquals(emptyList(), back.pending)
    }

    @Test
    fun aSendCalledOffWhileItUploadsLeavesNothingBehind() = runTest {
        val app = app()
        val first = app.open(CONV)
        sendPicture(first)
        first.presenter.dispatch(ThreadIntent.RemoveUpload(first.state.staged.single().id))
        runCurrent()
        assertEquals(emptyList(), app.fx.chat.outbox.entries())
        assertEquals("look", first.state.composer)
        first.leave()
        runCurrent()
        assertEquals("look", app.open(CONV).state.composer, "the text stays a draft")
        assertEquals(emptyList(), app.sent())
    }

    @Test
    fun picturesStagedAndNotSentGoWithTheirScreen() = runTest {
        val app = app()
        val first = app.open(CONV)
        first.presenter.dispatch(ThreadIntent.ComposerChanged("later"))
        first.presenter.dispatch(ThreadIntent.Attach(listOf(picture)))
        runCurrent()
        first.leave()
        runCurrent()
        assertEquals(1, app.uploads.stopped)
        val other = app.open(OTHER)
        assertEquals("" to 0, other.state.composer to other.state.staged.size)
        val back = app.open(CONV)
        assertEquals("later" to 0, back.state.composer to back.state.staged.size)
        assertEquals(emptyList(), app.sent())
    }

    @Test
    fun anotherAccountDuringTheUploadSendsNothingAndTheRowStaysItsOwners() = runTest {
        val app = app(KeptStores())
        val first = app.open(CONV)
        sendPicture(first)
        first.leave()
        runCurrent()
        suspend fun become(account: String) {
            app.fx.cache.wipe(WipeTarget.Account(app.fx.viewer!!, keepLocal = true))
            app.fx.viewer = account
            app.fx.cache.setAccount(account)
            runCurrent()
        }
        become(PEER)
        app.uploads.stored()
        runCurrent()
        assertEquals(emptyList(), app.sent())
        assertEquals(emptyList(), app.open(CONV).pending, "the next person sees nothing of it")
        become(ME)
        val row = app.open(CONV).pending.single()
        assertEquals("look" to OutboxEntry.UPLOAD_INTERRUPTED, row.body to row.failure)
    }

    @Test
    fun anotherAccountWhileTheScreenIsStillThereSendsNothingEither() = runTest {
        val app = app(KeptStores())
        val first = app.open(CONV)
        sendPicture(first)
        app.fx.cache.wipe(WipeTarget.Account(ME, keepLocal = true))
        app.fx.viewer = PEER
        app.fx.cache.setAccount(PEER)
        runCurrent()
        app.uploads.stored()
        first.leave()
        runCurrent()
        assertEquals(emptyList(), app.sent())
        assertEquals(emptyList(), app.fx.chat.outbox.entries())
        app.fx.cache.wipe(WipeTarget.Account(PEER, keepLocal = true))
        app.fx.viewer = ME
        app.fx.cache.setAccount(ME)
        runCurrent()
        val row = app.open(CONV).pending.single()
        assertEquals("look" to OutboxEntry.UPLOAD_INTERRUPTED, row.body to row.failure, "its writer finds it")
        assertEquals(emptyList(), app.sent())
    }

    @Test
    fun aVoiceMessageUploadingWhenThePersonGoesLandsInTheFirstOnce() = runTest {
        val recordings = AudioStorage.memory("kept")
        recordings.write(AudioHandle("kept/v.m4a"), byteArrayOf(1, 2, 3))
        val app = app(recordings = recordings)
        val first = app.open(CONV)
        first.presenter.dispatch(ThreadIntent.SendVoice(RecordedAudio(AudioHandle("kept/v.m4a"), AudioFileFormat.M4aAac, 2.seconds, 3, listOf(0.5f), 100.milliseconds, recordings)))
        runCurrent()
        first.leave()
        val other = app.open(OTHER)
        app.uploads.stored()
        runCurrent()
        assertEquals(listOf(CONV to listOf("image/a")), app.sent().map { it.conversation to it.keys })
        assertEquals(emptyList(), other.pending)
    }

    /** A message refused because of its picture, whose file is not at hand. */
    private suspend fun TestScope.refused(app: App, text: String, key: String, replyTo: String? = null): String {
        app.fx.api.on(Ops.SEND) { refusal("error.403.chat_attachment_not_owned", 403) }
        val thread = app.fx.chat.thread(CONV)
        val id = thread.send(text, replyTo, listOf(JsonObject(mapOf("key" to JsonPrimitive(key), "type" to JsonPrimitive("image")))))
        thread.close()
        app.fx.api.on(Ops.SEND) { call -> FakeAnswer.Value(rest(2, sender = ME, clientMsgId = (call.body as SendMessageRequest).clientMsgId)) }
        runCurrent()
        return id
    }

    private fun App.sentAfterRefusals() = sent().filter { sent -> sent.keys.none { it.startsWith("old/") } }

    @Test
    fun aMessageTakenBackIsStillTheOneSentAnewAfterLeavingAndReturning() = runTest {
        val app = app()
        val id = refused(app, "look", "old/a")
        val first = app.open(CONV)
        first.presenter.dispatch(ThreadIntent.ChooseAgain(id))
        runCurrent()
        first.leave()
        runCurrent()
        val back = app.open(CONV)
        assertEquals("look" to id, back.state.composer to back.state.resending)
        back.presenter.dispatch(ThreadIntent.ChooseAgain(id))
        runCurrent()
        assertEquals("look", back.state.composer, "its text is there already")
        back.presenter.dispatch(ThreadIntent.Attach(listOf(picture)))
        app.uploads.stored()
        runCurrent()
        back.presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals(listOf(Sent(CONV, "look", listOf("image/a"), id)), app.sentAfterRefusals())
        assertEquals(emptyList(), back.pending, "no refused row stays behind")
    }

    @Test
    fun anEditStartedAndCancelledGivesTheMessageTakenBackBack() = runTest {
        val app = app()
        app.fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1, sender = ME))) }
        val id = refused(app, "look", "old/a")
        val screen = app.open(CONV)
        screen.presenter.dispatch(ThreadIntent.ChooseAgain(id))
        screen.presenter.dispatch(ThreadIntent.StartEdit("m1"))
        runCurrent()
        assertEquals("m1" to null, screen.state.editing to screen.state.resending)
        screen.presenter.dispatch(ThreadIntent.StartEdit(null))
        runCurrent()
        assertEquals("look" to id, screen.state.composer to screen.state.resending)
        // The same when the screen is left under the edit, and when "Choose again" is what ends it.
        screen.presenter.dispatch(ThreadIntent.StartEdit("m1"))
        runCurrent()
        screen.leave()
        runCurrent()
        val back = app.open(CONV)
        assertEquals("look" to id, back.state.composer to back.state.resending)
        back.presenter.dispatch(ThreadIntent.StartEdit("m1"))
        back.presenter.dispatch(ThreadIntent.ChooseAgain(id))
        runCurrent()
        assertEquals(Triple("look", id, null), Triple(back.state.composer, back.state.resending, back.state.editing))
        back.presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals(listOf<String?>(id), app.sentAfterRefusals().map { it.id })
        assertEquals(emptyList(), back.pending)
    }

    @Test
    fun choosingAgainForASecondMessagePutsTheFirstBackAsItWas() = runTest {
        val app = app()
        val a = refused(app, "first", "old/a", replyTo = "m1")
        val b = refused(app, "second", "old/b")
        val screen = app.open(CONV)
        val rowA = screen.pending.first { it.clientMsgId == a }
        screen.presenter.dispatch(ThreadIntent.ComposerChanged("my own"))
        screen.presenter.dispatch(ThreadIntent.ChooseAgain(a))
        screen.presenter.dispatch(ThreadIntent.Attach(listOf(picture)))
        runCurrent()
        assertEquals(Triple("first\nmy own", "m1", 1), Triple(screen.state.composer, screen.state.replyTo, screen.state.staged.size))
        screen.presenter.dispatch(ThreadIntent.ChooseAgain(b))
        runCurrent()
        assertEquals("second\nmy own" to b, screen.state.composer to screen.state.resending)
        assertNull(screen.state.replyTo)
        assertEquals(emptyList(), screen.state.staged, "the first one's picture")
        assertEquals(rowA, screen.pending.first { it.clientMsgId == a }, "not sent, with its actions")
        screen.presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals(listOf(Sent(CONV, "second\nmy own", emptyList(), b)), app.sentAfterRefusals())
        assertEquals(listOf(rowA), screen.pending)
    }

    @Test
    fun messagesAreKeptInTheOrderTheyWereSent() = runTest {
        val app = app()
        app.fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val screen = app.open(CONV)
        val slow = CompletableDeferred<Unit>()
        val thread = app.fx.chat.thread(CONV)
        app.fx.chat.outbox.inOrder {
            slow.await()
            thread.store(null, "one", null, emptyList())
        }
        for (text in listOf("two", "three")) {
            screen.presenter.dispatch(ThreadIntent.ComposerChanged(text))
            screen.presenter.dispatch(ThreadIntent.Send)
        }
        runCurrent()
        slow.complete(Unit)
        runCurrent()
        assertEquals(listOf("one", "two", "three"), app.fx.chat.outbox.entries().map { it.body })
        thread.close()
    }

    @Test
    fun aRefusedPictureWithoutTextIsNotReplacedByWhatIsWrittenAfterReturning() = runTest {
        val app = app()
        val id = refused(app, "", "old/a")
        val first = app.open(CONV)
        first.presenter.dispatch(ThreadIntent.ChooseAgain(id))
        runCurrent()
        assertEquals(id, first.state.resending)
        first.leave()
        runCurrent()
        val back = app.open(CONV)
        assertNull(back.state.resending, "nothing on the screen says so")
        back.presenter.dispatch(ThreadIntent.ComposerChanged("hello"))
        back.presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals("hello", app.sentAfterRefusals().single().body)
        assertTrue(app.sentAfterRefusals().single().id != id)
        assertEquals(id, back.pending.single().clientMsgId, "the refused picture stays, with its actions")
    }

    @Test
    fun aMessageAnotherScreenSentAnewIsNoLongerTheOneToReplace() = runTest {
        val app = app()
        val id = refused(app, "look", "old/a")
        val one = app.open(CONV)
        val two = app.open(CONV)
        app.fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        one.presenter.dispatch(ThreadIntent.ChooseAgain(id))
        two.presenter.dispatch(ThreadIntent.ChooseAgain(id))
        runCurrent()
        two.presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertNull(one.state.thread.pending.single().failure, "it waits to be sent")
        assertNull(one.state.resending)
    }
}
