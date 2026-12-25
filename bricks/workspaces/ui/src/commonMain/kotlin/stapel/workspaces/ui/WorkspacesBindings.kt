package stapel.workspaces.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.CollectEffects
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.workspaces.StapelWorkspaces
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.presentation.WorkspacesIntent
import stapel.workspaces.presentation.WorkspacesPresenter
import stapel.workspaces.presentation.WorkspacesState
import kotlin.reflect.KClass

/** Creates [WorkspacesPresenter] for `rememberPresenter` from one [StapelWorkspaces]; other types go to [next]. */
public class WorkspacesPresenterFactory(private val workspaces: StapelWorkspaces, private val next: PresenterFactory? = null) : PresenterFactory {
    /** The presenter of [type], or [next]'s for any other type. */
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = when (type) {
        WorkspacesPresenter::class -> WorkspacesPresenter(workspaces, context)
        else -> next?.create(type, context, args) ?: error("WorkspacesPresenterFactory cannot create ${type.simpleName}")
    } as P
}

/** Provides a [WorkspacesPresenterFactory] over [workspaces] (chained to the factory already provided) to [content]. */
@Composable
public fun ProvideWorkspacesPresenters(workspaces: StapelWorkspaces, content: @Composable () -> Unit) {
    val outer = LocalPresenterFactory.current
    val factory = remember(workspaces, outer) { WorkspacesPresenterFactory(workspaces, outer) }
    CompositionLocalProvider(LocalPresenterFactory provides factory, content = content)
}

/**
 * The presenter's state with the list and the form over [content]: both close once the app is in the
 * workspace picked or created.
 */
@Composable
private fun Workspaces(
    workspaces: StapelWorkspaces,
    create: Boolean,
    onSecondFactor: (() -> Unit)?,
    content: @Composable (WorkspacesState, WorkspacesActions) -> Unit,
) {
    ProvideWorkspacesPresenters(workspaces) {
        val presenter = rememberPresenter<WorkspacesPresenter>()
        val state by presenter.collectState()
        var picking by rememberSaveable { mutableStateOf(false) }
        var naming by rememberSaveable { mutableStateOf(false) }
        presenter.CollectEffects {
            picking = false
            naming = false
        }
        val screens = LocalWorkspacesScreens.current
        val actions = WorkspacesActions(
            onIntent = presenter::dispatch,
            onChoose = { picking = true },
            onCreate = if (create && state.list?.canCreate == true) {
                {
                    picking = false
                    presenter.dispatch(WorkspacesIntent.DismissError)
                    naming = true
                }
            } else {
                null
            },
            onSecondFactor = onSecondFactor,
        )
        content(state, actions)
        fun close() {
            picking = false
            naming = false
            presenter.dispatch(WorkspacesIntent.DismissError)
        }
        if (picking) screens.Picker(state, actions, ::close)
        if (naming) screens.Create(state, presenter::dispatch, ::close)
    }
}

/**
 * The switcher bound to [workspaces], for a top bar or a host's own place.
 *
 * @param create whether "create workspace" is offered (to those the server lets create one).
 * @param onSecondFactor starts the app's second-factor step; see [WorkspaceGate].
 * @param hideSingle draws no switcher while the person works in the only workspace they have.
 */
@Composable
public fun WorkspaceSwitcher(
    workspaces: StapelWorkspaces,
    create: Boolean = false,
    onSecondFactor: (() -> Unit)? = null,
    hideSingle: Boolean = false,
) {
    Workspaces(workspaces, create, onSecondFactor) { state, actions ->
        val single = hideSingle && state.active is ActiveWorkspaceState.Active && state.list?.items?.size == 1
        if (!single) LocalWorkspacesScreens.current.Switcher(state, actions)
    }
}

/** `workspaces.list` bound to [workspaces]; the parameters are [WorkspaceSwitcher]'s. */
@Composable
public fun WorkspacesPage(workspaces: StapelWorkspaces, create: Boolean = false, onSecondFactor: (() -> Unit)? = null) {
    Workspaces(workspaces, create, onSecondFactor) { state, actions -> LocalWorkspacesScreens.current.Page(state, actions) }
}

/**
 * [content] while the app works in a workspace (or nobody is signed in), and otherwise the reason it does
 * not: the list is read or failed, there is no workspace, the workspace asks for a second factor. A host wraps
 * the screens that need a workspace; the library wraps nothing itself.
 *
 * @param create as in [WorkspaceSwitcher].
 * @param onSecondFactor starts the app's second-factor step; when it is confirmed the app calls
 *   [StapelWorkspaces.refresh]. Null offers a retry instead.
 * @param none the host's own screen for "no workspace"; null draws [WorkspacesScreens.Blocked].
 */
@Composable
public fun WorkspaceGate(
    workspaces: StapelWorkspaces,
    create: Boolean = false,
    onSecondFactor: (() -> Unit)? = null,
    none: (@Composable (ActiveWorkspaceState.None) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Workspaces(workspaces, create, onSecondFactor) { state, actions ->
        when (val active = state.active) {
            is ActiveWorkspaceState.Active, ActiveWorkspaceState.SignedOut -> content()
            is ActiveWorkspaceState.None -> if (none != null) none(active) else LocalWorkspacesScreens.current.Blocked(state, actions)
            else -> LocalWorkspacesScreens.current.Blocked(state, actions)
        }
    }
}
