package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.audio.AudioFileFormat
import stapel.audio.AudioStorage
import stapel.audio.RecordedAudio
import stapel.cache.CacheStoreFactory
import stapel.cache.WipeTarget
import stapel.cache.WorkspacePartitions
import stapel.cache.WorkspaceScope
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.internal.ChatSpecs
import stapel.chat.thread.ChatThread
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.wire.CallWorkspace
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** The chat in an app with workspaces: what a move keeps, and what it never mixes. */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceMoveTest {
    private fun TestScope.chat(stores: CacheStoreFactory = KeptStores(), media: MediaUploader? = null, recordings: AudioStorage? = null) =
        Fixture(this, stores = stores, workspaces = WorkspacePartitions(setOf("workspaces")), media = media, recordings = recordings).apply {
            api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0)) }
            api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
            api.on(Ops.READ) { FakeAnswer.Failure(TransportFailure.Offline()) }
            api.on(Ops.SEND) { FakeAnswer.Failure(TransportFailure.Offline()) }
        }

    /** A move as the workspaces library makes it: reads wait, the header, the other workspaces' data, the new cache. */
    private suspend fun Fixture.moveTo(id: String) {
        cache.setWorkspace(ME, WorkspaceScope.Pending)
        workspace = id
        cache.wipe(WipeTarget.Workspaces(ME, except = id))
        cache.setWorkspace(ME, WorkspaceScope.Of(id))
    }

    private suspend fun TestScope.open(fx: Fixture): ChatThread = fx.chat.thread(CONV).also {
        it.open()
        runCurrent()
    }

    private fun Fixture.accept() = api.on(Ops.SEND) { call -> FakeAnswer.Value(rest(1, sender = ME, clientMsgId = (call.body as SendMessageRequest).clientMsgId)) }

    private fun Fixture.sends(): List<String?> = sentAs.filter { it.first == Ops.SEND }.map { it.second }

    @Test
    fun anUnsentMessageOutlivesMovesAndIsSentAsTheWorkspaceItWasWrittenIn() = runTest {
        val fx = chat().apply { signIn() }
        fx.moveTo("a")
        val first = open(fx)
        first.send("hello")
        assertEquals(listOf<String?>("a"), first.state.value.pending.map { it.workspaceId })
        first.close()
        fx.moveTo("b")
        assertEquals(listOf<String?>("a"), fx.chat.outbox.entries().map { it.workspaceId }, "the move deleted the message")
        // Sent while the other workspace is active: still as its own.
        fx.accept()
        val second = open(fx)
        second.flush()
        assertEquals(setOf<String?>("a"), fx.sends().toSet())
        assertEquals(emptyList(), fx.chat.outbox.entries())
        second.close()
    }

    @Test
    fun anUnsentMessageOutlivesAMoveBackAndARestart() = runTest {
        val stores = KeptStores()
        val before = chat(stores).apply { signIn() }
        before.moveTo("a")
        open(before).apply { send("hello") }.close()
        before.moveTo("b")
        before.moveTo("a")
        val after = chat(stores).apply { signIn() }
        after.moveTo("b")
        assertEquals(listOf<String?>("a"), after.chat.outbox.entries().map { it.workspaceId })
        after.moveTo("a")
        after.accept()
        open(after).apply { flush() }.close()
        assertEquals(listOf<String?>("a"), after.sends())
        assertEquals(emptyList(), after.chat.outbox.entries())
    }

    @Test
    fun aMessageWrittenBetweenTwoWorkspacesIsKept() = runTest {
        val fx = chat().apply { signIn() }
        fx.moveTo("a")
        val thread = open(fx)
        fx.cache.setWorkspace(ME, WorkspaceScope.Pending)
        fx.workspace = "b"
        thread.send("hello")
        assertEquals(listOf<String?>("a"), fx.chat.outbox.entries().map { it.workspaceId }, "a message to a conversation of a")
        thread.close()
    }

    @Test
    fun aVoiceMessageIsUploadedAsItsWorkspaceAndItsRecordingOutlivesAMove() = runTest {
        val uploads = mutableListOf<String?>()
        var next: StapelResult<StoredMedia, StapelError> = StapelResult.Err(TransportFailure.Offline())
        val media = object : MediaUploader {
            override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> {
                uploads += currentCoroutineContext()[CallWorkspace]?.id
                return next
            }
        }
        val recordings = AudioStorage.memory()
        val fx = chat(media = media, recordings = recordings).apply { signIn() }
        fx.moveTo("a")
        val handle = recordings.create("voice-1.m4a").also { recordings.write(it, byteArrayOf(7, 7, 7)) }
        open(fx).apply { sendVoice(RecordedAudio(handle, AudioFileFormat.M4aAac, 4200.milliseconds, 3, listOf(0.5f), 100.milliseconds, recordings)) }.close()
        fx.moveTo("b")
        assertEquals(handle, fx.chat.outbox.entries().single().voice?.handle, "nothing names the recording any more")
        next = StapelResult.Ok(StoredMedia("audio/1", "cdn"))
        fx.accept()
        open(fx).apply { flush() }.close()
        assertEquals(setOf<String?>("a"), uploads.toSet())
        assertEquals(-1, recordings.length(handle), "a sent recording stayed on the device")
    }

    @Test
    fun aThreadStillLoadingWhenThePersonMovesIsNotStoredInTheNewWorkspace() = runTest {
        val fx = chat().apply { signIn() }
        fx.moveTo("a")
        val thread = open(fx)
        assertNotNull(fx.cache.peek(ChatSpecs.thread(CONV)))
        fx.moveTo("b")
        thread.markRead(1)
        assertNull(fx.cache.peek(ChatSpecs.thread(CONV)), "a conversation of one workspace was stored in another")
        fx.moveTo("a")
        thread.markRead(2)
        assertNotNull(fx.cache.peek(ChatSpecs.thread(CONV)), "back in its workspace the thread is kept again")
        thread.close()
    }

    @Test
    fun withoutWorkspacesNothingIsNamed() = runTest {
        val fx = Fixture(this, stores = KeptStores()).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 0)) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        fx.accept()
        open(fx).apply { send("hello") }.close()
        assertEquals(listOf<String?>(null), fx.sends())
        assertTrue(fx.chat.outbox.entries().isEmpty())
    }
}
