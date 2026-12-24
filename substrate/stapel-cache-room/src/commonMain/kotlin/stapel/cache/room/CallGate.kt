package stapel.cache.room

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/**
 * Counts the storage calls running on one open database, so that it never closes under one: Room closes its
 * connections without waiting for the busy ones, and a statement stepped on a closed connection crashes the process.
 *
 * @param onDrained runs in the last call to end after a [shut] gave up waiting for it.
 */
internal class CallGate(private val onDrained: suspend () -> Unit) {
    private data class State(val running: Int = 0, val shut: Boolean = false, val abandoned: Boolean = false)

    private val state = MutableStateFlow(State())

    /** Whether a [shut] gave up waiting and nothing opened the gate since. */
    val abandoned: Boolean get() = state.value.abandoned

    /** Runs [block] as a counted call. Never nest: the inner call would be refused half way through the outer one. */
    suspend fun <R> call(block: suspend () -> R): R {
        check(!state.getAndUpdate { if (it.shut) it else it.copy(running = it.running + 1) }.shut) { "the partition is closed" }
        try {
            return block()
        } finally {
            val left = state.updateAndGet { it.copy(running = it.running - 1) }
            if (left.abandoned && left.running == 0) onDrained()
        }
    }

    /** Lets calls in (again). */
    fun open(): Unit = state.update { it.copy(shut = false, abandoned = false) }

    /** Refuses new calls and waits up to [within] for the running ones, once; whether none is left. */
    suspend fun shut(within: Duration): Boolean {
        val before = state.getAndUpdate { it.copy(shut = true) }
        var left: Int
        try {
            if (!before.abandoned) withTimeoutOrNull(within) { state.first { it.running == 0 } }
        } finally {
            // Also when the wait is cancelled: the last call has to know that nobody else will close.
            left = state.updateAndGet { if (it.running == 0) it else it.copy(abandoned = true) }.running
        }
        return left == 0
    }
}
