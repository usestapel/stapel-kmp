package stapel.listings.seller

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import stapel.image.ImageSource
import stapel.image.edit.ImageEdit
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportCarrier
import stapel.result.TransportFailure
import stapel.wire.ActiveAccount
import stapel.wire.CallAccount
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaSourceUnreadable
import stapel.wire.MediaUploader

/**
 * A picture the seller picked for a listing.
 *
 * @property source the file to store.
 * @property preview what the app's image loader draws until the stored picture exists.
 * @property edited set when [source] is an edited export: the pristine pick and the edit applied to it. Editing
 *   again starts from the pristine pick, never from the flattened [source].
 */
public class ListingPicture(
    public val source: ImageSource,
    public val preview: String? = null,
    public val edited: ListingPictureEdit? = null,
) {
    /** The pick as it was picked. */
    public val pristine: ListingPicture get() = edited?.original ?: this
}

/**
 * How an edited picture was made.
 *
 * @property original the pristine pick, never itself edited.
 * @property edit the edit applied to it.
 */
public class ListingPictureEdit(public val original: ListingPicture, public val edit: ImageEdit) {
    init {
        require(original.edited == null) { "ListingPictureEdit: the original must be the pristine pick" }
    }
}

/** Where one photo of the form stands. */
public sealed interface PhotoPhase {
    /** Waiting for its turn, or being prepared and checked against the store. */
    public data object Preparing : PhotoPhase

    /**
     * Being sent.
     *
     * @property sent bytes sent so far.
     * @property total the length, when known.
     */
    public data class Uploading(val sent: Long, val total: Long?) : PhotoPhase

    /** Stored: the listing can name it. */
    public data object Stored : PhotoPhase

    /**
     * Not stored.
     *
     * @property error why.
     * @property retryable whether asking again may succeed.
     */
    public data class Failed(val error: StapelError, val retryable: Boolean) : PhotoPhase
}

/**
 * One photo of the form.
 *
 * @property id its id within the form.
 * @property ref the stored reference, once there is one.
 * @property preview what to draw while there is none.
 * @property phase where it stands.
 * @property picture the pick it was made from; null for a photo the listing already had.
 */
public data class ComposePhoto(
    val id: Long,
    val ref: String? = null,
    val preview: String? = null,
    val phase: PhotoPhase = PhotoPhase.Stored,
    val picture: ListingPicture? = null,
)

/**
 * The photos of one form, in the order the listing will show them: a thin set over the app's [MediaUploader],
 * which prepares (the upload box, no location), deduplicates and sends. Nothing is sent by this class itself.
 *
 * A photo belongs to the account signed in when it was added: its upload, a retry or a replacement included, runs
 * as that account's or not at all. Added while nobody is signed in, it is nobody's and is never sent. The same
 * bytes twice are one stored file, so a retry costs nothing it already paid for; only the seller asks for one.
 */
