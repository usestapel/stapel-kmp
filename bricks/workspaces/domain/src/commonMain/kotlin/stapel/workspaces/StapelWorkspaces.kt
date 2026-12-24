package stapel.workspaces

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.workspaces.api.WorkspacesApi
import stapel.workspaces.error.WorkspacesError
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.LinkOutcome
import stapel.workspaces.model.Workspace
import stapel.workspaces.model.WorkspaceAccess
import stapel.workspaces.model.WorkspaceChange
import stapel.workspaces.model.WorkspaceList

/** Runs while the app is between two workspaces; see [StapelWorkspaces.onLeave]. */
public fun interface WorkspaceLeaveHook {
    /** Called with the workspace being left in [WorkspaceChange.from]. Must return quickly; a thrown exception is logged. */
    public fun onLeave(change: WorkspaceChange)
}

/**
 * The workspaces library's façade: which workspaces the signed-in person has and which one the app works in.
 *
 * The active workspace is, in this order: the one a link opened in this window, the one being worked in, the
 * one chosen on the server (`preferred`), the installation's default, the oldest (then by id). It follows
 * the session: it starts with a sign-in and ends with it.
 */
public interface StapelWorkspaces {
    /** The generated client. */
    public val api: WorkspacesApi

    /** The workspace the app works in. */
    public val active: StateFlow<ActiveWorkspaceState>

    /** The person's workspaces; `Loading` while signed out. */
    public val list: StateFlow<Resource<WorkspaceList>>

    /** What the person may do in the active workspace; null when there is none. */
    public val access: StateFlow<WorkspaceAccess?>

    /** Every move between workspaces, after it was made: requests and the cache already are in the new one. */
    public val changes: SharedFlow<WorkspaceChange>

    /**
     * Makes [id] the person's workspace: the choice is written to the server first, then the app moves. Ends
     * what a link opened. On an error nothing changed. Finishes even when the caller is cancelled. When the
     * person asked for another workspace meanwhile, the choice is kept and the app stays where they went last.
     */
    public suspend fun select(id: String): StapelResult<Workspace, WorkspacesError>

    /**
     * Works in [id] in this window until the person picks a workspace or the account changes; the server's
     * choice stays. Returns once the app is there, so the linked page is opened after it. Waits while the
     * session is not known yet; signed out, the workspace is remembered for the next sign-in.
     */
    public suspend fun openFromLink(id: String): LinkOutcome

    /** Creates a workspace called [name] and moves into it as [select] does. */
    public suspend fun create(name: String): StapelResult<Workspace, WorkspacesError>

    /** Reads the workspaces again and gives the refused ones another chance (a retry, a confirmed second factor). */
    public suspend fun refresh()

    /**
     * Registers [hook] for the moment a workspace is left: requests still carry the workspace being left, and no
     * data is shown. For closing what is open in the old one, with what it still has to send; anything
     * else observes [changes]. Not called at a sign-out. Close the handle to unregister.
     */
    public fun onLeave(hook: WorkspaceLeaveHook): AutoCloseable
}
