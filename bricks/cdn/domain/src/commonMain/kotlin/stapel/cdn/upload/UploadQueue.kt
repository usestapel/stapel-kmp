package stapel.cdn.upload

import kotlinx.coroutines.CancellationException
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
import kotlin.jvm.JvmInline

/** The id of one item in an [UploadQueue]. */
@JvmInline
public value class UploadId(
    /** The value. */
    public val value: Long,
)

/**
 * One picture in a queue.
 *
 * @property id its id.
 * @property fileName the picked name.
 * @property phase where it is.
 */
public data class UploadItem(val id: UploadId, val fileName: String, val phase: UploadPhase) {
    /** The stored reference once done, else null. */
    public val ref: String? get() = (phase as? UploadPhase.Done)?.result?.stored?.ref
}

/**
 * An ordered queue of picked pictures (a chat composer's attachments, a listing's gallery), each run
 * through [CdnUploader]'s flow with at most [parallelism] at once. Order is the caller's display
 * order and only [reorder] changes it. A file over [max] or refused by the limits is still admitted,
 * as a failed item carrying its refusal (a file that vanishes on drop teaches nothing); [remove] is
 * how it leaves. An item belongs to the account that was signed in when it was added ([CdnUploader]).
 *
 * @param uploader the flow.
 * @param target where every item goes.
 * @param scope where the uploads run (the presenter's scope: cancelling it cancels them).
 * @param parallelism uploads running at once.
 * @param max how many items the queue holds.
 */
public class UploadQueue(
    private val uploader: CdnUploader,
    private val target: UploadTarget,
    private val scope: CoroutineScope,
    parallelism: Int = 3,
    public val max: Int = Int.MAX_VALUE,
) {
    init {
        require(parallelism > 0) { "UploadQueue: parallelism must be positive" }
        require(max > 0) { "UploadQueue: max must be positive" }
    }

    private class Entry(val job: UploadJob?, var runner: Job? = null)

    private val slots = Semaphore(parallelism)
    private val entries = mutableMapOf<UploadId, Entry>()
    private val state = MutableStateFlow<List<UploadItem>>(emptyList())
    private var nextId = 0L

    /** The items in display order. */
    public val items: StateFlow<List<UploadItem>> = state.asStateFlow()

    /** The stored references in display order — what a composer sends. Unfinished items contribute nothing. */
    public val refs: List<String> get() = state.value.mapNotNull { it.ref }

    /** True when every item is done: nothing waiting, running or failed (the composer's send gate). */
    public val isSettled: Boolean get() = state.value.all { it.phase is UploadPhase.Done }

    /** Admits [sources] at the end of the queue and starts them; answers their ids in order. */
    public fun add(sources: List<ImageSource>): List<UploadId> = sources.map { source ->
        val id = UploadId(nextId++)
        if (state.value.size >= max) {
            entries[id] = Entry(null)
            state.update { it + UploadItem(id, source.fileName, UploadPhase.Failed(UploadFailure.Refused(IntakeRefusal.QueueFull(max)))) }
        } else {
            val job = UploadJob(uploader, target, source, uploader.account.current()) { phase -> publish(id, phase) }
            val entry = Entry(job)
            entries[id] = entry
            state.update { it + UploadItem(id, source.fileName, UploadPhase.Queued) }
            start(entry)
        }
        id
    }

    /** Runs a failed (retryable) or cancelled item again from its last finished step; false when it cannot. */
    public fun retry(id: UploadId): Boolean {
        val entry = entries[id] ?: return false
        val job = entry.job ?: return false
        if (!job.canRetry || entry.runner?.isActive == true) return false
        job.requeue()
        start(entry)
        return true
    }

    /** Stops an item, waiting or running; it stays in the queue, cancelled and retryable. */
    public fun cancel(id: UploadId) {
        entries[id]?.runner?.cancel()
    }

    /** Stops an item and takes it out of the queue. */
    public fun remove(id: UploadId) {
        entries.remove(id)?.runner?.cancel()
        state.update { list -> list.filterNot { it.id == id } }
    }

    /** Moves the item at [from] to [to]; out-of-range positions change nothing. */
    public fun reorder(from: Int, to: Int) {
        state.update { list ->
            if (from == to || from !in list.indices || to !in list.indices) return@update list
            list.toMutableList().apply { add(to, removeAt(from)) }
        }
    }

    private fun start(entry: Entry) {
        val job = entry.job ?: return
        entry.runner = scope.launch {
            try {
                slots.withPermit { job.run() }
            } catch (e: CancellationException) {
                job.cancelledBeforeStart()
                throw e
            }
        }
    }

    private fun publish(id: UploadId, phase: UploadPhase) {
        state.update { list -> list.map { if (it.id == id) it.copy(phase = phase) else it } }
    }
}
