package stapel.network

import stapel.result.InternalStapelApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * A call made inside `withContext(CookieOwner(id))` on a transport without a session is about the browser's cookies of account
 * [id]: it carries [ExpectedAccount.header] by the rules of every other call ([ExpectedAccountServices]). Refused with
 * [ExpectedAccount.mismatchCode], it ends as `TransportFailure.Unauthenticated` with that answer. For the server's sign-out of a
 * session that has ended here.
 */
@InternalStapelApi
public class CookieOwner(public val id: String) : AbstractCoroutineContextElement(CookieOwner) {
    /** The context key. */
    public companion object Key : CoroutineContext.Key<CookieOwner>
}
