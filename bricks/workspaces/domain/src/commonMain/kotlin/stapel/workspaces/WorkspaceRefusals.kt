package stapel.workspaces

import stapel.result.ErrorParams
import stapel.workspaces.model.WorkspaceRefusal

/** Which refused requests a [WorkspaceRefusalRule] is about. */
public enum class RefusedRequests {
    /** Every request made in the workspace. */
    Every,

    /**
     * A refused read. The server answers a refused action with the same key when the person is let in and only
     * may not do that, so after an action the list of workspaces decides.
     */
    Reads,

    /** A request whose address names the workspace; elsewhere the key is about something else. */
    Addressed,
}

/**
 * What an error key says about the workspace a request was made in.
 *
 * @property about which refused requests count.
 * @property outcome the refusal for the error's parameters; null when this answer says nothing about the workspace.
 */
public class WorkspaceRefusalRule(
    public val about: RefusedRequests = RefusedRequests.Every,
    public val outcome: (ErrorParams) -> WorkspaceRefusal?,
)

internal const val WORKSPACE_NOT_FOUND = "error.404.workspace_not_found"
internal const val MEMBERSHIP_SUSPENDED = "error.403.membership_suspended"

/**
 * The refusals the workspaces contract declares, by error key. A backend with a door of its own adds its keys
 * (`workspacesModule(refusals = …)`); none of these asks for a second factor.
 */
public val DefaultWorkspaceRefusals: Map<String, WorkspaceRefusalRule> = mapOf(
    "error.403.forbidden_workspace" to WorkspaceRefusalRule(RefusedRequests.Reads) { WorkspaceRefusal.NotAdmitted },
    MEMBERSHIP_SUSPENDED to WorkspaceRefusalRule { WorkspaceRefusal.Suspended(it["reason"]?.takeIf(String::isNotBlank)) },
    WORKSPACE_NOT_FOUND to WorkspaceRefusalRule(RefusedRequests.Addressed) { WorkspaceRefusal.NotFound },
)
