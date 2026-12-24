package stapel.workspaces.internal

import kotlinx.coroutines.channels.Channel
import stapel.network.ActiveWorkspace
import stapel.network.NetworkPlugin
import stapel.network.Recovery
import stapel.network.RequestContext
import stapel.result.StapelError
import stapel.workspaces.model.WorkspaceRefusal
import kotlin.concurrent.Volatile

/** A workspace turned the person away, as one answer said. */
internal class Refused(val workspaceId: String, val kind: WorkspaceRefusal)

/**
 * The wire's side of the active workspace: the id `WorkspaceHeaderPlugin` sends, and what answers said about
 * it. Holds no logic, so the network pipeline needs nothing of the library that decides ([WorkspacesEngine]).
 */
internal class WorkspaceWire : ActiveWorkspace {
    @Volatile
    var id: String? = null

    val refusals: Channel<Refused> = Channel(Channel.UNLIMITED)

    override fun current(): String? = id
}

/**
 * Watches every failed answer for "you are not let into this workspace". It changes no call: the caller gets
 * its error, and the library moves the app out of the workspace. A 401 is the session's and says nothing here.
 *
 * @param header the workspace header; what a refused request carried in it is the workspace refused.
 */
internal class WorkspaceAccessPlugin(private val wire: WorkspaceWire, private val header: String) : NetworkPlugin {
    override val id: String = "workspaces.access"

    // After the header plugin (300), and after sign-in and step-up have had their say.
    override val order: Int get() = 310

    override suspend fun recover(context: RequestContext, error: StapelError): Recovery {
        val sent = context.header(header) ?: return Recovery.Pass
        val kind = when (error.code.value) {
            NOT_ADMITTED -> if (error.params["reason"] == SECOND_FACTOR) WorkspaceRefusal.SecondFactorRequired else WorkspaceRefusal.NotAdmitted
            // "Not found" is about the workspace the address names, which need not be the active one.
            NOT_FOUND -> WorkspaceRefusal.NotFound.takeIf { names(context.url, sent) }
            else -> null
        }
        if (kind != null) wire.refusals.trySend(Refused(sent, kind))
        return Recovery.Pass
    }

    private fun names(url: String, workspaceId: String): Boolean = url.split('/', '?', '&', '=').any { it == workspaceId }

    companion object {
        const val NOT_ADMITTED = "error.403.space_not_admitted"
        const val NOT_FOUND = "error.404.workspace_not_found"
        const val SECOND_FACTOR = "second_factor_required"
    }
}
