package stapel.network

import stapel.result.InternalStapelApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Around a call its caller may repeat at once: that the server was not reached is kept here, not told to
 * [stapel.runtime.Connectivity], which may take it for "offline" and hold the repetition. The caller tells it with [tell]
 * when no repetition follows.
 */
@InternalStapelApi
public class UnreachedReport : AbstractCoroutineContextElement(UnreachedReport) {
    private var held: (() -> Unit)? = null

    internal fun hold(report: () -> Unit) {
        held = report
    }

    /** Passes on what was kept, if anything. */
    public fun tell() {
        held?.invoke()
        held = null
    }

    /** The context key. */
    @InternalStapelApi
    public companion object Key : CoroutineContext.Key<UnreachedReport>
}
