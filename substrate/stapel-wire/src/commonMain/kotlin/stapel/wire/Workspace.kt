package stapel.wire

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Requests made inside `withContext(CallWorkspace(id))` are about workspace [id], whichever is selected by
 * then; null: about none, and no header is sent. For work that belongs to a workspace but may run after the
 * person left it; see [DeferredWrite].
 *
 * @property id the workspace, or null.
 */
public class CallWorkspace(public val id: String?) : AbstractCoroutineContextElement(CallWorkspace) {
    /** Debug form. */
    override fun toString(): String = "CallWorkspace($id)"

    /** The context key. */
    public companion object Key : CoroutineContext.Key<CallWorkspace>
}

/**
 * A write kept on the device to be sent later. It remembers the workspace it was made in and is sent as that
 * one (stapel-network's `deliver`). Kept in a cache entry whose spec is `local`: such an entry outlives a move between
 * workspaces.
 */
public interface DeferredWrite {
    /** The workspace the write was made in; null when none was selected. */
    public val workspaceId: String?
}
