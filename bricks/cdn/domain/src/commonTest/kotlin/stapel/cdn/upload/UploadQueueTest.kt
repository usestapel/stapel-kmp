package stapel.cdn.upload

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.cdn.api.CdnApi
import stapel.cdn.api.CdnApiClient
import stapel.wire.CallAccount
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import stapel.wire.FilePart

@OptIn(ExperimentalCoroutinesApi::class)
class UploadQueueTest {
    private val wire = FakeApiTransport().apply {
        on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
    }
    private val gated = GatedApi(CdnApiClient(wire))
    private val uploader = CdnUploader(gated, { CallAccount("a") }, CountingTranscoder(), dedup = false)
    private val target = UploadTarget.Image("product")

    private fun hashOf(i: Int) = i.toString(16).padStart(64, '0')

    private fun answerInOrder() {
        var n = 0
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded(hash = hashOf(++n))) }
    }

    @Test
    fun atMostParallelismUploadsRunAtOnceAndRefsKeepTheDisplayOrder() = runTest {
        answerInOrder()
        val queue = UploadQueue(uploader, target, backgroundScope, parallelism = 2)
        queue.add(List(3) { UploadKit.source(name = "p$it.jpg") })
        runCurrent()
        assertEquals(2, gated.started, "the third waits for a slot")
        assertEquals(UploadPhase.Queued, queue.items.value[2].phase)
        assertFalse(queue.isSettled)
        gated.release()
        runCurrent()
        assertEquals(3, gated.started)
        assertTrue(queue.isSettled)
        assertEquals(3, queue.refs.size)
        val first = queue.refs.first()
        queue.reorder(0, 2)
        assertEquals(first, queue.refs.last(), "reorder moves the reference with its item")
    }

    @Test
    fun aCancelledWaitingItemNeverUploadsAndARetryRunsIt() = runTest {
        answerInOrder()
        val queue = UploadQueue(uploader, target, backgroundScope, parallelism = 1)
        val ids = queue.add(List(2) { UploadKit.source(name = "p$it.jpg") })
        runCurrent()
        queue.cancel(ids[1])
        runCurrent()
        assertEquals(UploadPhase.Cancelled, queue.items.value[1].phase)
        gated.release()
        runCurrent()
        assertEquals(1, gated.started, "the cancelled item never reached the network")
        assertTrue(queue.retry(ids[1]))
        runCurrent()
        assertIs<UploadPhase.Done>(queue.items.value[1].phase)
        assertEquals(2, queue.refs.size)
    }

    @Test
    fun everyStepOfAnUploadRunsAsTheAccountThatStartedIt() = runTest {
        answerInOrder()
        var signedIn = "a"
        val seen = mutableListOf<String?>()
        val api = object : CdnApi by gated {
            override suspend fun checkFileExistsGet(fileHash: String) = note().let { gated.checkFileExistsGet(fileHash) }

            override suspend fun uploadImage(`file`: FilePart, type: String?, onProgress: ((sent: Long, total: Long?) -> Unit)?) =
                note().let { gated.uploadImage(file, type, onProgress) }

            private suspend fun note() {
                seen += currentCoroutineContext()[CallAccount]?.id
            }
        }
        val queue = UploadQueue(CdnUploader(api, { CallAccount(signedIn) }, CountingTranscoder()), target, backgroundScope, parallelism = 1)
        val (id) = queue.add(listOf(UploadKit.source()))
        runCurrent()
        queue.cancel(id)
        runCurrent()
        signedIn = "b"
        gated.release()
        assertTrue(queue.retry(id))
        runCurrent()
        assertIs<UploadPhase.Done>(queue.items.value.single().phase)
        assertTrue(seen.size >= 2 && seen.all { it == "a" }, "$seen")
    }

    @Test
    fun aCancelledRunningItemIsRetryableAndRemoveTakesItOut() = runTest {
        answerInOrder()
        val queue = UploadQueue(uploader, target, backgroundScope)
        val (id) = queue.add(listOf(UploadKit.source()))
        runCurrent()
        assertIs<UploadPhase.Uploading>(queue.items.value.single().phase)
        queue.cancel(id)
        runCurrent()
        assertEquals(UploadPhase.Cancelled, queue.items.value.single().phase)
        assertFalse(queue.isSettled)
        queue.remove(id)
        assertTrue(queue.items.value.isEmpty())
        assertFalse(queue.retry(id))
    }

    @Test
    fun overCapacityAndRefusedFilesAreAdmittedAsFailedItems() = runTest {
        answerInOrder()
        gated.release()
        val queue = UploadQueue(CdnUploader(gated, { CallAccount("a") }, CountingTranscoder(size = 30L * 1024 * 1024), dedup = false), target, backgroundScope, max = 1)
        val ids = queue.add(listOf(UploadKit.source(), UploadKit.source(name = "second.jpg")))
        runCurrent()
        val items = queue.items.value
        assertEquals(2, items.size)
        val tooLarge = assertIs<UploadFailure.Refused>(assertIs<UploadPhase.Failed>(items[0].phase).failure)
        assertIs<IntakeRefusal.TooLarge>(tooLarge.refusal)
        val full = assertIs<UploadFailure.Refused>(assertIs<UploadPhase.Failed>(items[1].phase).failure)
        assertEquals(IntakeRefusal.QueueFull(1), full.refusal)
        assertFalse(queue.retry(ids[0]), "a device-side refusal is not retried")
        assertFalse(queue.isSettled)
        assertEquals(0, gated.started)
    }
}
