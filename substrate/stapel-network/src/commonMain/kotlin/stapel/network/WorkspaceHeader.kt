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
 * [allowedOrigins] (`scheme://host[:port]`, compared case-insensitively) limits the header to those origins: a
 * call to any other host (an absolute URL a future caller passes) never carries the workspace id. Null = no
 * limit; `workspaceHeaderModule()` always passes the environment's own endpoints.
 */
public class WorkspaceHeaderPlugin(
    private val workspace: ActiveWorkspace,
    private val headerName: String = DEFAULT_HEADER,
    allowedOrigins: Set<String>? = null,
) : NetworkPlugin {
    private val origins: Set<String>? = allowedOrigins?.mapTo(HashSet()) { it.trimEnd('/').lowercase() }

    override val id: String = "network.workspace"

    override val order: Int get() = 300

    override suspend fun decorate(context: RequestContext) {
        if (context.header(headerName) != null) return
        if (origins != null && originOf(context.url) !in origins) return
        workspace.current()?.takeIf { it.isNotBlank() }?.let { context.setHeader(headerName, it) }
    }

    private fun originOf(url: String): String {
        val scheme = url.substringBefore("://", "")
        val authority = url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
        return "$scheme://$authority".lowercase()
    }

    /** Holder of [DEFAULT_HEADER]. */
    public companion object {
        /** The header's default name. */
        public const val DEFAULT_HEADER: String = "X-Workspace-Id"
    }
}
