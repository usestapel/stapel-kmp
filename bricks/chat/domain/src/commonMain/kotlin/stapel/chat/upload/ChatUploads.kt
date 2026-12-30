package stapel.chat.upload

import stapel.wire.MediaSourceUnreadable
import stapel.result.transportFailureOrNull
import stapel.result.TransportFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.image.ImageSource
import stapel.image.edit.ImageEdit
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.wire.ActiveAccount
import stapel.wire.CallAccount
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader

/**
 * A picture the person picked for the composer.
 *
 * @property source the file to upload.
 * @property picture what to draw until the server's picture exists.
 * @property edited set when [source] is an edited export: the pristine pick and the edit applied to it.
 *   Re-opening the editor starts from [PictureEdit.original] with [PictureEdit.edit], never from
 *   [source] (which is flattened).
 */
public class PictureToSend(
    public val source: ImageSource,
    public val picture: LocalPicture = LocalPicture(),
    public val edited: PictureEdit? = null,
) {
    /** The pristine pick: [PictureEdit.original] of an edited picture, else this picture. */
    public val pristine: PictureToSend get() = edited?.original ?: this

    /** Debug form. */
    override fun toString(): String = if (edited == null) "PictureToSend($source)" else "PictureToSend($source, edited from ${edited.original.source})"
}

/**
 * How an edited picture was made: [original] (the pristine pick, never itself edited) with [edit].
 *
 * @property original the picked file as it was picked.
 * @property edit the edit (stapel-image's shared format); never empty.
 */
public class PictureEdit(public val original: PictureToSend, public val edit: ImageEdit) {
    init {
        require(original.edited == null) { "PictureEdit: the original must be the pristine pick, not an edited picture" }
    }

    /** Debug form. */
    override fun toString(): String = "PictureEdit(${original.source}, $edit)"
}

/**
 * What a picked picture looks like on this device, before the server has it.
 *
 * @property preview a source the app's image loader draws (a `file://` / `content://` URI), or null.
 * @property width pixel width as seen, when known.
 * @property height pixel height as seen, when known.
 */
public data class LocalPicture(val preview: String? = null, val width: Int? = null, val height: Int? = null) {
    /** width / height when both are known, else null. */
    val aspect: Double? get() = if (width != null && height != null && width > 0 && height > 0) width.toDouble() / height else null
}

/** Where one staged picture stands. */
public sealed interface StagePhase {
    /** Waiting for a slot, being prepared (downscaled, stripped) or checked against the store. */
    public data object Preparing : StagePhase

    /**
     * Sending the bytes.
     *
     * @property sent bytes sent so far.
     * @property total the body length, when known.
     */
    public data class Uploading(val sent: Long, val total: Long?) : StagePhase {
        /** sent / total, or null while the total is unknown. */
        val fraction: Float? get() = total?.takeIf { it > 0 }?.let { (sent.toFloat() / it).coerceIn(0f, 1f) }
    }

    /**
     * Stored: ready to be sent.
     *
     * @property key the stored reference (the attachment's `key`).
     * @property type the attachment type the send names (`image`, `gif`).
     */
    public data class Done(val key: String, val type: String) : StagePhase

    /**
     * The upload failed.
     *
     * @property error why (a refused file is a 4xx; no answer is a transport failure).
     * @property retryable whether trying again may succeed.
     */
    public data class Failed(val error: StapelError, val retryable: Boolean) : StagePhase
}

/**
 * One picture staged above the composer.
 *
 * @property id its id within the queue.
 * @property fileName the picked name.
 * @property picture what to draw.
 * @property phase where its upload stands.
 * @property picked the picture being uploaded, with its pristine original when it is an edit; null when
 *   the queue does not keep it (then the picture cannot be re-edited).
 */
public data class StagedPicture(
    val id: Long,
    val fileName: String,
    val picture: LocalPicture,
    val phase: StagePhase,
    val picked: PictureToSend? = null,
) {
    /** The attachment a send carries for it (`{key, type}` of the pinned send contract), or null until done. */
    public val attachment: JsonObject?
        get() = (phase as? StagePhase.Done)?.let { JsonObject(mapOf("key" to JsonPrimitive(it.key), "type" to JsonPrimitive(it.type))) }
}

/**
 * The composer's upload queue: the seam between the chat and whatever stores files. The chat never
 * depends on the media brick; an app either lets [chatModule][stapel.chat.di.chatModule] build a
 * [MediaUploaderQueue] over the bound [MediaUploader] (stapel-cdn's `CdnUploader`: prepare, dedup,
 * upload, settle) or binds its own [ChatUploadsFactory] (an adapter over stapel-cdn's `UploadQueue`,
 * which also resumes a retry from its last finished step).
 */
public interface ChatUploads {
    /** The staged pictures in display order (the order a send carries them in). */
    public val items: StateFlow<List<StagedPicture>>

    /** Stages [pictures] at the end and starts their uploads. */
    public fun add(pictures: List<PictureToSend>)

    /** Uploads a failed picture again; nothing when it is not failed or not retryable. */
    public fun retry(id: Long)

    /** Stops a picture's upload and takes it out. */
    public fun remove(id: Long)

    /**
     * Puts [picture] in place of staged picture [id] (its pixels changed: an edit) and uploads it from
     * the start; nothing when [id] is not staged. The default removes [id] and stages [picture] at the
     * end; [MediaUploaderQueue] keeps the place and the id.
     */
    public fun replace(id: Long, picture: PictureToSend) {
        if (items.value.none { it.id == id }) return
        remove(id)
        add(listOf(picture))
    }

    /** Empties the queue (after a send); running uploads are stopped. */
    public fun clear()
}

