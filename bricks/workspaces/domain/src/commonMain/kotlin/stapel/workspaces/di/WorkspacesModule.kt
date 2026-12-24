package stapel.workspaces.di

import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.cache.ManagedStapelCache
import stapel.cache.WorkspacePartitions
import stapel.di.StapelQualifiers
import stapel.di.contribute
import stapel.di.requiresSession
import stapel.mvi.PresenterContext
import stapel.network.ActiveWorkspace
import stapel.network.NetworkPlugin
import stapel.network.WorkspaceHeaderPlugin
import stapel.network.di.workspaceHeaderModule
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.session.SessionManager
import stapel.wire.ApiTransport
import stapel.workspaces.DefaultWorkspaceRefusals
import stapel.workspaces.StapelWorkspaces
import stapel.workspaces.WorkspaceRefusalRule
import stapel.workspaces.api.WorkspacesApi
import stapel.workspaces.api.WorkspacesApiClient
import stapel.workspaces.internal.WorkspaceAccessPlugin
import stapel.workspaces.internal.WorkspaceWire
import stapel.workspaces.internal.WorkspacesEngine
import stapel.workspaces.presentation.WorkspacesPresenter

/** Bricks whose cached data belongs to the person whatever the workspace: the sign-in and the profile. */
public val DefaultAccountWide: Set<String> = setOf("auth", "profiles")

/**
 * The workspaces library's Koin module: [WorkspacesApi], [StapelWorkspaces] and [WorkspacesPresenter] (a
 * factory taking a [PresenterContext]). Starts with the app and follows its session.
 *
 * With it every request to the app's own endpoints carries the active workspace (`workspaceHeaderModule()`,
 * whose [ActiveWorkspace] is bound here: an app that bound its own removes it), and user-scoped cache entries
 * are kept per workspace ([WorkspacePartitions]).
 *
 * Needs `runtimeModule()`, `networkModule()`, `sessionModule()`, `cacheModule()` and the app's one cache
 * session binding.
 *
 * @param accountWide brick keys whose cached data stays with the account; see [DefaultAccountWide].
 * @param headerName the header naming the workspace.
 * @param extraOrigins origins besides the environment's endpoints that get the header.
 * @param refusals error keys of the app's own backend that say how the active workspace refuses the person, added to
 *   [DefaultWorkspaceRefusals]; a key given here replaces the default's rule.
 */
public fun workspacesModule(
    accountWide: Set<String> = DefaultAccountWide,
    @Suppress("StapelCredentialHeader") // the name only; the header plugin asks the origins before sending it
    headerName: String = WorkspaceHeaderPlugin.DEFAULT_HEADER,
    extraOrigins: Set<String> = emptySet(),
    refusals: Map<String, WorkspaceRefusalRule> = emptyMap(),
): Module = module {
    includes(workspaceHeaderModule(headerName, extraOrigins))
    single { WorkspaceWire() }
    single<ActiveWorkspace> { get<WorkspaceWire>() }
    contribute<NetworkPlugin>("workspaces.access") { WorkspaceAccessPlugin(get(), headerName, DefaultWorkspaceRefusals + refusals) }
    // The list itself is the account's: it is what names the workspace.
    single { WorkspacePartitions(accountWide + "workspaces") }
    single<WorkspacesApi> { WorkspacesApiClient(get<ApiTransport>()) }
    requiresSession("stapel-workspaces")
    single<StapelWorkspaces>(createdAtStart = true) {
        val sessions = get<SessionManager>()
        WorkspacesEngine(
            get(), get<ManagedStapelCache>(), get(), sessions.state, sessions::registerLogoutHook,
            get(StapelQualifiers.AppScope), getOrNull<StapelLogger>() ?: NoopLogger,
        )
    }
    factory { (ctx: PresenterContext) -> WorkspacesPresenter(get(), ctx) }
}
