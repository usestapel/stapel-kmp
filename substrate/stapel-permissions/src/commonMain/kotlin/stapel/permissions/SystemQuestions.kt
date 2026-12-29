@file:OptIn(InternalStapelApi::class)

package stapel.permissions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import stapel.result.InternalStapelApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration

/**
 * Questions to an operating system that may answer late or never, each waited on for at most [limit].
 *
 * A question outlives its caller: an answer after the limit (or after the caller is gone) still reaches
 * [answers]. Questions are numbered when asked, and an answer is taken only when no later question was
 * answered before it. At most [MAX_LISTENING] questions per key are listened to without a caller; the oldest
 * is let go. Nothing is repeated here: asking again is the caller's act.
 *
 * @param silent what [ask] answers past [limit]; never counts as an answer.
 * @param onAnswer runs for every answer taken, in time or late.
 */
@InternalStapelApi
public class SystemQuestions<K : Any, A>(
    private val limit: Duration,
    private val silent: A,
    private val onAnswer: suspend (key: K, answer: A) -> Unit = { _, _ -> },
) {
    init {
        require(limit.isPositive()) { "the limit must be positive, got $limit" }
    }

    private val lock = Mutex()

    // Guarded by lock.
    private var asked = 0L
    private val newest = mutableMapOf<K, Long>()
    private val listening = mutableMapOf<K, List<Job>>()

    private val latest = MutableStateFlow<Map<K, A>>(emptyMap())

    /** The newest answer per key; the silent value while the last question of the key is unanswered. */
    public val answers: StateFlow<Map<K, A>> = latest.asStateFlow()

    /** The answer of [question], or the silent value once the limit has passed. */
    public suspend fun ask(key: K, question: suspend () -> A): A {
        val number = lock.withLock { ++asked }
        val answer = CompletableDeferred<A>()
        // The caller's dispatcher without its job: the question is not cancelled with the caller.
        val context = currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext
        val job = CoroutineScope(context + StatusLimit(Duration.INFINITE)).launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val value = question()
                if (value != silent && take(key, number, value)) onAnswer(key, value)
                answer.complete(value)
            } catch (e: CancellationException) {
                answer.cancel(e)
                throw e
            } catch (e: Throwable) {
                // The caller's to handle while it waits; nobody's once it is gone.
                answer.completeExceptionally(e)
            }
        }
        try {
            if (!answer.isCompleted) withTimeoutOrNull(limit) { answer.join() }
        } finally {
            if (!answer.isCompleted) withContext(NonCancellable) { listen(key, job) }
        }
        val value = if (answer.isCompleted) answer.await() else silent
        if (value == silent) unanswered(key, number)
        return value
    }

    /** An answer that came another way (the system's prompt): newer than every question asked before it. */
    public suspend fun answered(key: K, answer: A) {
        if (answer == silent) return
        val number = lock.withLock { ++asked }
        take(key, number, answer)
    }

    private suspend fun take(key: K, number: Long, answer: A): Boolean = lock.withLock {
        if (number <= (newest[key] ?: 0L)) return@withLock false
        newest[key] = number
        latest.update { it + (key to answer) }
        true
    }

    private suspend fun unanswered(key: K, number: Long): Unit = lock.withLock {
        if (number > (newest[key] ?: 0L)) latest.update { it + (key to silent) }
    }

    private suspend fun listen(key: K, job: Job): Unit = lock.withLock {
        val all = listening[key].orEmpty().filter { it.isActive } + job
        all.dropLast(MAX_LISTENING).forEach { it.cancel() }
        listening[key] = all.takeLast(MAX_LISTENING)
    }

    /** The bound of questions without a caller. */
    public companion object {
        /** How many unanswered questions per key are still listened to. */
        public const val MAX_LISTENING: Int = 4
    }
}

/**
 * How long a status may be waited on, carried to the platform's handlers in the coroutine context: a
 * system request reads the status too ([withinStatusLimit]). Never bounds the prompt itself.
 *
 * @property limit the limit; infinite = the caller keeps the time itself.
 */
@InternalStapelApi
public class StatusLimit(public val limit: Duration) : AbstractCoroutineContextElement(StatusLimit) {
    /** The context key. */
    public companion object Key : CoroutineContext.Key<StatusLimit>
}

/** The limit of the running call: [StatusLimit], or [SystemPermissions.DEFAULT_STATUS_TIMEOUT]. */
@InternalStapelApi
public suspend fun statusLimit(): Duration = currentCoroutineContext()[StatusLimit]?.limit ?: SystemPermissions.DEFAULT_STATUS_TIMEOUT

/** [read], or [PermissionStatus.Unknown] once [statusLimit] has passed. Not for a prompt: a person may take any time. */
@InternalStapelApi
public suspend fun withinStatusLimit(read: suspend () -> PermissionStatus): PermissionStatus {
    val limit = statusLimit()
    return if (limit.isInfinite()) read() else withTimeoutOrNull(limit) { read() } ?: PermissionStatus.Unknown
}