public class ListingPhotos internal constructor(
    private val uploader: MediaUploader,
    private val account: ActiveAccount,
    private val purpose: MediaPurpose,
    private val scope: CoroutineScope,
    parallelism: Int = 3,
    private val stored: (CallAccount, String) -> Unit = { _, _ -> },
) {
    private val slots = Semaphore(parallelism)
    private val makers = mutableMapOf<Long, CallAccount?>()
    private val runners = mutableMapOf<Long, Job>()
    private val state = MutableStateFlow<List<ComposePhoto>>(emptyList())
    private var nextId = 0L

    /** The photos in the listing's order. */
    public val items: StateFlow<List<ComposePhoto>> = state.asStateFlow()

    /**
     * Puts the stored photos [refs] in place of everything here: what a listing opened for editing already has.
     * A reference that is not that listing's is shown here and is not attached when the listing is saved.
     */
    public fun adopt(refs: List<String>) {
        clear()
        state.value = refs.map { ComposePhoto(nextId++, ref = it) }
    }

    /** Adds [pictures] at the end, as many as fit under [max], and starts storing them; answers how many did not fit. */
    public fun add(pictures: List<ListingPicture>, max: Int): Int {
        val room = (max - state.value.size).coerceAtLeast(0)
        for (picture in pictures.take(room)) {
            val id = nextId++
            makers[id] = account.current()
            state.update { it + ComposePhoto(id, preview = picture.preview, phase = PhotoPhase.Preparing, picture = picture) }
            start(id, picture)
        }
        return (pictures.size - room).coerceAtLeast(0)
    }

    /**
     * Puts [picture] in the place of the photo [id] (an edit) and stores it from the start. The photo is on its way
     * from this moment on. Without a preview of its own it is drawn by the stored one until [preview] brings one.
     */
    public fun replace(id: Long, picture: ListingPicture) {
        if (state.value.none { it.id == id }) return
        runners.remove(id)?.cancel()
        if (id !in makers) makers[id] = account.current()
        state.update { list -> list.map { if (it.id == id) it.copy(preview = picture.preview, phase = PhotoPhase.Preparing, picture = picture) else it } }
        start(id, picture)
    }

    /** Draws the photo [id] by [preview], when [picture] is still what it is made from. Nothing is stored again. */
    public fun preview(id: Long, picture: ListingPicture, preview: String): Unit = publish(id) { if (it.picture === picture) it.copy(preview = preview) else it }

    /** Stores a failed photo again; nothing when it has not failed or cannot be retried. */
    public fun retry(id: Long) {
        val photo = state.value.firstOrNull { it.id == id } ?: return
        val phase = photo.phase as? PhotoPhase.Failed ?: return
        val picture = photo.picture ?: return
        if (!phase.retryable || runners[id]?.isActive == true) return
        publish(id) { it.copy(phase = PhotoPhase.Preparing) }
        start(id, picture)
    }

    /** Stops storing the photo [id] and takes it out. */
    public fun remove(id: Long) {
        makers.remove(id)
        runners.remove(id)?.cancel()
        state.update { list -> list.filterNot { it.id == id } }
    }

    /** Moves the photo [id] by [by] places: -1 is one earlier. The first photo is the cover. */
    public fun move(id: Long, by: Int) {
        state.update { list ->
            val from = list.indexOfFirst { it.id == id }
            val to = (from + by).coerceIn(0, list.lastIndex)
            if (from < 0 || from == to) list else list.toMutableList().apply { add(to, removeAt(from)) }
        }
    }

    /** Empties the set; running uploads are stopped. */
    public fun clear() {
        runners.values.forEach { it.cancel() }
        runners.clear()
        makers.clear()
        state.value = emptyList()
    }

    private fun start(id: Long, picture: ListingPicture) {
        val maker = makers[id]
        if (maker == null) {
            publish(id) { it.copy(phase = PhotoPhase.Failed(TransportFailure.Unauthenticated(null), retryable = false)) }
            return
        }
        runners[id] = scope.launch(maker) {
            slots.withPermit {
                val source = picture.source
                val file = FilePart(source.fileName, source.contentType, source.size, source.open)
                // The late word of a picture that was replaced never lands on its successor.
                fun report(change: (ComposePhoto) -> ComposePhoto) = publish(id) { if (it.picture === picture) change(it) else it }
                when (val result = uploader.upload(purpose, file) { sent, total -> report { it.copy(phase = PhotoPhase.Uploading(sent, total)) } }) {
                    is StapelResult.Ok -> {
                        stored(maker, result.value.ref)
                        report { it.copy(ref = result.value.ref, phase = PhotoPhase.Stored) }
                    }
                    is StapelResult.Err -> report { it.copy(phase = PhotoPhase.Failed(result.error, retryable(result.error))) }
                }
            }
        }
    }

    private fun publish(id: Long, change: (ComposePhoto) -> ComposePhoto) {
        state.update { list -> list.map { if (it.id == id) change(it) else it } }
    }
}

/** The stored references in order: of a photo being replaced, the one it still has. */
public val List<ComposePhoto>.stored: List<String> get() = mapNotNull { it.ref }

/** Whether nothing is on its way: every photo is stored or has failed. */
public val List<ComposePhoto>.settled: Boolean get() = none { it.phase is PhotoPhase.Preparing || it.phase is PhotoPhase.Uploading }

/**
 * Whether the seller may ask again: no answer, a server failure or a rate limit may pass and the account may be
 * back; any other refusal and a file that cannot be read stay.
 */
private fun retryable(error: StapelError): Boolean {
    if (error is MediaSourceUnreadable) return false
    val failure = (error as? TransportCarrier)?.failure ?: (error as? TransportFailure)
    if (failure is TransportFailure.Unauthenticated) return true
    val status = error.status ?: return true
    return status >= 500 || status == 429 || status == 408
}
