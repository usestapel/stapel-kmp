package stapel.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import stapel.wire.CallWorkspace
import stapel.wire.DeferredWrite

/**
 * Names the workspace (organisation, tenant) the app has selected, or null when none is. Read once per
 * call, when it is made, so a switch takes effect on the next call. The app binds one and installs
 * `workspaceHeaderModule()`; nothing is sent otherwise.
 */
public fun interface ActiveWorkspace {
    /** The selected workspace id, or null for no selection (the header is then not sent). */
    public fun current(): String?
}

/** Runs [send], every request of it, as work of the workspace this write was made in. */
public suspend fun <T> DeferredWrite.deliver(send: suspend () -> T): T = withContext(CallWorkspace(workspaceId)) { send() }

/**
 * Sets the workspace-selection header ([headerName]). Which workspace a call is about is settled once, when
 * the call is made, and kept for every attempt, "none" included: a switch while the call waits for a
 * credential or between two attempts does not reach it. In this order: the header the call itself carries,
 * the [CallWorkspace] it was made in, [workspace].
 *
 * The header goes only to [origins]: a call to any other origin never gets the workspace id. `workspaceHeaderModule()` passes the environment's own endpoints.
 */
public class WorkspaceHeaderPlugin(
    private val workspace: ActiveWorkspace,
    private val origins: CredentialOrigins,
    @Suppress("StapelCredentialHeader") // the name only; begin() asks the origins before setting it
    private val headerName: String = DEFAULT_HEADER,
) : NetworkPlugin {
    override val id: String = "network.workspace"

    override val order: Int get() = 300

    override suspend fun begin(context: RequestContext) {
        val made = currentCoroutineContext()[CallWorkspace]
        val named = if (made != null) made.id else workspace.current()
        if (origins.target(context.url) == null || context.header(headerName) != null) return
        named?.takeIf { it.isNotBlank() }?.let { context.setHeader(headerName, it) }
    }

    /** Holder of [DEFAULT_HEADER]. */
    public companion object {
        /** The header's default name. */
        @Suppress("StapelCredentialHeader") // the public name of the header; nothing is sent here
        public const val DEFAULT_HEADER: String = WORKSPACE_HEADER
    }
}
