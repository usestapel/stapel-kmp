package stapel.auth.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import stapel.auth.model.RemovedCredential

/**
 * The credentials a sign-in removed, kept until the person is told: the server says it once, and the screen that
 * signed in may be gone before it is read. Cleared by [acknowledge] and by the end of the session; another account
 * never sees it. Kept in the account's cache partition, so with a durable cache store it is back after a restart
 * (with the memory store it lives as long as the process).
 *
 * The screen that tells the person registers itself with [attach]; while one is attached and [pending] is not
 * empty, the default navigation bridge keeps sign-in open.
 */
public class RemovedCredentialsNotice internal constructor() {
    private val removed = MutableStateFlow<Set<RemovedCredential>>(emptySet())
    private val attached = MutableStateFlow(0)

    /** Told when the person has read the notice (or what it asked for is done). */
    internal var onRead: () -> Unit = {}

    /** What was removed and not yet acknowledged; empty when there is nothing to tell. */
    public val pending: StateFlow<Set<RemovedCredential>> = removed.asStateFlow()

    /** How many screens that tell the person are on screen now. */
    public val screens: StateFlow<Int> = attached.asStateFlow()

    /** A screen that shows the notice appeared. Pair with [detach]. */
    public fun attach() {
        attached.update { it + 1 }
    }

    /** That screen left. */
    public fun detach() {
        attached.update { (it - 1).coerceAtLeast(0) }
    }

    /** The person has read the notice. */
    public fun acknowledge() {
        onRead()
        removed.value = emptySet()
    }

    internal fun show(credentials: Set<RemovedCredential>) {
        removed.value = credentials
    }
}
