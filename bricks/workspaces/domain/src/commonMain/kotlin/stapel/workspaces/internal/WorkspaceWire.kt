package stapel.workspaces.internal

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import stapel.network.ActiveWorkspace
import stapel.network.NetworkPlugin
import stapel.network.Recovery
import stapel.network.RequestContext
import stapel.result.StapelError
import stapel.wire.OperationKind
import stapel.workspaces.RefusedRequests
import stapel.workspaces.WorkspaceRefusalRule
import stapel.workspaces.model.WorkspaceRefusal

/**
 * One stay in one workspace. A new one begins with every move, refresh and session, so what a request of an
 * earlier stay brings back is told apart even when the workspace is the same.
 *
 * @property workspaceId the workspace requests name; null for none.
 * @property session which session it belongs to ([WorkspaceWire.end] begins the next).
 */
internal class Visit(val workspaceId: String?, val session: Int)

/**
 * A workspace turned the person away, as one answer said.
 *
 * @property workspaceId the workspace the refused request carried.
 * @property visit the stay the request was made in.
 * @property address the request's address; it may name a workspace other than the one carried.
 * @property certain false when the same key also refuses an action to a person who is let in.
 */
internal class Refused(val workspaceId: String, val kind: WorkspaceRefusal, val visit: Visit, val address: String = "", val certain: Boolean = true)

/**
 * The wire's side of the active workspace: the id `WorkspaceHeaderPlugin` sends, and what answers said about
 * it. Holds no logic, so the network pipeline needs nothing of the library that decides ([WorkspacesEngine]).
 */
internal class WorkspaceWire : ActiveWorkspace {
    private val now = MutableStateFlow(Visit(null, 0))

    val visit: Visit get() = now.value

    val refusals: Channel<Refused> = Channel(Channel.UNLIMITED)

    override fun current(): String? = visit.workspaceId

    /** Requests name [workspaceId] from now on; nothing when [session] is over, so a move under way cannot bring it back. */
    fun enter(workspaceId: String?, session: Int): Unit = now.update { if (it.session == session) Visit(workspaceId, session) else it }

    /** The session is over: requests name no workspace. Answers the number of the next one. */
    fun end(): Int = now.updateAndGet { Visit(null, it.session + 1) }.session

    /** The same workspace, given another chance: what was refused before does not count. */
    fun renew(): Unit = now.update { Visit(it.workspaceId, it.session) }
}

/**
 * Watches every failed answer for "you are not let into this workspace". It changes no call: the caller gets
 * its error, and the library moves the app out of the workspace. A 401 is the session's and says nothing here.
 *
 * @param header the workspace header; what a refused request carried in it is the workspace refused.
 * @param rules what each error key means.
 */
internal class WorkspaceAccessPlugin(
    private val wire: WorkspaceWire,
    private val header: String,
    private val rules: Map<String, WorkspaceRefusalRule>,
) : NetworkPlugin {
    override val id: String = "workspaces.access"

    // After the header plugin (300), and after sign-in and step-up have had their say.
    override val order: Int get() = 310

    override suspend fun begin(context: RequestContext) {
        context.attributes[id] = wire.visit
    }

    override suspend fun recover(context: RequestContext, error: StapelError): Recovery {
        val sent = context.header(header) ?: return Recovery.Pass
        val visit = context.attributes[id] as? Visit ?: return Recovery.Pass
        val rule = rules[error.code.value] ?: return Recovery.Pass
        // An operation on a workspace is refused by that one, which need not be the one the request carried.
        val byAddress = rule.about == RefusedRequests.Addressed || WORKSPACE_IN_PATH in context.operation.path
        if (byAddress && !names(context.url, sent)) return Recovery.Pass
        val kind = rule.outcome(error.params) ?: return Recovery.Pass
        val certain = rule.about != RefusedRequests.Reads || context.operation.kind == OperationKind.Query
        wire.refusals.trySend(Refused(sent, kind, visit, context.url, certain))
        return Recovery.Pass
    }

    private companion object {
        const val WORKSPACE_IN_PATH = "{workspace_id}"
    }
}

/** Whether [url] names the workspace [workspaceId] as a path segment or a query value. */
internal fun names(url: String, workspaceId: String): Boolean = url.split('/', '?', '&', '=').any { it == workspaceId }
