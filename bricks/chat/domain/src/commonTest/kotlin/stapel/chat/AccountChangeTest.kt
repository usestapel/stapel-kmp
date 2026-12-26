package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import stapel.audio.AudioFileFormat
import stapel.audio.AudioStorage
import stapel.audio.RecordedAudio
import stapel.cache.CacheStoreFactory
import stapel.cache.PartitionId
import stapel.cache.StoredEntry
import stapel.cache.WipeTarget
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.internal.ChatSpecs
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.thread.ChatThread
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
import stapel.wire.ActiveAccount
import stapel.wire.CallAccount
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.milliseconds
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams

/** Another account takes over the app: what this one wrote stays its own. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountChangeTest {
    private fun TestScope.chat(stores: CacheStoreFactory = KeptStores(), media: MediaUploader? = null, recordings: AudioStorage? = null) =
        Fixture(this, stores = stores, media = media, recordings = recordings).apply {
            api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0)) }
            api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
            api.on(Ops.READ) { FakeAnswer.Failure(TransportFailure.Offline()) }
            api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        }

    /** As the session and the cache binding make it: the cache leaves the account before the next one is known. */
    private suspend fun TestScope.become(fx: Fixture, account: String) {
        fx.cache.wipe(WipeTarget.Account(assertNotNull(fx.viewer), keepLocal = true))
        fx.viewer = account
        fx.cache.setAccount(account)
        runCurrent()
    }

    private suspend fun TestScope.open(fx: Fixture): ChatThread = fx.chat.thread(CONV).also {
        it.open()
        runCurrent()
    }

    private fun Fixture.accept() = api.on(Ops.SEND) { call -> FakeAnswer.Value(rest(1, sender = ME, clientMsgId = (call.body as SendMessageRequest).clientMsgId)) }

    private fun Fixture.sends(): List<String?> = sentBy.filter { it.first == Ops.SEND }.map { assertNotNull(it.second, "sent as whoever is signed in").id }

    private fun envelope(status: Int, code: String) = ErrorEnvelope(ErrorCode(code), status, ErrorParams(emptyMap()), serverText = code)

    private fun Fixture.bodies(): List<String?> = calls(Ops.SEND).map { (it.body as SendMessageRequest).body }

    @Test
    fun anUnsentMessageIsHeldForItsWriter() = runTest {
        val fx = chat().apply { signIn() }
        val screen = open(fx)
        screen.send("mine")
        assertEquals(listOf<String?>(ME), fx.sends())
        become(fx, PEER)
        screen.close()
        fx.accept()
        assertEquals(emptyList(), fx.chat.outbox.entries(), "the next account sees it")
        val theirs = open(fx)
        theirs.flush()
        screen.flush()
        advanceTimeBy(5.minutes)
        assertEquals(1, fx.sends().size, "sent while another account is signed in")
        theirs.close()
        become(fx, ME)
        open(fx).flush()
        runCurrent()
        assertEquals(listOf<String?>(ME, ME), fx.sends())
        assertEquals(emptyList(), fx.chat.outbox.entries())
    }

    @Test
    fun aMessageFinishedOnTheFormerAccountsScreenIsNobodysToSend() = runTest {
        val fx = chat().apply { signIn() }
        val screen = open(fx)
        become(fx, PEER)
        fx.accept()
        screen.send("late")
        runCurrent()
        assertEquals(emptyList(), fx.sends())
        assertEquals(emptyList(), fx.chat.outbox.entries(), "one account's words are in another's outbox")
        for (op in listOf(Ops.EDIT, Ops.DELETE)) fx.api.on(op) { FakeAnswer.Failure(TransportFailure.Unauthenticated(null)) }
        screen.markRead(3)
        screen.edit("m1", "x")
        screen.delete("m1")
        val acts = fx.sentBy.filter { it.first in setOf(Ops.READ, Ops.EDIT, Ops.DELETE) }
        assertEquals(3, acts.size)
        assertTrue(acts.all { it.second?.id == ME }, "$acts")
    }

    @Test
    fun aSendThatFindsTheSessionChangedWaitsAndIsNotRefused() = runTest {
        for (failure in listOf(TransportFailure.Unauthenticated(null), TransportFailure.Unauthenticated(envelope(409, "error.409.account_mismatch")))) {
            val fx = chat().apply { signIn() }
            fx.api.on(Ops.SEND) { FakeAnswer.Failure(failure) }
            val thread = open(fx)
            thread.send("one")
            thread.send("two")
            val (one, two) = fx.chat.outbox.entries()
            assertNull(one.failure)
            assertNotNull(one.retryAt, "it waits")
            assertNull(two.failure)
            assertTrue("two" !in fx.bodies(), "the walk went on")
        }
    }

    /** What a misplaced call inside a delivery answers: waiting would not cure it, so the person is told. */
    @Test
    fun anErrorOfTheAppsOwnIsShownAndDoesNotWaitForEver() = runTest {
        val bug = TransportFailure.Unexpected("called without a session")
        val fx = chat().apply { signIn() }
        fx.api.on(Ops.SEND) { FakeAnswer.Failure(bug) }
        val thread = open(fx)
        thread.send("one")
        val text = fx.chat.outbox.entries().single()
        assertEquals(bug.code.value, text.failure, "it waits, and nobody is told")
        assertNull(text.retryAt)
        fx.accept()
        thread.retry(text.clientMsgId)
        assertEquals(emptyList(), fx.chat.outbox.entries(), "kept, and sent when asked again")

        val files = AudioStorage.memory()
        val handle = files.create("voice-1.m4a").also { files.write(it, byteArrayOf(7, 7, 7)) }
        val answers = ArrayDeque(listOf(StapelResult.Err(bug), StapelResult.Ok(StoredMedia("audio/abc", "cdn"))))
        val uploader = object : MediaUploader {
            override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> =
                answers.removeFirst()
        }
        val spoken = chat(media = uploader, recordings = files).apply { signIn() }
        val screen = open(spoken)
        screen.sendVoice(RecordedAudio(handle, AudioFileFormat.M4aAac, 4200.milliseconds, 3, listOf(0.5f), 100.milliseconds, files))
        val voice = assertNotNull(spoken.chat.outbox.entries().singleOrNull(), "the recording is lost")
        assertEquals(bug.code.value, voice.failure)
        assertNotNull(files.opener(handle), "its file is kept")
        assertTrue(spoken.sends().isEmpty())
        spoken.accept()
        screen.retry(voice.clientMsgId)
        assertEquals(listOf<String?>(ME), spoken.sends())
        assertEquals(emptyList(), spoken.chat.outbox.entries())
    }

    @Test
    fun anEntryStoredWithoutItsWriterIsItsPartitions() = runTest {
        val stores = KeptStores()
        val before = chat(stores).apply { signIn() }
        open(before).apply { send("old") }.close()
        // As a device holds it that stored it before entries named their writer.
        val entries = stores.open(PartitionId.account(ME)).entries
        val key = ChatSpecs.outbox.key.storageKey
        val row = assertNotNull(entries.get(key))
        val text = row.payload.decodeToString()
        assertTrue("\"accountId\"" in text)
        val old = text.replace(Regex(",?\"accountId\":\"[^\"]*\""), "").encodeToByteArray()
        entries.put(StoredEntry(row.storageKey, row.namespace, old, row.schemaHash, row.fetchedAtMillis, row.invalidated))
        val after = chat(stores).apply { signIn() }
        assertEquals(listOf("old"), after.chat.outbox.entries().map { it.body }, "the message is lost")
        after.accept()
        open(after).flush()
        assertEquals(listOf<String?>(ME), after.sends())
        assertEquals(emptyList(), after.chat.outbox.entries())
    }

    @Test
    fun anUploadedPictureIsItsPickersIncludingARetry() = runTest {
        var signedIn = ME
        val seen = mutableListOf<String?>()
        val answers = ArrayDeque(listOf(StapelResult.Err(TransportFailure.Offline()), StapelResult.Ok(StoredMedia("image/a", "cdn"))))
        val uploader = object : MediaUploader {
            override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> {
                seen += currentCoroutineContext()[CallAccount]?.id
                return answers.removeFirst()
            }
        }
        val queue = MediaUploaderQueue(uploader, backgroundScope, account = ActiveAccount { CallAccount(signedIn) })
        queue.add(listOf(PictureToSend(ImageSource("a.jpg", "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } }, LocalPicture("file:///a.jpg", 4, 3))))
        runCurrent()
        val picture = queue.items.value.single()
        assertIs<StagePhase.Failed>(picture.phase)
        signedIn = PEER
        queue.retry(picture.id)
        runCurrent()
        assertEquals(listOf<String?>(ME, ME), seen)
    }

    /** The queue of a host that builds it itself: an uploader that runs as the signed-in account must not get the next one's. */
    @Test
    fun aPictureWaitingInAHandBuiltQueueIsNotUploadedAsTheNextAccount() = runTest {
        var signedIn: String? = ME
        val uploadedAs = mutableListOf<String?>()
        val uploader = object : MediaUploader {
            override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> {
                val maker = currentCoroutineContext()[CallAccount]
                if (maker != null && maker.id != signedIn) return StapelResult.Err(TransportFailure.Unauthenticated(null))
                uploadedAs += signedIn
                return StapelResult.Err(TransportFailure.Offline())
            }
        }
        val queue = MediaUploaderQueue(uploader, backgroundScope, { signedIn?.let(::CallAccount) })
        queue.add(listOf(PictureToSend(ImageSource("a.jpg", "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } })))
        runCurrent()
        signedIn = PEER
        queue.retry(queue.items.value.single().id)
        runCurrent()
        assertEquals(listOf<String?>(ME), uploadedAs, "picked by $ME, uploaded as $PEER")
        val waiting = assertIs<StagePhase.Failed>(queue.items.value.single().phase)
        assertTrue(waiting.retryable, "its picker may come back")
        signedIn = ME
        queue.retry(queue.items.value.single().id)
        runCurrent()
        assertEquals(listOf<String?>(ME, ME), uploadedAs)

        signedIn = null
        val nobodys = MediaUploaderQueue(uploader, backgroundScope, { signedIn?.let(::CallAccount) })
        nobodys.add(listOf(PictureToSend(ImageSource("b.jpg", "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } })))
        runCurrent()
        signedIn = PEER
        nobodys.retry(nobodys.items.value.single().id)
        runCurrent()
        assertEquals(2, uploadedAs.size, "picked by nobody, uploaded as $PEER")
        assertEquals(false, assertIs<StagePhase.Failed>(nobodys.items.value.single().phase).retryable)
    }

    /** An error of the app's own ended the upload: the person's retry is a real one, as for a message. */
    @Test
    fun aPictureThatFailedForAnErrorOfTheAppsOwnGoesWhenAskedAgain() = runTest {
        val answers = ArrayDeque(listOf(StapelResult.Err(TransportFailure.Unexpected("called without a session")), StapelResult.Ok(StoredMedia("image/a", "cdn"))))
        val uploader = object : MediaUploader {
            override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> =
                answers.removeFirst()
        }
        val queue = stapel.chat.upload.ChatUploadsFactory.over(uploader, { CallAccount(ME) }).create(backgroundScope)
        queue.add(listOf(PictureToSend(ImageSource("a.jpg", "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } })))
        runCurrent()
        assertTrue(assertIs<StagePhase.Failed>(queue.items.value.single().phase).retryable, "the retry button does nothing")
        queue.retry(queue.items.value.single().id)
        runCurrent()
        assertIs<StagePhase.Done>(queue.items.value.single().phase)
    }

    /** What the sign-out question asks: this account's messages and drafts, from this device alone. */
    @Test
    fun whatSigningOutWouldLoseIsKnownPerAccountAndWithoutTheNetwork() = runTest {
        val stores = KeptStores()
        val fx = chat(stores).apply { signIn() }
        fx.api.on(Ops.ACTIVITY) { FakeAnswer.Failure(TransportFailure.Offline()) }
        assertEquals(ChatUnsent(ME, 0, 0, hasDraft = false), fx.chat.unsentNow())
        val seen = mutableListOf<ChatUnsent>()
        backgroundScope.launch { fx.chat.unsent.collect { seen += it } }
        val thread = open(fx)
        thread.send("one")
        thread.send("two")
        runCurrent()
        assertEquals(2, seen.last().messages)
        val composer = ThreadPresenter(fx.chat, CONV, PresenterContext(backgroundScope))
        composer.dispatch(ThreadIntent.ComposerChanged("not sent"))
        runCurrent()
        assertEquals(ChatUnsent(ME, 2, 0, hasDraft = true), seen.last(), "text in an open composer")
        composer.dispatch(ThreadIntent.ComposerChanged("  "))
        runCurrent()
        assertEquals(false, seen.last().hasDraft)
        thread.close()
        become(fx, PEER)
        val calls = fx.api.calls.size
        assertEquals(ChatUnsent(PEER, 0, 0, hasDraft = false), fx.chat.unsentNow(), "the next account is asked about the former one's")
        assertTrue(fx.chat.unsentNow().isEmpty)
        assertEquals(calls, fx.api.calls.size, "asked the network")
        // A cold start, asked before the cache has opened: the answer is the stored outbox, not an empty one.
        become(fx, ME)
        val cold = chat(stores)
        val asked = async { cold.chat.unsentNow() }
        cold.cache.expectAccount()
        runCurrent()
        assertEquals(false, cold.chat.unsent.first().isEmpty, "an outbox that is not read yet is called empty")
        cold.signIn()
        assertEquals(2, asked.await().messages)
    }

    /** A store that fails or never answers: the person is asked, and the question does not hang. */
    @Test
    fun anOutboxNobodyCanReadIsUnknownAndNotEmpty() = runTest {
        for (hangs in listOf(false, true)) {
            val stores = KeptStores()
            chat(stores).apply { signIn() }.let { open(it).send("one") }
            stores.onGet = { if (hangs) withContext(NonCancellable) { awaitCancellation() } else error("the disk") }
            val fx = chat(stores).apply { signIn() }
            val asked = async { fx.chat.unsentNow() }
            advanceTimeBy(1001.milliseconds)
            assertTrue(asked.isCompleted, "hangs=$hangs: the sign-out waits for the store")
            assertEquals(ChatUnsent(ME, 0, 0, hasDraft = false, known = false), asked.await())
            assertEquals(false, asked.await().isEmpty, "hangs=$hangs")
        }
    }

    @Test
    fun aRecordingIsUploadedAsItsWriter() = runTest {
        val seen = mutableListOf<String?>()
        val uploader = object : MediaUploader {
            override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> {
                seen += currentCoroutineContext()[CallAccount]?.id
                return StapelResult.Err(TransportFailure.Unauthenticated(null))
            }
        }
        val files = AudioStorage.memory()
        val handle = files.create("voice-1.m4a").also { files.write(it, byteArrayOf(7, 7, 7)) }
        val fx = chat(media = uploader, recordings = files).apply { signIn() }
        val thread = open(fx)
        thread.sendVoice(RecordedAudio(handle, AudioFileFormat.M4aAac, 4200.milliseconds, 3, listOf(0.5f), 100.milliseconds, files))
        assertEquals(listOf<String?>(ME), seen)
        assertNull(fx.chat.outbox.entries().single().failure, "it waits for its writer")
        assertTrue(fx.sends().isEmpty())
    }
}
