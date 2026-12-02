package stapel.chat.upload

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
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader

/**
 * A picture the person picked for the composer.
 *
 * @property source the picked file.
 * @property picture what to draw until the server's picture exists.
 */
public class PictureToSend(public val source: ImageSource, public val picture: LocalPicture = LocalPicture()) {
    /** Debug form. */
    override fun toString(): String = "PictureToSend($source)"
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
 */
public data class StagedPicture(val id: Long, val fileName: String, val picture: LocalPicture, val phase: StagePhase) {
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

    /** Empties the queue (after a send); running uploads are stopped. */
    public fun clear()
}

/** Builds a [ChatUploads] living in a presenter's scope (cancelled with it). */
public fun interface ChatUploadsFactory {
    /** A fresh queue. */
    public fun create(scope: CoroutineScope): ChatUploads
}

/** True when every staged picture is stored (the send gate): nothing preparing, uploading or failed. */
public val List<StagedPicture>.isSettled: Boolean get() = all { it.phase is StagePhase.Done }

/** The attachment type of a picture of [contentType]: `gif` for a GIF, else `image`. */
public fun pictureAttachmentType(contentType: String?): String = if (contentType?.lowercase() == "image/gif") "gif" else "image"

/**
 * A [ChatUploads] over [MediaUploader]: each picture is one [MediaUploader.upload] call for [purpose],
 * at most [parallelism] at once, progress forwarded. A retry runs the call again (the media service's
 * own dedup makes bytes it already holds cost nothing).
 */
public class MediaUploaderQueue(
    private val uploader: MediaUploader,
    private val scope: CoroutineScope,
    private val purpose: MediaPurpose = MediaPurpose.Image,
    parallelism: Int = 3,
) : ChatUploads {
    init {
        require(parallelism > 0) { "MediaUploaderQueue: parallelism must be positive" }
    }

    private val slots = Semaphore(parallelism)
    private val sources = mutableMapOf<Long, PictureToSend>()
    private val runners = mutableMapOf<Long, Job>()
    private val state = MutableStateFlow<List<StagedPicture>>(emptyList())
    private var nextId = 0L

    override val items: StateFlow<List<StagedPicture>> = state.asStateFlow()

    override fun add(pictures: List<PictureToSend>) {
        for (picture in pictures) {
            val id = nextId++
            sources[id] = picture
            state.update { it + StagedPicture(id, picture.source.fileName, picture.picture, StagePhase.Preparing) }
            start(id, picture)
        }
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
        runners.remove(id)?.cancel()
        state.update { list -> list.filterNot { it.id == id } }
    }

    override fun clear() {
        runners.values.forEach { it.cancel() }
        runners.clear()
        sources.clear()
        state.value = emptyList()
    }

    private fun start(id: Long, picture: PictureToSend) {
        runners[id] = scope.launch {
            slots.withPermit {
                val source = picture.source
                val file = FilePart(source.fileName, source.contentType, source.size, source.open)
                val result = uploader.upload(purpose, file) { sent, total -> publish(id, StagePhase.Uploading(sent, total)) }
                when (result) {
                    is StapelResult.Ok -> publish(id, StagePhase.Done(result.value.ref, pictureAttachmentType(source.contentType)))
                    is StapelResult.Err -> publish(id, StagePhase.Failed(result.error, retryable(result.error)))
                }
            }
        }
    }

    private fun publish(id: Long, phase: StagePhase) {
        state.update { list -> list.map { if (it.id == id) it.copy(phase = phase) else it } }
    }
}

/** No answer, a server failure or a rate limit may pass on a retry; any other refusal will not. */
internal fun retryable(error: StapelError): Boolean {
    val status = error.status ?: return true
    return status >= 500 || status == 429 || status == 408
}
