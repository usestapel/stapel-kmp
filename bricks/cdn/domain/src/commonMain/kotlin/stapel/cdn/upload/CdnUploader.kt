package stapel.cdn.upload

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.cdn.api.CdnApi
import stapel.cdn.api.model.FileExistsResponse
import stapel.cdn.api.model.VariantsStatus
import stapel.cdn.media.CdnMediaUploader
import stapel.cdn.media.maker
import stapel.cdn.media.uploadAudio
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.ImageTranscoder
import stapel.image.KeepReason
import stapel.image.PreparedImage
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.wire.ActiveAccount
import stapel.wire.CallAccount
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia

/**
 * The picture upload flow over [CdnApi], written once:
 *
 * ```
 * prepare (transcoder: orient, downscale, strip) ─ limits ─┬─ refuse (device-side, cdn's codes)
 *                                                          └─ hash ─ check file/exists/ ─┬─ hit  → settle, no bytes sent
 *                                                                                        └─ miss → upload ─ settle
 * ```
 *
 * Each step's result is a checkpoint kept by its [UploadJob]: a retry after a failure or a cancel
 * resumes after the last finished step (a prepared file is not prepared again, a hash is not
 * computed again, a stored file is not sent again). The pre-check and the ladder wait are
 * optimisations: their failure never fails the upload. Also the app's [MediaUploader] (what the
 * profiles brick stores avatars through): `upload` runs the same flow.
 *
 * @param api the stapel-cdn client.
 * @param account who is signed in (`sessionModule()` binds it). An upload belongs to the account that was signed in
 *   when it was made ([job], [upload], an item added to an [UploadQueue]): every step and every retry runs as that
 *   account's or not at all. While another one, or nobody, is signed in it fails without a request, and may be
 *   retried once its account is back. Made while nobody was signed in, it is nobody's and never sent.
 * @param transcoder the picture preparation (`stapel-image-codec`'s `PlatformImageTranscoder`);
 *   [ImageTranscoder.Passthrough] sends pictures as picked.
 * @param imageType the asset type [MediaPurpose.Image] uploads are stored as (null = the deployment's
 *   default; no dedup short-circuit then).
 * @param limits the intake mirror checked on the prepared file.
 * @param policy the downscale policy handed to [transcoder].
 * @param settle how long to wait for the variant ladder.
 * @param dedup whether to ask `file/exists/` before sending bytes.
 */
public class CdnUploader(
    internal val api: CdnApi,
    internal val account: ActiveAccount,
    internal val transcoder: ImageTranscoder = ImageTranscoder.Passthrough,
    private val imageType: String? = null,
    internal val limits: IntakeLimits = IntakeLimits.Images,
    internal val policy: DownscalePolicy = DownscalePolicy.FullHd,
    internal val settle: SettlePolicy = SettlePolicy(),
    internal val dedup: Boolean = true,
) : MediaUploader {
    /** A job for [source] to [target], the signed-in account's from here on; nothing runs until [UploadJob.run]. */
    public fun job(target: UploadTarget, source: ImageSource): UploadJob = UploadJob(this, target, source, account.current(), listener = null)

    /**
     * [MediaUploader]: the whole flow for [file]; [onProgress] gets the bytes sent while uploading, and
     * one closing report of the whole file when the store already held it and nothing was sent.
     * [MediaPurpose.Avatar] → avatar upload, [MediaPurpose.Image] → image upload with `imageType`,
     * [MediaPurpose.image] → image upload with the type it names;
     * [MediaPurpose.Audio] → the audio upload as one POST (a recording is stored as sent: no
     * preparation, no pre-check); any other purpose is refused before anything happens
     * ([IllegalArgumentException]).
     */
    override suspend fun upload(
        purpose: MediaPurpose,
        file: FilePart,
        onProgress: ((sent: Long, total: Long?) -> Unit)?,
    ): StapelResult<StoredMedia, StapelError> {
        if (purpose == MediaPurpose.Audio) {
            val maker = account.maker() ?: return StapelResult.Err(UploadFailure.NoAccount.error)
            return withContext(maker) { uploadAudio(api, file, onProgress) }
        }
        val target = when (purpose) {
            MediaPurpose.Avatar -> UploadTarget.Avatar
            MediaPurpose.Image -> UploadTarget.Image(imageType)
            else -> UploadTarget.Image(
                purpose.assetType ?: throw IllegalArgumentException("stapel-cdn has no upload for purpose '${purpose.value}'"),
            )
        }
        return store(account.maker(), target, file, prepare = true, onProgress)
    }

    /**
     * Stores a picture that is ready as it is (prepared before, perhaps in another run of the app): the bytes are
     * checked against [limits], hashed, looked for in the store and sent as they are, never through the transcoder, and
     * the answer does not wait for the variant ladder. Sending the same bytes again, after a restart too, answers the
     * same reference: stapel-cdn stores by content.
     *
     * @param maker whose picture it is: `ActiveAccount.current()` when the person picked it, or the id stored beside the
     *   bytes. It is sent under a session of that account or not at all ([TransportFailure.Unauthenticated]).
     * @param target where it goes, with its asset type.
     * @param file the prepared bytes.
     * @param onProgress as in [upload].
     */
    public suspend fun uploadPrepared(
        maker: CallAccount,
        target: UploadTarget,
        file: FilePart,
        onProgress: ((sent: Long, total: Long?) -> Unit)? = null,
    ): StapelResult<StoredMedia, StapelError> = store(maker, target, file, prepare = false, onProgress)

    private suspend fun store(
        maker: CallAccount?,
        target: UploadTarget,
        file: FilePart,
        prepare: Boolean,
        onProgress: ((sent: Long, total: Long?) -> Unit)?,
    ): StapelResult<StoredMedia, StapelError> {
        var reported = false
        // This seam hands back a reference, which exists as soon as the bytes are stored: it does not wait for the ladder.
        val job = UploadJob(
            this, target, ImageSource(file.fileName, file.contentType, file.size, file.open), maker,
            listener = { phase ->
                if (phase is UploadPhase.Uploading) {
                    reported = true
                    onProgress?.invoke(phase.sent, phase.total)
                }
            },
            waitForLadder = false,
            transcode = prepare,
        )
        return when (val end = job.run()) {
            is UploadPhase.Done -> {
                // Bytes the store already holds are never sent: the caller's progress still ends, once, at the whole file.
                if (!reported) file.size?.let { onProgress?.invoke(it, it) }
                StapelResult.Ok(end.result.stored)
            }
            is UploadPhase.Failed -> StapelResult.Err(end.failure.error)
            else -> error("an upload run ended in $end")
        }
    }
}

