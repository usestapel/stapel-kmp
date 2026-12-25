package stapel.network

import kotlinx.coroutines.withContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.transportFailureOrNull
import stapel.wire.CallAccount
import stapel.wire.CallWorkspace
import stapel.wire.DeferredWrite

/** What came of sending a [DeferredWrite]. */
public sealed interface Delivery<out T, out E : StapelError> {
    /**
     * The write was sent as its maker, or failed for a reason that has nothing to do with who is signed in.
     *
     * @property result the call's result.
     */
    public class Settled<T, E : StapelError>(public val result: StapelResult<T, E>) : Delivery<T, E>

    /**
     * The write was not accepted as its maker's: another account (or nobody) is signed in, or the server refused
     * the session. Nothing was done under any other account. The write stays where it is stored, never marked as
     * refused, and is tried again when its account's queue next runs.
     *
     * @property error the call's failure.
     */
    public class Held<E : StapelError>(public val error: E) : Delivery<Nothing, E>
}

/**
 * Runs [send], every request of it, as the account and the workspace this write was made in: under any other
 * session its requests fail before anything is sent.
 *
 * Call the session's transport in it. A call on a bare one (`NetworkQualifiers.Bare`) has no session to be the maker's:
 * it is not sent and fails with [TransportFailure.Unexpected], which is [Delivery.Settled], not held. To ask whose the
 * session is, `SessionManager.recheck()` may be called here; an answer that it is another account's holds the write.
 * A question that got no answer (offline, a 5xx) changes nothing and holds nothing: the write is then sent as the session known so far.
 */
public suspend fun <T, E : StapelError> DeferredWrite.deliver(send: suspend () -> StapelResult<T, E>): Delivery<T, E> {
    val result = withContext(CallAccount(accountId) + CallWorkspace(workspaceId)) { send() }
    val refused = (result as? StapelResult.Err)?.error?.takeIf { it.transportFailureOrNull() is TransportFailure.Unauthenticated }
    return if (refused != null) Delivery.Held(refused) else Delivery.Settled(result)
}
