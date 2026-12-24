package stapel.tasks.internal

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.tasks.error.TasksError
import stapel.wire.DeferredWrite

/** A write from the moment the person made it: it may wait for an earlier one, and is sent as [workspaceId] by [viewer] or not at all. */
internal class StartedWrite(override val workspaceId: String?, val viewer: String?) : DeferredWrite

/** What is known about boards beside their data: refusals in force and writes under way. */
internal class BoardLedger {
    /** Boards the server refused; a board stays here until both of its reads succeed again. */
    val refusals = MutableStateFlow<Map<BoardRef, TasksError>>(emptyMap())

    private class Writes(val running: Int, val version: Int)

    private val writes = MutableStateFlow<Map<BoardRef, Writes>>(emptyMap())
    private val lanes = mutableMapOf<Pair<BoardRef, String>, Lane>()
    private val lanesLock = Mutex()

    private class Lane(val mutex: Mutex = Mutex(), var users: Int = 0)

    /** Runs [block] as a write to the board of [ref]: reads wait for it ([settled]). */
    suspend fun <T> writing(ref: BoardRef, block: suspend () -> T): T {
        step(ref, +1)
        try {
            return block()
        } finally {
            step(ref, -1)
        }
    }

    /**
     * Runs [read] so that its answer is never older than a write: it starts when no write to the board is
     * under way, and is made again when one happened meanwhile.
     */
    suspend fun <T> settled(ref: BoardRef, read: suspend () -> T): T {
        while (true) {
            val before = writes.first { (it[ref]?.running ?: 0) == 0 }[ref]?.version ?: 0
            val answer = read()
            val now = writes.value[ref]
            if ((now?.running ?: 0) == 0 && (now?.version ?: 0) == before) return answer
        }
    }

    /** Runs [block] after every earlier write of the card [taskId]: each answers the whole card, so order matters. */
    suspend fun <T> inOrder(ref: BoardRef, taskId: String, block: suspend () -> T): T {
        val key = ref to taskId
        val lane = lanesLock.withLock { lanes.getOrPut(key) { Lane() }.also { it.users++ } }
        try {
            return lane.mutex.withLock { block() }
        } finally {
            withContext(NonCancellable) {
                lanesLock.withLock { if (--lane.users == 0) lanes.remove(key) }
            }
        }
    }

    private fun step(ref: BoardRef, by: Int) {
        writes.update { all -> all + (ref to (all[ref] ?: Writes(0, 0)).let { Writes(it.running + by, it.version + 1) }) }
    }
}
