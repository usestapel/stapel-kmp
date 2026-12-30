package stapel.session

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds

/**
 * Rule 21: a sign-in and a call that sets the cookies of the session before it are not on the wire together, so the
 * sign-in's cookies are the last ones. Both sides wait for a limited time only.
 */
internal class SignInGate {
    /** [needed]: how many callers inside a sign-in wait for a call that may be held back here. */
    private data class Traffic(val signIns: Int = 0, val calls: Int = 0, val needed: Int = 0) {
        val open: Boolean get() = signIns == 0 || needed > 0
    }

    private class Inside : AbstractCoroutineContextElement(Inside) {
        companion object Key : CoroutineContext.Key<Inside>
    }

    private val traffic = MutableStateFlow(Traffic())

    suspend fun <T> signIn(block: suspend () -> T): T {
        if (inside()) return block()
        traffic.update { it.copy(signIns = it.signIns + 1) }
        try {
            withTimeoutOrNull(SIGN_IN_PATIENCE) { traffic.first { it.calls == 0 } }
            return withContext(Inside()) { block() }
        } finally {
            traffic.update { it.copy(signIns = it.signIns - 1) }
        }
    }

    /**
     * Runs [call], held back while a sign-in is under way. Null when it was not made: it no longer [stands] by then, or it is one
     * that must not go beside a sign-in, its own caller's included ([late] false: it would end the new session).
     */
    suspend fun <T : Any> pass(stands: suspend () -> Boolean = { true }, late: Boolean = true, call: suspend () -> T): T? {
        if (!late && inside()) return null
        // Not the result of the timeout: it may run out right after the call was counted.
        var counted = false
        try {
            if (!inside()) {
                withTimeoutOrNull(HELD_BACK) { counted = enter(late) }
                if (!counted && !late) return null
            }
            if (!counted) traffic.update { it.copy(calls = it.calls + 1) }.also { counted = true }
            return if (stands()) call() else null
        } finally {
            if (counted) traffic.update { it.copy(calls = it.calls - 1) }
        }
    }

    /** A wait for something that may be held back here: a sign-in never waits for itself. */
    suspend fun <T> needing(wait: suspend () -> T): T {
        if (!inside()) return wait()
        traffic.update { it.copy(needed = it.needed + 1) }
        try {
            return wait()
        } finally {
            traffic.update { it.copy(needed = it.needed - 1) }
        }
    }

    suspend fun <T> holding(mutex: Mutex, action: suspend () -> T): T {
        if (!mutex.tryLock()) needing { mutex.lock() }
        try {
            return action()
        } finally {
            mutex.unlock()
        }
    }

    /** Counts the call in the same step that sees the way open; false: open for what the sign-in waits for, and this is not [late]. */
    private suspend fun enter(late: Boolean): Boolean {
        while (true) {
            val seen = traffic.first { it.open }
            if (!late && seen.signIns > 0) return false
            if (traffic.compareAndSet(seen, seen.copy(calls = seen.calls + 1))) return true
        }
    }

    private suspend fun inside() = currentCoroutineContext()[Inside] != null
}

/** How long a sign-in waits for the calls on the wire. */
private val SIGN_IN_PATIENCE = 5.seconds

/** How long a call is held back, however long the sign-in takes. */
private val HELD_BACK = 10.seconds
