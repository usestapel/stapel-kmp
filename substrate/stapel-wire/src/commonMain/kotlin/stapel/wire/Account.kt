package stapel.wire

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Requests made inside `withContext(CallAccount(id))` are account [id]'s: each is sent under a session of that
 * account or not at all, whoever is signed in by then. For work that was started by one person and may run
 * after another one took over; see [DeferredWrite].
 *
 * @property id the account, or null for a session that names no account: the requests are then sent only
 *   under a session that names none either.
 */
public class CallAccount(public val id: String?) : AbstractCoroutineContextElement(CallAccount) {
    /** Debug form. */
    override fun toString(): String = "CallAccount($id)"

    /** The context key. */
    public companion object Key : CoroutineContext.Key<CallAccount>
}

/**
 * Who is signed in now, for work that outlives the moment it was asked for: take [current] when the person
 * acts and run the requests in that context. `sessionModule()` (stapel-session) binds it.
 */
public fun interface ActiveAccount {
    /** The account signed in now; null while no session is known. */
    public fun current(): CallAccount?
}

/** Whether two ids name one account: without regard to letter case, as the server compares them. Null is only null. */
public fun sameAccount(one: String?, other: String?): Boolean = one.equals(other, ignoreCase = true)
