package stapel.workspaces.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the workspace screens record when a person acts. No event names a workspace. */
public object WorkspacesUiEvents : EventCatalog("workspaces") {
    /** A workspace was picked. */
    public val WorkspaceSelected: StapelEvent = event("workspaces.workspace.selected", "A workspace was picked in the switcher or on the list page")

    /** The form of a new workspace was sent. */
    public val CreateSubmitted: StapelEvent = event("workspaces.workspace.create_submitted", "The form of a new workspace was sent")

    /** A failed read was started again, or a workspace that refused was tried again. */
    public val Retried: StapelEvent = event("workspaces.load.retried", "The workspaces were read again after a failure or a refusal")

    /** The second factor a workspace asks for was started. */
    public val SecondFactorStarted: StapelEvent = event("workspaces.second_factor.started", "The second factor a workspace asks for was started")
}
