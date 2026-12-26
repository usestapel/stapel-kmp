package stapel.cdn.upload

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import stapel.cdn.api.CdnApiClient
import stapel.cdn.api.model.VariantsStatus
import stapel.image.ImageTranscoder
import stapel.image.KeepReason
import stapel.image.PrepareOutcome
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.wire.CallAccount
import stapel.wire.FormPart
import stapel.wire.MediaPurpose
import stapel.wire.StoredMedia
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class UploadFlowTest {
    private val wire = FakeApiTransport()
    private val api = CdnApiClient(wire)
    private val product = UploadTarget.Image("product")

    private fun calls(id: String) = wire.calls.count { it.first == id }

    private fun uploader(
        transcoder: ImageTranscoder = CountingTranscoder(),
        settle: SettlePolicy = SettlePolicy(),
        limits: IntakeLimits = IntakeLimits.Images,
        api: stapel.cdn.api.CdnApi = this.api,
    ) = CdnUploader(api, { CallAccount("a") }, transcoder, imageType = "product", limits = limits, settle = settle)

    @Test
    fun thePhasesRunInOrderAndThePreparedFileIsWhatIsHashedAndSent() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded()) }
        val transcoder = CountingTranscoder("prepared".encodeToByteArray())
        val seen = mutableListOf<UploadPhase>()
        val job = UploadJob(uploader(transcoder), product, UploadKit.source(), CallAccount("a"), listener = { seen.add(it) })
        val end = assertIs<UploadPhase.Done>(job.run())
        assertEquals(
            listOf(UploadPhase.Preparing, UploadPhase.Hashing, UploadPhase.Checking, UploadPhase.Uploading(0, 8)),
            seen.dropLast(1),
        )
        assertEquals(StoredMedia("product/${UploadKit.HASH}", "cdn"), end.result.stored)
        assertEquals(Ladder.Ready, end.result.ladder)
        assertFalse(end.result.deduped)
        assertNull(end.result.dedupSkipped)
        // sha256("prepared") — the bytes after preparation, not the picked file's.
        val check = wire.calls.first { it.first == "check_file_exists_get" }.second
        assertEquals(Sha256.hex(kotlinx.io.Buffer().apply { write("prepared".encodeToByteArray()) }), check.query.single().second)
        val part = assertIs<FormPart.File>(wire.calls.single { it.first == "upload_image" }.second.parts.single { it.name == "file" })
        assertEquals("IMG_0001.jpg", part.file.fileName)
        assertEquals("image/jpeg", part.file.contentType)
    }

    @Test
    fun aDedupHitSendsNoBytes() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.found("product")) }
        val end = assertIs<UploadPhase.Done>(uploader().job(product, UploadKit.source()).run())
        assertTrue(end.result.deduped)
        assertEquals("product/${UploadKit.HASH}", end.result.stored.ref)
        assertEquals(0, calls("upload_image"), "a hit never uploads")
    }

    @Test
    fun theSameBytesStoredAsAnotherAssetTypeOrKindAreNotAHit() = runTest {
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded()) }
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.found("avatar")) }
        assertFalse(assertIs<UploadPhase.Done>(uploader().job(product, UploadKit.source()).run()).result.deduped)
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.found("product", kind = "file")) }
        assertFalse(assertIs<UploadPhase.Done>(uploader().job(product, UploadKit.source()).run()).result.deduped)
        assertEquals(2, calls("upload_image"))
    }

    @Test
    fun aFailedPreCheckNeverStopsTheUpload() = runTest {
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded()) }
        wire.on("check_file_exists_get") { FakeAnswer.Refusal(ErrorEnvelope(ErrorCode("error.401.not_authenticated"), 401)) }
        assertEquals(DedupSkip.Unauthorized, assertIs<UploadPhase.Done>(uploader().job(product, UploadKit.source()).run()).result.dedupSkipped)
        wire.on("check_file_exists_get") { FakeAnswer.Failure(TransportFailure.Offline()) }
        assertEquals(DedupSkip.CheckFailed, assertIs<UploadPhase.Done>(uploader().job(product, UploadKit.source()).run()).result.dedupSkipped)
    }

    @Test
    fun withoutAKnownAssetTypeThereIsNoPreCheck() = runTest {
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded()) }
        val end = assertIs<UploadPhase.Done>(uploader().job(UploadTarget.Image(null), UploadKit.source()).run())
        assertEquals(DedupSkip.UnknownAssetType, end.result.dedupSkipped)
        assertEquals(0, calls("check_file_exists_get"))
    }

    @Test
    fun limitsApplyToThePreparedFileNotToThePick() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded()) }
        // A 30 MB pick that prepares to 8 bytes goes.
        assertIs<UploadPhase.Done>(uploader().job(product, UploadKit.source(size = 30L * 1024 * 1024)).run())
        // A prepared file over the ceiling is refused on the device: nothing is sent, nothing to retry.
        val sent = wire.calls.size
        val big = uploader(CountingTranscoder(size = 25L * 1024 * 1024)).job(product, UploadKit.source())
        val failed = assertIs<UploadPhase.Failed>(big.run())
        val refusal = assertIs<IntakeRefusal.TooLarge>(assertIs<UploadFailure.Refused>(failed.failure).refusal)
        assertEquals(413, refusal.status)
        assertEquals("error.413.file_too_large", refusal.code.value)
        assertFalse(big.canRetry)
        assertEquals(sent, wire.calls.size)
        // An unmeasured size is never refused.
        assertIs<UploadPhase.Done>(uploader(CountingTranscoder(size = null)).job(product, UploadKit.source(size = null)).run())
        // A name outside the allowlist is refused with the server's code.
        val pdf = uploader(ImageTranscoder.Passthrough).job(product, UploadKit.source(name = "invoice.pdf")).run()
        assertEquals("error.400.invalid_format", ((pdf as UploadPhase.Failed).failure.error).code.value)
        // An empty pick.
        assertIs<UploadFailure.Refused>(assertIs<UploadPhase.Failed>(uploader().job(product, UploadKit.source(size = 0)).run()).failure)
    }

    @Test
    fun aRetryResumesAfterTheLastFinishedStep() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        var attempt = 0
        wire.on("upload_image") { if (attempt++ == 0) FakeAnswer.Failure(TransportFailure.Offline()) else FakeAnswer.Value(UploadKit.uploaded()) }
        val transcoder = CountingTranscoder()
        val job = uploader(transcoder).job(product, UploadKit.source())
        val failed = assertIs<UploadPhase.Failed>(job.run())
        assertTrue(failed.failure.retryable, "offline is worth a retry")
        assertTrue(job.canRetry)
        assertIs<UploadPhase.Done>(job.run())
        assertEquals(1, transcoder.prepares, "a prepared file is not prepared again")
        assertEquals(1, transcoder.opens, "a finished hash is not computed again (the fake transport never opens the file)")
        assertEquals(1, calls("check_file_exists_get"), "a finished check is not asked again")
        assertEquals(2, calls("upload_image"))
    }

    @Test
    fun aServerRefusalOfTheFileIsNotRetryable() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        wire.on("upload_image") { FakeAnswer.Refusal(ErrorEnvelope(ErrorCode("error.400.invalid_format"), 400)) }
        val failed = assertIs<UploadPhase.Failed>(uploader().job(product, UploadKit.source()).run())
        assertIs<UploadFailure.Rejected>(failed.failure)
        assertFalse(failed.failure.retryable)
    }

    @Test
    fun aCancelDuringTheUploadKeepsTheCheckpointsForTheRetry() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded()) }
        val gated = GatedApi(api)
        val transcoder = CountingTranscoder()
        val job = uploader(transcoder, api = gated).job(product, UploadKit.source())
        val runner = launch { job.run() }
        runCurrent()
        assertIs<UploadPhase.Uploading>(job.phase.value)
        runner.cancel()
        runCurrent()
        assertEquals(UploadPhase.Cancelled, job.phase.value)
        assertTrue(job.canRetry)
        gated.release()
        assertIs<UploadPhase.Done>(job.run())
        assertEquals(1, transcoder.prepares)
        assertEquals(1, transcoder.opens)
        assertEquals(1, calls("check_file_exists_get"))
        assertEquals(2, gated.started, "the cancelled send is sent again, nothing before it")
    }

    @Test
    fun aCancelDuringTheCheckDoesNotHashAgain() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded()) }
        val gated = GatedApi(api, holdChecks = true)
        val transcoder = CountingTranscoder()
        val job = uploader(transcoder, api = gated).job(product, UploadKit.source())
        val runner = launch { job.run() }
        runCurrent()
        assertEquals(UploadPhase.Checking, job.phase.value)
        runner.cancel()
        runCurrent()
        assertEquals(UploadPhase.Cancelled, job.phase.value)
        gated.release()
        assertIs<UploadPhase.Done>(job.run())
        assertEquals(1, transcoder.opens, "the hash is a checkpoint: the prepared file is read once")
        assertEquals(2, gated.checks, "the unanswered check is asked again")
    }

    @Test
    fun aCancelWhileWaitingForTheLadderNeverSendsTheBytesAgain() = runTest {
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded(status = VariantsStatus.Pending)) }
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        val job = uploader().job(product, UploadKit.source())
        val runner = launch { job.run() }
        runCurrent()
        assertEquals(UploadPhase.Settling, job.phase.value)
        runner.cancel()
        runCurrent()
        assertEquals(UploadPhase.Cancelled, job.phase.value)
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.found("product")) }
        val end = assertIs<UploadPhase.Done>(job.run())
        assertEquals(Ladder.Ready, end.result.ladder)
        assertEquals(1, calls("upload_image"))
    }

    @Test
    fun theLadderWaitIsBoundedAndItsEndIsNotAFailure() = runTest {
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded(status = VariantsStatus.Pending)) }
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.found("product", status = "pending")) }
        val job = uploader(settle = SettlePolicy(attempts = 3, interval = 500.milliseconds)).job(UploadTarget.Image(null), UploadKit.source())
        val end = assertIs<UploadPhase.Done>(job.run())
        assertEquals(Ladder.Pending, end.result.ladder)
        assertEquals(3, calls("check_file_exists_get"), "three polls, then stop")
        assertEquals(1500, currentTime)
    }

    @Test
    fun theLadderReadyOnALaterPollIsReportedReady() = runTest {
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded(status = VariantsStatus.Pending)) }
        var polls = 0
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.found("product", status = if (++polls < 2) "pending" else "ready")) }
        val end = assertIs<UploadPhase.Done>(uploader().job(UploadTarget.Image(null), UploadKit.source()).run())
        assertEquals(Ladder.Ready, end.result.ladder)
        assertEquals(2, polls)
    }

    @Test
    fun aFailedPollEndsTheWaitButNotTheUpload() = runTest {
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded(status = VariantsStatus.Pending)) }
        wire.on("check_file_exists_get") { FakeAnswer.Failure(TransportFailure.Offline()) }
        val end = assertIs<UploadPhase.Done>(uploader().job(UploadTarget.Image(null), UploadKit.source()).run())
        assertEquals(Ladder.Pending, end.result.ladder)
        assertEquals(1, calls("check_file_exists_get"))
    }

    @Test
    fun aCodecThatBreaksNeverCostsTheUploadButAnUnreadablePickIsRetryable() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded()) }
        val broken = uploader(CountingTranscoder(failure = IllegalStateException("encoder"))).job(product, UploadKit.source(name = "a.heic"))
        val done = assertIs<UploadPhase.Done>(broken.run())
        assertIs<KeepReason.Undecodable>(assertIs<PrepareOutcome.Kept>(done.result.prepared).reason)
        val unreadable = uploader(CountingTranscoder(failure = IOException("revoked"))).job(product, UploadKit.source())
        val failed = assertIs<UploadPhase.Failed>(unreadable.run())
        assertIs<UploadFailure.Unreadable>(failed.failure)
        assertIs<stapel.wire.MediaSourceUnreadable>(failed.failure.error)
        assertTrue(unreadable.canRetry)
    }

    @Test
    fun asTheMediaUploaderItDoesNotWaitForTheLadder() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        wire.on("upload_avatar") { FakeAnswer.Value(UploadKit.uploaded(assetType = "avatar", status = VariantsStatus.Pending)) }
        val file = stapel.wire.FilePart("me.jpg", "image/jpeg", 16) { kotlinx.io.Buffer().apply { write(ByteArray(16)) } }
        val r = uploader().upload(MediaPurpose.Avatar, file, null)
        assertEquals(StapelResult.Ok(StoredMedia("avatar/${UploadKit.HASH}", "cdn")), r)
        assertEquals(1, calls("check_file_exists_get"), "the pre-check only: a pending ladder is not polled through this seam")
    }

    @Test
    fun asTheMediaUploaderADedupHitStillClosesTheCallersProgress() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.found("avatar")) }
        val progress = mutableListOf<Pair<Long, Long?>>()
        val file = stapel.wire.FilePart("me.jpg", "image/jpeg", 16) { kotlinx.io.Buffer().apply { write(ByteArray(16)) } }
        uploader().upload(MediaPurpose.Avatar, file) { sent, total -> progress += sent to total }
        assertEquals(0, calls("upload_avatar"), "the hit sent nothing")
        assertEquals(listOf<Pair<Long, Long?>>(16L to 16L), progress, "one closing report of the whole file")
    }

    @Test
    fun asTheMediaUploaderItRunsTheFlowAndForwardsProgress() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        wire.on("upload_avatar") { call ->
            call.onProgress?.invoke(4, 8)
            FakeAnswer.Value(UploadKit.uploaded(assetType = "avatar"))
        }
        val progress = mutableListOf<Pair<Long, Long?>>()
        val file = stapel.wire.FilePart("me.jpg", "image/jpeg", 16) { kotlinx.io.Buffer().apply { write(ByteArray(16)) } }
        val r = uploader().upload(MediaPurpose.Avatar, file) { sent, total -> progress += sent to total }
        assertEquals(StapelResult.Ok(StoredMedia("avatar/${UploadKit.HASH}", "cdn")), r)
        assertEquals(listOf<Pair<Long, Long?>>(0L to 8L, 4L to 8L), progress)
        val empty = stapel.wire.FilePart("e.jpg", "image/jpeg", 0) { kotlinx.io.Buffer() }
        val refused = uploader().upload(MediaPurpose.Avatar, empty, null)
        assertSame(IntakeRefusal.Empty, (refused as StapelResult.Err).error)
        assertFailsWith<IllegalArgumentException> { uploader().upload(MediaPurpose("banner"), file, null) }
    }

    @Test
    fun asTheMediaUploaderAudioIsOnePostWithNoPreparationOrPreCheck() = runTest {
        wire.on("upload_audio") { call ->
            call.onProgress?.invoke(2, 3)
            FakeAnswer.Value(audioUploaded())
        }
        val progress = mutableListOf<Pair<Long, Long?>>()
        val voice = stapel.wire.FilePart("voice.m4a", "audio/mp4", 3) { kotlinx.io.Buffer().apply { write(ByteArray(3)) } }
        val r = uploader().upload(MediaPurpose.Audio, voice) { sent, total -> progress += sent to total }
        assertEquals(StapelResult.Ok(StoredMedia("audio/${UploadKit.HASH}", "cdn")), r)
        assertEquals(listOf("upload_audio"), wire.calls.map { it.first }, "no file/exists pre-check, no image upload")
        assertSame(voice, assertIs<FormPart.File>(wire.calls.single().second.parts.single()).file, "the recording is sent as recorded")
        assertEquals(listOf<Pair<Long, Long?>>(2L to 3L), progress)
    }

    private fun audioUploaded(): Any {
        val example = stapel.cdn.api.CdnContractExamples.all.single { it.operationId == "upload_audio" && it.label == "response 201 AudioUploaded" }
        @Suppress("UNCHECKED_CAST")
        val serializer = example.serializer as kotlinx.serialization.KSerializer<Any>
        return stapel.wire.WireJson.decodeFromString(serializer, example.json)
    }

    @Test
    fun anAdvancedClockIsNeverNeededWhenTheLadderIsReady() = runTest {
        wire.on("check_file_exists_get") { FakeAnswer.Value(UploadKit.notFound) }
        wire.on("upload_image") { FakeAnswer.Value(UploadKit.uploaded()) }
        uploader().job(product, UploadKit.source()).run()
        advanceUntilIdle()
        assertEquals(0, currentTime)
    }
}
