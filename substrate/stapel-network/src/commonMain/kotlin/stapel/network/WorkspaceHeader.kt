package stapel.network

/**
 * Names the workspace (organisation, tenant) the app has selected, or null when none is. Read on every
 * request, so a switch takes effect on the next call. The app binds one and installs
 * `workspaceHeaderModule()`; nothing is sent otherwise.
 */
public fun interface ActiveWorkspace {
    /** The selected workspace id, or null for no selection (the header is then not sent). */
    public fun current(): String?
}

/**
 * Sets the workspace-selection header ([headerName]) from [workspace] before every attempt, unless the call
 * already carries that header (an explicit per-call value wins) or there is no selection.
 *
 * The header goes only to [origins]: a call to any other origin never gets the workspace id. `workspaceHeaderModule()` passes the environment's own endpoints.
 */
public class WorkspaceHeaderPlugin(
    private val workspace: ActiveWorkspace,
    private val origins: CredentialOrigins,
    @Suppress("StapelCredentialHeader") // the name only; decorate() asks the origins before sending it
    private val headerName: String = DEFAULT_HEADER,
) : NetworkPlugin {
    override val id: String = "network.workspace"

    override val order: Int get() = 300

    override suspend fun decorate(context: RequestContext) {
        if (origins.target(context.url) == null) return
        if (context.header(headerName) != null) return
        workspace.current()?.takeIf { it.isNotBlank() }?.let { context.setHeader(headerName, it) }
    }

    /** Holder of [DEFAULT_HEADER]. */
    public companion object {
        /** The header's default name. */
        @Suppress("StapelCredentialHeader") // the public name of the header; nothing is sent here
        public const val DEFAULT_HEADER: String = WORKSPACE_HEADER
    }
}
