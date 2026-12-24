package stapel.workspaces.presentation

import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.workspaces.StapelWorkspaces
import stapel.workspaces.error.WorkspacesError
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.Workspace
import stapel.workspaces.model.WorkspaceList

/**
 * State of [WorkspacesPresenter].
 *
 * @property active which workspace the app works in.
 * @property list the person's workspaces, once read.
 * @property loading true until the first read settled.
 * @property loadError why the list could not be read; null while [list] can be shown.
 * @property switchingTo the workspace a pick is moving to.
 * @property creating a workspace is being created.
 * @property error why the last pick or creation was refused.
 */
public data class WorkspacesState(
    val active: ActiveWorkspaceState = ActiveWorkspaceState.Loading,
    val list: WorkspaceList? = null,
    val loading: Boolean = true,
    val loadError: WorkspacesError? = null,
    val switchingTo: String? = null,
    val creating: Boolean = false,
    val error: WorkspacesError? = null,
) {
    /** The workspace the app works in, one that asks for a second factor included. */
    val current: Workspace?
        get() = when (active) {
            is ActiveWorkspaceState.Active -> active.workspace
            is ActiveWorkspaceState.SecondFactorRequired -> active.workspace
            else -> null
        }
}

/** Intents of [WorkspacesPresenter]. */
public sealed interface WorkspacesIntent {
    /** Moves to a workspace and keeps the choice on the server. */
    public data class Select(
        /** The workspace. */
        val id: String,
    ) : WorkspacesIntent

    /** Creates a workspace and moves into it. */
    public data class Create(
        /** Its name; a blank one is ignored. */
        val name: String,
    ) : WorkspacesIntent

    /** Reads the workspaces again. */
    public data object Refresh : WorkspacesIntent

    /** Forgets the last refusal. */
    public data object DismissError : WorkspacesIntent
}

/** One-shot effects of [WorkspacesPresenter]. */
public sealed interface WorkspacesEffect {
    /** The app works in [workspace] now, because the person picked or created it. */
    public data class Entered(
        /** The workspace. */
        val workspace: Workspace,
    ) : WorkspacesEffect
}

/** The switcher and the list page: which workspace is active, the others, moving between them, creating one. */
public class WorkspacesPresenter(private val workspaces: StapelWorkspaces, context: PresenterContext) :
    Presenter<WorkspacesState, WorkspacesIntent, WorkspacesEffect>(
        WorkspacesState(workspaces.active.value).with(workspaces.list.value),
        context,
    ) {

    init {
        launch("active") { workspaces.active.collect { reduce { copy(active = it) } } }
        launch("list") { workspaces.list.collect { reduce { with(it) } } }
    }

    override suspend fun handle(intent: WorkspacesIntent) {
        when (intent) {
            is WorkspacesIntent.Select -> launch(ACT) {
                reduce { copy(switchingTo = intent.id, error = null) }
                val moved = workspaces.select(intent.id)
                reduce { copy(switchingTo = null) }
                settle(moved)
            }
            is WorkspacesIntent.Create -> if (intent.name.isNotBlank() && !state.value.creating) {
                launch(CREATE) {
                    reduce { copy(creating = true, error = null) }
                    val made = workspaces.create(intent.name)
                    reduce { copy(creating = false) }
                    settle(made)
                }
            }
            WorkspacesIntent.Refresh -> launch(ACT) {
                reduce { copy(error = null) }
                workspaces.refresh()
            }
            WorkspacesIntent.DismissError -> reduce { copy(error = null) }
        }
    }

    private suspend fun settle(result: StapelResult<Workspace, WorkspacesError>) {
        when (result) {
            is StapelResult.Ok -> emit(WorkspacesEffect.Entered(result.value))
            is StapelResult.Err -> reduce { copy(error = result.error) }
        }
    }

    private companion object {
        const val ACT = "act"
        const val CREATE = "create"
    }
}

private fun WorkspacesState.with(read: Resource<WorkspaceList>): WorkspacesState = when (read) {
    Resource.Loading -> copy(list = null, loading = true, loadError = null)
    is Resource.Ready -> copy(list = read.data, loading = false, loadError = null)
    is Resource.Failed -> copy(list = null, loading = false, loadError = WorkspacesError.of(read.error))
}