/** Builds the upload queue of a composer. */
public fun interface ChatUploadsFactory {
    /**
     * A fresh queue whose uploads run in [scope]. The scope ends with the presenter, or, when a message was sent while its
     * pictures were still uploading, once those uploads are over: the queue outlives the screen until then.
     */
    public fun create(scope: CoroutineScope): ChatUploads

    /** Factories. */
    public companion object {
        /**
         * The library's own queue, what [chatModule][stapel.chat.di.chatModule] uses when no factory is bound: a
         * [MediaUploaderQueue] over [uploader] whose pictures belong to the [account] signed in when they are picked.
         */
        public fun over(
            uploader: MediaUploader,
            account: ActiveAccount,
            purpose: MediaPurpose = MediaPurpose.Image,
            parallelism: Int = 3,
        ): ChatUploadsFactory = ChatUploadsFactory { scope -> MediaUploaderQueue(uploader, scope, account, purpose, parallelism) }
    }
}

/** True when every staged picture is stored (the send gate): nothing preparing, uploading or failed. */
public val List<StagedPicture>.isSettled: Boolean get() = all { it.phase is StagePhase.Done }

/** The attachment type of a picture of [contentType]: `gif` for a GIF, else `image`. */
public fun pictureAttachmentType(contentType: String?): String = if (contentType?.lowercase() == "image/gif") "gif" else "image"

/**
 * A [ChatUploads] over [MediaUploader]: each picture is one [MediaUploader.upload] call for [purpose],
 * at most [parallelism] at once, progress forwarded. A retry runs the call again (the media service's
 * own dedup makes bytes it already holds cost nothing).
 *
 * A picture belongs to the [account] signed in when it was added: its upload, a retry or a [replace] included, runs
 * as that account's. While another one, or nobody, is signed in it fails without sending anything and may be retried
 * once its account is back; added while nobody was signed in, it is nobody's and is never sent. The queue lives in
 * memory, with its screen.
 *
 * After an error of the app's own ([TransportFailure.Unexpected]) only the person's [retry] sends it again. Twice the
 * same bytes are one file: the media service stores by content.
 */
public class MediaUploaderQueue(
    private val uploader: MediaUploader,
    private val scope: CoroutineScope,
    private val account: ActiveAccount,
    private val purpose: MediaPurpose = MediaPurpose.Image,
    parallelism: Int = 3,
) : ChatUploads {
    init {
        require(parallelism > 0) { "MediaUploaderQueue: parallelism must be positive" }
    }

    private val slots = Semaphore(parallelism)
    private val sources = mutableMapOf<Long, PictureToSend>()
    private val makers = mutableMapOf<Long, CallAccount?>()
    private val runners = mutableMapOf<Long, Job>()
    private val state = MutableStateFlow<List<StagedPicture>>(emptyList())
    private var nextId = 0L

    override val items: StateFlow<List<StagedPicture>> = state.asStateFlow()

    override fun add(pictures: List<PictureToSend>) {
        for (picture in pictures) {
            val id = nextId++
            sources[id] = picture
            makers[id] = account.current()
            state.update { it + StagedPicture(id, picture.source.fileName, picture.picture, StagePhase.Preparing, picture) }
            start(id, picture)
        }
    }

    override fun replace(id: Long, picture: PictureToSend) {
        if (id !in sources) return
        runners.remove(id)?.cancel()
        sources[id] = picture
        state.update { list ->
            list.map { if (it.id == id) StagedPicture(id, picture.source.fileName, picture.picture, StagePhase.Preparing, picture) else it }
        }
        start(id, picture)
    }

    override fun retry(id: Long) {
        val picture = sources[id] ?: return
        val phase = state.value.firstOrNull { it.id == id }?.phase as? StagePhase.Failed ?: return
        if (!phase.retryable || runners[id]?.isActive == true) return
        publish(id, StagePhase.Preparing)
        start(id, picture)
    }

    override fun remove(id: Long) {
        sources.remove(id)
        makers.remove(id)
        runners.remove(id)?.cancel()
        state.update { list -> list.filterNot { it.id == id } }
    }

    override fun clear() {
        runners.values.forEach { it.cancel() }
        runners.clear()
        sources.clear()
        makers.clear()
        state.value = emptyList()
    }

    private fun start(id: Long, picture: PictureToSend) {
        val maker = makers[id]
        if (maker == null) {
            publish(id, StagePhase.Failed(TransportFailure.Unauthenticated(null), retryable = false))
            return
        }
        runners[id] = scope.launch(maker) {
            slots.withPermit {
                val source = picture.source
                val file = FilePart(source.fileName, source.contentType, source.size, source.open)
                // A replaced picture's late progress never lands on its successor.
                fun report(phase: StagePhase) {
                    if (sources[id] === picture) publish(id, phase)
                }
                val result = uploader.upload(purpose, file) { sent, total -> report(StagePhase.Uploading(sent, total)) }
                when (result) {
                    is StapelResult.Ok -> report(StagePhase.Done(result.value.ref, pictureAttachmentType(source.contentType)))
                    is StapelResult.Err -> report(StagePhase.Failed(result.error, retryable(result.error)))
                }
            }
        }
    }

    private fun publish(id: Long, phase: StagePhase) {
        state.update { list -> list.map { if (it.id == id) it.copy(phase = phase) else it } }
    }
}

/**
 * Whether the person may ask for the upload again: no answer, a server failure or a rate limit may pass, the account it
 * belongs to may be back, and an error of the app's own is theirs to try again, as in the outbox. Any other refusal and
 * an unreadable file stay.
 */
internal fun retryable(error: StapelError): Boolean {
    if (error is MediaSourceUnreadable) return false
    if (error.transportFailureOrNull() is TransportFailure.Unauthenticated) return true
    val status = error.status ?: return true
    return status >= 500 || status == 429 || status == 408
}
