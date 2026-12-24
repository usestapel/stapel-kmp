package stapel.workspaces.model

import stapel.workspaces.error.WorkspacesError

/**
 * One workspace the signed-in person belongs to.
 *
 * @property id its id, the value every request carries while it is active.
 * @property name its name, as people typed it.
 * @property slug its address part.
 * @property role the person's role key in it (`owner`, `admin`, …), when the server said.
 * @property capabilities what the role grants there; `*` and `prefix.*` are wildcards, read them with [can].
 * @property memberCount how many people belong to it.
 * @property ownerName who owns it, when the server names them.
 * @property createdAt when it was created, as the server wrote it.
 */
public data class Workspace(
    val id: String,
    val name: String,
    val slug: String = "",
    val role: String? = null,
    val capabilities: Set<String> = emptySet(),
    val memberCount: Int = 0,
    val ownerName: String? = null,
    val createdAt: String = "",
) {
    /** Whether the person's role grants [capability]; the server decides again on every call. */
    public fun can(capability: String): Boolean = grants(capabilities, capability)
}

internal fun grants(granted: Set<String>, capability: String): Boolean =
    granted.any { it == "*" || it == capability || (it.endsWith(".*") && capability.startsWith(it.dropLast(1))) }

/** Why a workspace cannot be worked in. Which error key means which: [stapel.workspaces.DefaultWorkspaceRefusals]. */
public sealed interface WorkspaceRefusal {
    /** The server did not let the person in. */
    public data object NotAdmitted : WorkspaceRefusal

    /** A confirmed second factor opens it. Only a key the app maps to this says so. */
    public data object SecondFactorRequired : WorkspaceRefusal

    /**
     * The membership is suspended: it exists and does not count until somebody or something lifts it.
     *
     * @property reason the server's reason key, an open set (`no_mfa`, `account_deactivated`, …); null when it gave none.
     */
    public data class Suspended(val reason: String?) : WorkspaceRefusal

    /** The workspace is gone, or the person is no longer in it. */
    public data object NotFound : WorkspaceRefusal
}

/**
 * The person's workspaces.
 *
 * @property items the workspaces, in the server's order (last used first). A workspace that suspended the person
 *   meanwhile stays, last, although the server lists it no more: it is in [unavailable] with the reason.
 * @property preferredId the choice kept on the server; null when none was made.
 * @property defaultId the installation's own workspace, when it has one.
 * @property canCreate whether the server lets this person create one.
 * @property isGuest whether the person is a guest: sent something, a member of nothing.
 * @property unavailable the listed workspaces that refused the person since the list was last [refreshed][stapel.workspaces.StapelWorkspaces.refresh].
 */
public data class WorkspaceList(
    val items: List<Workspace>,
    val preferredId: String? = null,
    val defaultId: String? = null,
    val canCreate: Boolean = false,
    val isGuest: Boolean = false,
    val unavailable: Map<String, WorkspaceRefusal> = emptyMap(),
) {
    /** The workspace [id], or null when it is not listed. */
    public fun find(id: String): Workspace? = items.firstOrNull { it.id == id }
}

/** Which workspace the app works in. */
public sealed interface ActiveWorkspaceState {
    /** Nobody is signed in. */
    public data object SignedOut : ActiveWorkspaceState

    /** Not known yet: the session or the list is being read. Workspace data waits. */
    public data object Loading : ActiveWorkspaceState

    /**
     * The app works in [workspace]; every request carries its id.
     *
     * @property workspace the workspace.
     * @property fromLink true while it was opened by a link ([stapel.workspaces.StapelWorkspaces.openFromLink]): this
     *   window only, the choice kept on the server is another.
     */
    public data class Active(val workspace: Workspace, val fromLink: Boolean = false) : ActiveWorkspaceState

    /**
     * There is no workspace to work in. Not an error: requests carry no workspace and their data is not kept.
     *
     * @property canCreate whether the server lets this person create one.
     * @property isGuest whether the person is a guest.
     */
    public data class None(val canCreate: Boolean, val isGuest: Boolean) : ActiveWorkspaceState

    /**
     * [workspace] asks for a second factor before it lets the person in. Its data is dropped and reads wait;
     * another workspace can be chosen meanwhile. After the factor is confirmed call
     * [stapel.workspaces.StapelWorkspaces.refresh].
     *
     * @property workspace the workspace.
     */
    public data class SecondFactorRequired(val workspace: Workspace) : ActiveWorkspaceState

    /**
     * The list could not be read and nothing is held to work from.
     *
     * @property error why.
     */
    public data class Failed(val error: WorkspacesError) : ActiveWorkspaceState
}

/**
 * What the person may do in the active workspace.
 *
 * @property workspaceId the workspace.
 * @property role the role key, when the server said.
 * @property capabilities what the role grants; empty while [admitted] is false.
 * @property admitted false while the workspace asks for a second factor.
 */
public data class WorkspaceAccess(
    val workspaceId: String,
    val role: String?,
    val capabilities: Set<String>,
    val admitted: Boolean = true,
) {
    /** Whether [capability] is granted; the server decides again on every call. */
    public fun can(capability: String): Boolean = admitted && grants(capabilities, capability)
}

/** What moved the app to another workspace. */
public enum class WorkspaceChangeReason {
    /** The first workspace after a sign-in or a start. */
    Started,

    /** The person picked it. */
    Selected,

    /** A link led there. */
    Link,

    /** The choice kept on the server was another than the one held on the device. */
    ServerChoice,

    /** The workspace refused the person or is gone. */
    AccessLost,

    /** The workspace asks for a second factor. */
    SecondFactorRequired,

    /** Workspaces were read again ([stapel.workspaces.StapelWorkspaces.refresh]). */
    Refreshed,

    /** The session ended or became another account's. */
    SessionEnded,
}

/**
 * The app moved from one workspace to another.
 *
 * @property from the workspace left; null when there was none.
 * @property to the workspace entered; null when there is none, or it asks for a second factor.
 * @property reason what moved it.
 */
public data class WorkspaceChange(val from: String?, val to: String?, val reason: WorkspaceChangeReason)

/** How the person stands with a workspace that is not in their list. */
public enum class WorkspaceStanding {
    /** Belongs to it. Not a promise of being let in: the server says so of a member whose second factor it still asks for. */
    Member,

    /** The membership is suspended. */
    Suspended,

    /** Invited, not accepted yet. */
    Invited,

    /** Asked to join, not answered yet. */
    Pending,

    /** The membership was taken away. */
    Revoked,

    /** A guest there. */
    Guest,

    /** The server says nothing more, or there is no such workspace. */
    Unknown,
}

/** What [stapel.workspaces.StapelWorkspaces.openFromLink] did. */
public sealed interface LinkOutcome {
    /**
     * The app works in [workspace] now; open the linked page.
     *
     * @property workspace the workspace.
     */
    public data class Opened(val workspace: Workspace) : LinkOutcome

    /** Nobody is signed in: the workspace is remembered and entered at the next sign-in. */
    public data object SignedOut : LinkOutcome

    /**
     * The person does not belong there; the active workspace did not change.
     *
     * @property standing how they stand with it, as far as the server says.
     */
    public data class NotAvailable(val standing: WorkspaceStanding) : LinkOutcome

    /**
     * While the workspace was being opened the person asked for another one, or another account took over: the
     * app is there now. Do not open the linked page.
     */
    public data object Superseded : LinkOutcome

    /**
     * The list could not be read, or the app cannot work in the workspace. The link is not remembered: open it
     * again to retry.
     *
     * @property error why.
     */
    public data class Failed(val error: WorkspacesError) : LinkOutcome
}
