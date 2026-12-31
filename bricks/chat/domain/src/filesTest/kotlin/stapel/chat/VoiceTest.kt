package stapel.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.audio.RecordedAudio
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.model.OutboxVoice
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadPresenter
import stapel.mvi.PresenterContext
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.Remediation
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import kotlinx.coroutines.test.advanceTimeBy
import stapel.wire.MediaSourceUnreadable
import stapel.wire.StoredMedia
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** A media service the test answers upload by upload; it reads the whole file to prove it was readable. */
private class AudioStore : MediaUploader {
    val purposes = mutableListOf<MediaPurpose>()
    val bytes = mutableListOf<ByteArray>()
    var next = CompletableDeferred<StapelResult<StoredMedia, StapelError>>()

    override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> {
        purposes += purpose
        bytes += file.open().buffered().use { it.readByteArray() }
        return next.await().also { next = CompletableDeferred() }
    }
}

private class Refused(status: Int) : StapelError {
    override val code: ErrorCode = ErrorCode("error.$status.refused")
    override val status: Int = status
    override val params: ErrorParams = ErrorParams(emptyMap())
    override val remediation: Remediation = Remediation.entries.first()
    override val envelope: ErrorEnvelope? = null
}

// jvm and Android host tests run at once on one machine: each test process names its own files.
private val run = kotlin.random.Random.nextLong().toULong().toString(16)
private var files = 0

/** A real file in the temporary directory, as the recorder leaves one. */
private fun recording(levels: List<Float> = listOf(0.1f, 0.9f, 0.4f)): RecordedAudio {
    val path = Path(SystemTemporaryDirectory, "chat-voice-test-$run-${files++}.m4a")
    SystemFileSystem.sink(path).buffered().use { it.write(byteArrayOf(7, 7, 7)) }
    return RecordedAudio(AudioHandle(path.toString()), AudioFileFormat.M4aAac, 4200.milliseconds, 3, levels, 100.milliseconds, AudioStorage.files(SystemTemporaryDirectory.toString()))
}