/**
 * One picture's upload, with its checkpoints. [run] drives it to a terminal phase; running it again
 * after [UploadPhase.Failed] or [UploadPhase.Cancelled] resumes from the last finished step. One run
 * at a time; cancel by cancelling the coroutine that runs it. It is the account's that was signed in when it was
 * made, whatever account the coroutine that runs it names.
 *
 * @property target where it goes.
 * @property source the picked file.
 */
public class UploadJob internal constructor(
    private val uploader: CdnUploader,
    public val target: UploadTarget,
    public val source: ImageSource,
    private val maker: CallAccount?,
    private val waitForLadder: Boolean = true,
    private val transcode: Boolean = true,
    private val listener: ((UploadPhase) -> Unit)?,
) {
    private val state = MutableStateFlow<UploadPhase>(UploadPhase.Queued)
    private val running = Mutex()

    private var prepared: PreparedImage? = null
    private var hash: String? = null
    private var checked = false
    private var dedupSkipped: DedupSkip? = null
    private var stored: Stored? = null

    private class Stored(val prefix: String, val fileHash: String, val ready: Boolean, val deduped: Boolean)

    /** The current phase. */
    public val phase: StateFlow<UploadPhase> = state.asStateFlow()

    /** Whether [run] may be called again with a chance of a different outcome. */
    public val canRetry: Boolean
        get() = when (val p = state.value) {
            is UploadPhase.Failed -> p.failure.retryable
            UploadPhase.Cancelled -> true
            else -> false
        }

    private fun enter(next: UploadPhase): UploadPhase {
        state.value = next
        listener?.invoke(next)
        return next
    }

    /** Puts a stopped job back to waiting (a queue retry). */
    internal fun requeue() {
        if (state.value is UploadPhase.Failed || state.value == UploadPhase.Cancelled) enter(UploadPhase.Queued)
    }

    /** Marks a job that was cancelled while waiting for a slot. */
    internal fun cancelledBeforeStart() {
        if (state.value == UploadPhase.Queued) enter(UploadPhase.Cancelled)
    }

    /** Drives the job to [UploadPhase.Done], [UploadPhase.Failed] or [UploadPhase.Cancelled] (then rethrows the cancellation). */
    public suspend fun run(): UploadPhase = running.withLock {
        val now = state.value
        if (now is UploadPhase.Done) return@withLock now
        if (maker == null) return@withLock enter(UploadPhase.Failed(UploadFailure.NoAccount))
        try {
            withContext(maker) { steps() }
        } catch (e: CancellationException) {
            enter(UploadPhase.Cancelled)
            throw e
        }
    }

    private suspend fun steps(): UploadPhase {
        if (source.size == 0L) return enter(UploadPhase.Failed(UploadFailure.Refused(IntakeRefusal.Empty)))
        val file = prepared ?: when (val p = prepare()) {
            is Step.Ok -> p.value.also { prepared = it }
            is Step.Fail -> return enter(UploadPhase.Failed(p.failure))
        }
        uploader.limits.check(file.fileName, file.size)?.let { return enter(UploadPhase.Failed(UploadFailure.Refused(it))) }

        if (!checked) {
            val assetType = target.assetType
            when {
                !uploader.dedup -> dedupSkipped = DedupSkip.Disabled
                assetType == null -> dedupSkipped = DedupSkip.UnknownAssetType
                else -> {
                    var h = hash
                    if (h == null) {
                        enter(UploadPhase.Hashing)
                        h = when (val r = hashOf(file)) {
                            is Step.Ok -> r.value
                            is Step.Fail -> return enter(UploadPhase.Failed(r.failure))
                        }
                        hash = h
                    }
                    enter(UploadPhase.Checking)
                    when (val r = uploader.api.checkFileExistsGet(h)) {
                        is StapelResult.Ok -> hitOf(r.value, assetType)?.let { stored = Stored(it.prefix, h, it.ready, deduped = true) }
                        is StapelResult.Err -> dedupSkipped = if (r.error.status == UNAUTHORIZED) DedupSkip.Unauthorized else DedupSkip.CheckFailed
                    }
                }
            }
            checked = true
        }

        val row = stored ?: when (val r = send(file)) {
            is StapelResult.Ok -> r.value.also { stored = it }
            is StapelResult.Err -> return enter(UploadPhase.Failed(UploadFailure.Rejected(r.error)))
        }
        val ladder = settle(row)
        return enter(
            UploadPhase.Done(
                UploadedMedia(
                    stored = StoredMedia(row.prefix, CdnMediaUploader.SOURCE),
                    deduped = row.deduped,
                    dedupSkipped = dedupSkipped,
                    ladder = ladder,
                    prepared = file.outcome,
                    fileHash = row.fileHash,
                ),
            ),
        )
    }

    private suspend fun prepare(): Step<PreparedImage> {
        if (!transcode) return Step.Ok(PreparedImage.kept(source, KeepReason.NoTranscoder))
        enter(UploadPhase.Preparing)
        return try {
            Step.Ok(uploader.transcoder.prepare(source, uploader.policy))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is IOException) {
                Step.Fail(UploadFailure.Unreadable(e.message ?: e::class.simpleName ?: "I/O error"))
            } else {
                // A codec that breaks on a picture never costs the upload: the server, which decodes more, decides.
                Step.Ok(PreparedImage.kept(source, KeepReason.Undecodable(e.message ?: e::class.simpleName ?: "codec failure")))
            }
        }
    }

    private fun hashOf(file: PreparedImage): Step<String> = try {
        Step.Ok(Sha256.hex(file.open()))
    } catch (e: IOException) {
        Step.Fail(UploadFailure.Unreadable(e.message ?: "I/O error"))
    }

    private suspend fun send(file: PreparedImage): StapelResult<Stored, StapelError> {
        enter(UploadPhase.Uploading(0, file.size))
        val part = FilePart(file.fileName, file.contentType, file.size, file.open)
        val progress: (Long, Long?) -> Unit = { sent, total -> enter(UploadPhase.Uploading(sent, total)) }
        val api = uploader.api
        val answer = when (val t = target) {
            UploadTarget.Avatar -> api.uploadAvatar(part, progress)
            is UploadTarget.Image -> api.uploadImage(part, t.assetType, progress)
            is UploadTarget.TypedImage -> api.uploadTypedImage(t.assetType, part, progress)
        }
        return when (answer) {
            is StapelResult.Ok -> {
                val image = answer.value.image
                StapelResult.Ok(Stored(image.prefix, image.fileHash, image.variantsStatus == VariantsStatus.Ready, deduped = false))
            }
            is StapelResult.Err -> answer
        }
    }

    private suspend fun settle(row: Stored): Ladder {
        if (row.ready) return Ladder.Ready
        val policy = if (waitForLadder) uploader.settle else SettlePolicy(attempts = 0)
        if (policy.attempts == 0) return Ladder.Pending
        enter(UploadPhase.Settling)
        repeat(policy.attempts) {
            delay(policy.interval)
            when (val r = uploader.api.checkFileExistsGet(row.fileHash)) {
                is StapelResult.Ok -> {
                    val file = r.value.file as? JsonObject
                    if (r.value.exists && file != null && file.text("prefix") == row.prefix && file.text("variants_status") == READY) {
                        return Ladder.Ready
                    }
                }
                // The ladder is an enhancement of a row that exists: a failed poll ends the wait, never the upload.
                is StapelResult.Err -> return Ladder.Pending
            }
        }
        return Ladder.Pending
    }

    private class Hit(val prefix: String, val ready: Boolean)

    private sealed interface Step<out T> {
        class Ok<T>(val value: T) : Step<T>

        class Fail(val failure: UploadFailure) : Step<Nothing>
    }

    /**
     * A hit only when the bytes are stored as an image of the same asset type: the same bytes stored
     * as a document, a video or another asset type are not the row this upload would produce.
     */
    private fun hitOf(answer: FileExistsResponse, assetType: String): Hit? {
        if (!answer.exists || answer.type != "image") return null
        val file = answer.file as? JsonObject ?: return null
        if (file.text("type") != assetType) return null
        val prefix = file.text("prefix") ?: return null
        return Hit(prefix, file.text("variants_status") == READY)
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private companion object {
        const val UNAUTHORIZED = 401
        const val READY = "ready"
    }
}