private fun exists(audio: RecordedAudio) = SystemFileSystem.exists(Path(audio.handle.id))

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceTest {
    private fun TestScope.open(store: MediaUploader?, sendVoice: Boolean = true): Pair<Fixture, ThreadPresenter> {
        val fx = Fixture(this, media = store, sendVoice = sendVoice)
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1))) }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        return fx to ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
    }

    @Test
    fun aVoiceShowsAtOnceIsUploadedAsAudioThenSentAsItsReferenceAndItsFileIsDeleted() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        fx.api.on(Ops.SEND) { call ->
            val request = call.body as SendMessageRequest
            FakeAnswer.Value(rest(2, sender = ME, body = "", clientMsgId = request.clientMsgId))
        }
        fx.signIn()
        runCurrent()
        assertTrue(presenter.state.value.canRecord)
        val audio = recording()
        presenter.dispatch(ThreadIntent.ReplyTo("m1"))
        presenter.dispatch(ThreadIntent.SendVoice(audio))
        runCurrent()

        val pending = presenter.state.value.thread.pending.single()
        val voice = assertNotNull(pending.voice, "the pending bubble has the recording before any upload answers")
        assertEquals(audio.handle.id, voice.recording)
        assertEquals(4200, voice.durationMs)
        assertEquals(audio.waveform(OutboxVoice.WAVEFORM_BARS), voice.waveform, "the recorder's own levels")
        assertEquals("m1", pending.replyTo)
        assertEquals(listOf(MediaPurpose.Audio), store.purposes)
        assertEquals(listOf(7, 7, 7), store.bytes.single().map { it.toInt() }, "the recording's own bytes")
        assertEquals(0, fx.calls(Ops.SEND).size, "the message waits for its upload")

        store.next.complete(StapelResult.Ok(StoredMedia("audio/h1", "cdn")))
        runCurrent()
        val sent = fx.calls(Ops.SEND).single().body as SendMessageRequest
        val attachment = sent.attachments.orEmpty().single() as JsonObject
        assertEquals("audio/h1", attachment.getValue("key").jsonPrimitive.content)
        assertEquals("audio", attachment.getValue("type").jsonPrimitive.content)
        assertEquals("4200", attachment.getValue("duration_ms").jsonPrimitive.content)
        assertEquals("m1", sent.replyTo)
        assertEquals(emptyList(), presenter.state.value.thread.pending, "committed")
        assertFalse(exists(audio), "the outbox deletes the recording once the message is committed")
        assertEquals(audio.waveform(OutboxVoice.WAVEFORM_BARS), presenter.state.value.localVoices[pending.clientMsgId]?.waveform)
    }

    @Test
    fun noAnswerKeepsItWaitingAndTheStoredReferenceIsNeverUploadedTwice() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        var sendAnswer: FakeAnswer = FakeAnswer.Failure(TransportFailure.Offline())
        fx.api.on(Ops.SEND) { sendAnswer }
        fx.signIn()
        runCurrent()
        val audio = recording()
        presenter.dispatch(ThreadIntent.SendVoice(audio))
        runCurrent()
        store.next.complete(StapelResult.Err(TransportFailure.Offline()))
        runCurrent()
        val waiting = presenter.state.value.thread.pending.single()
        assertNull(waiting.failure, "no answer is not a refusal")
        assertNull(waiting.voice?.key)

        presenter.dispatch(ThreadIntent.Retry(waiting.clientMsgId))
        runCurrent()
        assertEquals(2, store.purposes.size, "the next flush uploads again")
        store.next.complete(StapelResult.Ok(StoredMedia("audio/h2", "cdn")))
        runCurrent()
        assertEquals("audio/h2", presenter.state.value.thread.pending.single().voice?.key, "the reference is kept in the entry")
        assertEquals(1, fx.calls(Ops.SEND).size, "the send went and found no answer")

        sendAnswer = FakeAnswer.Value(rest(2, sender = ME, body = "", clientMsgId = waiting.clientMsgId))
        presenter.dispatch(ThreadIntent.Retry(waiting.clientMsgId))
        runCurrent()
        assertEquals(2, store.purposes.size, "a stored recording is not uploaded again")
        assertEquals(2, fx.calls(Ops.SEND).size)
        assertTrue(presenter.state.value.thread.pending.isEmpty())
        assertFalse(exists(audio))
    }

    @Test
    fun aRecordingRefusedAsNotOursIsUploadedAnewBeforeItIsSentAgain() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        fx.api.on(Ops.SEND) { refusal("error.403.chat_attachment_not_owned", 403) }
        fx.signIn()
        runCurrent()
        val audio = recording()
        presenter.dispatch(ThreadIntent.SendVoice(audio))
        runCurrent()
        store.next.complete(StapelResult.Ok(StoredMedia("audio/refused", "cdn")))
        runCurrent()
        val refused = presenter.state.value.thread.pending.single()
        assertTrue(refused.canRetry && !refused.needsNewAttachment, "the recording is on this device")
        fx.api.on(Ops.SEND) { call -> FakeAnswer.Value(rest(2, sender = ME, body = "", clientMsgId = (call.body as SendMessageRequest).clientMsgId)) }
        presenter.dispatch(ThreadIntent.Retry(refused.clientMsgId))
        runCurrent()
        assertEquals(2, store.purposes.size, "uploaded again")
        assertEquals(1, fx.calls(Ops.SEND).size, "nothing is sent before that")
        store.next.complete(StapelResult.Ok(StoredMedia("audio/fresh", "cdn")))
        runCurrent()
        val sent = fx.calls(Ops.SEND).map { it.body as SendMessageRequest }
        assertEquals(listOf(listOf("audio/refused"), listOf("audio/fresh")), sent.map { r -> r.attachments.orEmpty().map { (it as JsonObject).getValue("key").jsonPrimitive.content } })
        assertEquals(setOf<String?>(refused.clientMsgId), sent.map { it.clientMsgId }.toSet())
        assertTrue(presenter.state.value.thread.pending.isEmpty())
        assertFalse(exists(audio))
    }

    @Test
    fun aRefusedUploadMarksTheEntryFailedAndDiscardDeletesTheFile() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.signIn()
        runCurrent()
        val audio = recording()
        presenter.dispatch(ThreadIntent.SendVoice(audio))
        runCurrent()
        store.next.complete(StapelResult.Err(Refused(413)))
        runCurrent()
        val failed = presenter.state.value.thread.pending.single()
        assertEquals("error.413.refused", failed.failure)
        assertEquals(0, fx.calls(Ops.SEND).size)
        assertTrue(exists(audio), "a refused recording is kept for retry or discard")
        presenter.dispatch(ThreadIntent.Discard(failed.clientMsgId))
        runCurrent()
        assertTrue(presenter.state.value.thread.pending.isEmpty())
        assertFalse(exists(audio), "discard deletes the recording")
    }

    @Test
    fun aRecordingThatCannotBeReadFailsItsMessageAndIsNotTriedForEver() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.SendVoice(recording()))
        runCurrent()
        store.next.complete(StapelResult.Err(MediaSourceUnreadable("gone")))
        runCurrent()
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals("stapel.media.source_unreadable", presenter.state.value.thread.pending.single().failure)
        assertEquals(1, store.purposes.size)
    }

    @Test
    fun anAppThatSendsNoVoiceRefusesItWithTheUploaderBoundAndTheServerWilling() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store, sendVoice = false)
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.signIn()
        runCurrent()
        assertTrue(presenter.state.value.thread.shown)
        assertFalse(fx.chat.canSendVoice)
        assertFalse(presenter.state.value.canRecord)
        val sent = recording()
        val staged = recording()
        presenter.dispatch(ThreadIntent.SendVoice(sent))
        presenter.dispatch(ThreadIntent.StageVoice(staged))
        runCurrent()
        assertTrue(presenter.state.value.thread.pending.isEmpty())
        assertNull(presenter.state.value.voiceDraft)
        assertEquals(0, store.purposes.size)
        assertFalse(exists(sent) || exists(staged), "a recording that cannot be sent is not left behind")
    }

    @Test
    fun withoutAMediaUploaderNothingIsRecordedOrSent() = runTest {
        val (fx, presenter) = open(null)
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.signIn()
        runCurrent()
        assertFalse(presenter.state.value.canRecord)
        val audio = recording()
        presenter.dispatch(ThreadIntent.SendVoice(audio))
        runCurrent()
        assertTrue(presenter.state.value.thread.pending.isEmpty())
        assertFalse(exists(audio), "a recording that cannot be sent is not left behind")
    }

    @Test
    fun aStagedDraftIsHeldUntilSentOrDiscarded() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.signIn()
        runCurrent()
        val first = recording()
        presenter.dispatch(ThreadIntent.StageVoice(first))
        runCurrent()
        assertEquals(first, presenter.state.value.voiceDraft)
        assertTrue(store.purposes.isEmpty(), "a draft is not uploaded")
        val second = recording()
        presenter.dispatch(ThreadIntent.StageVoice(second))
        runCurrent()
        assertFalse(exists(first), "a replaced draft is deleted")
        presenter.dispatch(ThreadIntent.DiscardVoiceDraft)
        runCurrent()
        assertNull(presenter.state.value.voiceDraft)
        assertFalse(exists(second))

        val third = recording()
        presenter.dispatch(ThreadIntent.StageVoice(third))
        presenter.dispatch(ThreadIntent.SendVoiceDraft)
        runCurrent()
        assertNull(presenter.state.value.voiceDraft)
        assertEquals(third.handle.id, presenter.state.value.thread.pending.single().voice?.recording)
        assertEquals(listOf(MediaPurpose.Audio), store.purposes)
    }

    /** An app that records and binds no storage for the chat: the entry finds the file by its path. */
    @Test
    fun withNoStorageBoundTheRecordingIsReadFromItsOwn() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        fx.api.on(Ops.SEND) { FakeAnswer.Value(rest(2, sender = ME, body = "", clientMsgId = (it.body as SendMessageRequest).clientMsgId)) }
        fx.signIn()
        runCurrent()
        val storage = AudioStorage.files(Path(SystemTemporaryDirectory, "chat-voice-own-$run-${files++}").toString())
        val handle = storage.create("v.m4a").also { storage.write(it, byteArrayOf(7, 8)) }
        presenter.dispatch(ThreadIntent.SendVoice(RecordedAudio(handle, AudioFileFormat.M4aAac, 4200.milliseconds, 2, listOf(0.5f), 100.milliseconds, storage)))
        runCurrent()
        assertEquals(listOf(7, 8), store.bytes.singleOrNull()?.map { it.toInt() })
        store.next.complete(StapelResult.Ok(StoredMedia("audio/h1", "cdn")))
        runCurrent()
        assertEquals(1, fx.calls(Ops.SEND).size)
        assertEquals(-1, storage.length(handle), "left on the device")
    }

    @Test
    fun editingTurnsRecordingOff() = runTest {
        val (fx, presenter) = open(AudioStore())
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1, sender = ME))) }
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.StartEdit("m1"))
        runCurrent()
        assertFalse(presenter.state.value.canRecord)
        presenter.dispatch(ThreadIntent.StartEdit(null))
        runCurrent()
        assertTrue(presenter.state.value.canRecord)
    }

    @Test
    fun aVoiceDiscardedWhileItUploadsIsNotSentAndDoesNotHoldUpTheNextMessage() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        fx.api.on(Ops.SEND) { call ->
            val request = call.body as SendMessageRequest
            FakeAnswer.Value(rest(2, sender = ME, body = request.body.orEmpty(), clientMsgId = request.clientMsgId))
        }
        fx.signIn()
        runCurrent()
        val audio = recording()
        presenter.dispatch(ThreadIntent.SendVoice(audio))
        runCurrent()
        presenter.dispatch(ThreadIntent.ComposerChanged("after it"))
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        val upload = store.next
        presenter.dispatch(ThreadIntent.Discard(presenter.state.value.thread.pending.first { it.voice != null }.clientMsgId))
        runCurrent()
        assertFalse(exists(audio), "the recording is gone with the message")
        assertEquals(listOf<String?>("after it"), fx.calls(Ops.SEND).map { (it.body as SendMessageRequest).body }, "the upload no longer holds the queue")
        upload.complete(StapelResult.Ok(StoredMedia("audio/h1", "cdn")))
        runCurrent()
        assertEquals(1, fx.calls(Ops.SEND).size, "a late upload result sends nothing")
    }

    @Test
    fun aVoiceWhoseUploadCannotBeStoppedIsStillNotSent() = runTest {
        val gate = CompletableDeferred<Unit>()
        val stubborn = MediaUploader { _, _, _ ->
            withContext(NonCancellable) { gate.await() }
            StapelResult.Ok(StoredMedia("audio/h1", "cdn"))
        }
        val (fx, presenter) = open(stubborn)
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.SendVoice(recording()))
        runCurrent()
        presenter.dispatch(ThreadIntent.Discard(presenter.state.value.thread.pending.single().clientMsgId))
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(0, fx.calls(Ops.SEND).size)
        assertTrue(presenter.state.value.thread.pending.isEmpty())
    }

    @Test
    fun anUploadedVoiceDiscardedBeforeItIsSentIsNotSentAgain() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.SendVoice(recording()))
        runCurrent()
        store.next.complete(StapelResult.Ok(StoredMedia("audio/h1", "cdn")))
        runCurrent()
        val stored = presenter.state.value.thread.pending.single()
        assertEquals("audio/h1", stored.voice?.key)
        presenter.dispatch(ThreadIntent.Discard(stored.clientMsgId))
        runCurrent()
        val before = fx.calls(Ops.SEND).size
        fx.chat.thread(CONV).flush()
        assertEquals(before, fx.calls(Ops.SEND).size)
    }

    @Test
    fun aVoiceDiscardedWhileItWaitsItsTurnIsNeverUploaded() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.SendVoice(recording()))
        presenter.dispatch(ThreadIntent.SendVoice(recording()))
        runCurrent()
        presenter.dispatch(ThreadIntent.Discard(presenter.state.value.thread.pending.last().clientMsgId))
        presenter.dispatch(ThreadIntent.Discard(presenter.state.value.thread.pending.first().clientMsgId))
        runCurrent()
        assertEquals(1, store.purposes.size)
        assertEquals(0, fx.calls(Ops.SEND).size)
    }

    @Test
    fun voiceIsOfferedOnlyOnceTheServerSaysAttachmentsAreOn() = runTest {
        val (off, silent) = open(AudioStore())
        off.api.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities(attachments = false)) }
        off.signIn()
        assertFalse(silent.state.value.canRecord, "not known yet")
        runCurrent()
        assertFalse(silent.state.value.canRecord)
        val (on, speaking) = open(AudioStore())
        assertFalse(speaking.state.value.canRecord, "not known yet")
        on.signIn()
        runCurrent()
        assertTrue(speaking.state.value.canRecord)
    }

    private suspend fun TestScope.editing(store: AudioStore = AudioStore()): ThreadPresenter {
        val (fx, presenter) = open(store)
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1, sender = ME))) }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        fx.signIn()
        runCurrent()
        return presenter
    }

    @Test
    fun aRecordingThatEndsDuringAnEditIsHeldAndIsThereAfterIt() = runTest {
        val presenter = editing()
        val audio = recording()
        presenter.dispatch(ThreadIntent.StartEdit("m1"))
        presenter.dispatch(ThreadIntent.StageVoice(audio))
        runCurrent()
        assertTrue(exists(audio), "what was said is deleted")
        assertEquals("m1", presenter.state.value.editing)
        presenter.dispatch(ThreadIntent.StartEdit(null))
        runCurrent()
        assertEquals(audio, presenter.state.value.voiceDraft)
    }

    @Test
    fun aRecordingSentAsAnEditOpensGoesAndTheEditStays() = runTest {
        val presenter = editing()
        val audio = recording()
        presenter.dispatch(ThreadIntent.StartEdit("m1"))
        presenter.dispatch(ThreadIntent.SendVoice(audio))
        runCurrent()
        assertTrue(exists(audio), "what was said is deleted")
        assertEquals(audio.handle.id, presenter.state.value.thread.pending.single().voice?.recording)
        assertEquals("m1", presenter.state.value.editing)
        assertEquals("m1", presenter.state.value.composer)
    }

    @Test
    fun anEditSavedAfterAVoiceLeftIsStillAnEditAndNoNewMessage() = runTest {
        val (fx, presenter) = open(AudioStore())
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1, sender = ME))) }
        fx.api.on(Ops.EDIT) { FakeAnswer.Value(rest(1, revSeq = 3, sender = ME, body = "better")) }
        fx.signIn()
        runCurrent()
        presenter.dispatch(ThreadIntent.StartEdit("m1"))
        presenter.dispatch(ThreadIntent.ComposerChanged("better"))
        presenter.dispatch(ThreadIntent.SendVoice(recording()))
        runCurrent()
        assertEquals(1, presenter.state.value.thread.pending.size, "the voice leaves once")
        assertEquals("m1" to "better", presenter.state.value.editing to presenter.state.value.composer)
        presenter.dispatch(ThreadIntent.Send)
        runCurrent()
        assertEquals(1, fx.calls(Ops.EDIT).size)
        assertNull(presenter.state.value.editing)
        assertEquals("", presenter.state.value.composer)
        assertTrue(presenter.state.value.thread.pending.single().voice != null, "the edited text is no new message")
    }

    @Test
    fun aRecordingSentIntoAThreadThatClosedIsHeld() = runTest {
        val store = AudioStore()
        val (fx, presenter) = open(store)
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation().copy(state = stapel.chat.api.model.ConversationResponseState.Closed, canPost = false)) }
        fx.signIn()
        runCurrent()
        assertFalse(presenter.state.value.thread.access.canWrite)
        val audio = recording()
        presenter.dispatch(ThreadIntent.SendVoice(audio))
        runCurrent()
        assertTrue(exists(audio), "what was said is deleted")
        assertEquals(audio, presenter.state.value.voiceDraft)
        assertTrue(presenter.state.value.thread.pending.isEmpty() && store.purposes.isEmpty(), "nothing is sent")
    }

    @Test
    fun aDraftIsNotTheNextAccountsAndItsFileIsErased() = runTest {
        val (fx, presenter) = open(AudioStore())
        fx.signIn()
        runCurrent()
        val audio = recording()
        presenter.dispatch(ThreadIntent.StageVoice(audio))
        runCurrent()
        assertTrue(exists(audio))
        fx.viewer = PEER
        fx.cache.setAccount(PEER)
        runCurrent()
        assertNull(presenter.state.value.voiceDraft)
        assertFalse(exists(audio), "the file outlives its account")
        // What the recorder hands over after the change is nobody's either.
        val late = recording()
        presenter.dispatch(ThreadIntent.StageVoice(late))
        runCurrent()
        assertFalse(exists(late))
        val next = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        runCurrent()
        assertNull(next.state.value.voiceDraft)
    }

    @Test
    fun aDraftIsErasedWhenItsScreenEndsWithASignOut() = runTest {
        val (fx, _) = open(AudioStore())
        fx.signIn()
        val screen = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        val presenter = ThreadPresenter(fx.chat, CONV, PresenterContext(screen))
        runCurrent()
        val audio = recording()
        presenter.dispatch(ThreadIntent.StageVoice(audio))
        runCurrent()
        fx.chat.forgetUnsent(ME)
        fx.viewer = null
        screen.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        runCurrent()
        assertFalse(exists(audio), "the file outlives the sign-out")
    }
}
