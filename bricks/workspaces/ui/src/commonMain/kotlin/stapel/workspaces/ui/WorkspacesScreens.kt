package stapel.workspaces.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.workspaces.presentation.WorkspacesIntent
import stapel.workspaces.presentation.WorkspacesState

/**
 * What a workspace screen asks of whoever shows it.
 *
 * @property onIntent an intent of the presenter.
 * @property onChoose opens the list to pick from.
 * @property onCreate opens the form of a new workspace; null when creating is not offered.
 * @property onSecondFactor starts the app's second-factor step; null when the app has none, then a retry is offered.
 */
public class WorkspacesActions(
    public val onIntent: (WorkspacesIntent) -> Unit,
    public val onChoose: () -> Unit = {},
    public val onCreate: (() -> Unit)? = null,
    public val onSecondFactor: (() -> Unit)? = null,
)

/**
 * The screen table: every workspace screen as a stateless composable of the presenter's state and
 * callbacks. A project replaces one by delegation:
 * `object MyScreens : WorkspacesScreens by DefaultWorkspacesScreens { … }`.
 */
@Stable
public interface WorkspacesScreens {
    /** The control of a top bar: the current workspace, opening the list. */
    @Composable
    public fun Switcher(state: WorkspacesState, actions: WorkspacesActions)

    /** The list to pick from, over the page: a sheet on a phone, a dialog elsewhere. */
    @Composable
    public fun Picker(state: WorkspacesState, actions: WorkspacesActions, onDismiss: () -> Unit)

    /** The list as a page. */
    @Composable
    public fun Page(state: WorkspacesState, actions: WorkspacesActions)

    /** The form of a new workspace. */
    @Composable
    public fun Create(state: WorkspacesState, onIntent: (WorkspacesIntent) -> Unit, onDismiss: () -> Unit)

    /** What stands in place of a workspace's content while there is none to work in ([WorkspacesState.active] says why). */
    @Composable
    public fun Blocked(state: WorkspacesState, actions: WorkspacesActions)
}

/** This library's screens. */
public object DefaultWorkspacesScreens : WorkspacesScreens {
    /** [WorkspaceChip]. */
    @Composable
    override fun Switcher(state: WorkspacesState, actions: WorkspacesActions) {
        WorkspaceChip(state, actions)
    }

    /** [WorkspacePicker]. */
    @Composable
    override fun Picker(state: WorkspacesState, actions: WorkspacesActions, onDismiss: () -> Unit) {
        WorkspacePicker(state, actions, onDismiss)
    }

    /** [WorkspacesPageScreen]. */
    @Composable
    override fun Page(state: WorkspacesState, actions: WorkspacesActions) {
        WorkspacesPageScreen(state, actions)
    }

    /** [CreateWorkspaceDialog]. */
    @Composable
    override fun Create(state: WorkspacesState, onIntent: (WorkspacesIntent) -> Unit, onDismiss: () -> Unit) {
        CreateWorkspaceDialog(state, onIntent, onDismiss)
    }

    /** [WorkspaceBlockedScreen]. */
    @Composable
    override fun Blocked(state: WorkspacesState, actions: WorkspacesActions) {
        WorkspaceBlockedScreen(state, actions)
    }
}

/** The screen table the bindings draw through; [DefaultWorkspacesScreens] unless a project provides its own. */
public val LocalWorkspacesScreens: ProvidableCompositionLocal<WorkspacesScreens> = staticCompositionLocalOf { DefaultWorkspacesScreens }

/** Stable test tags of the default screens. */
public object WorkspacesTestTags {
    /** The control in the top bar. */
    public const val SWITCHER: String = "workspaces.switcher"

    /** The list over the page. */
    public const val PICKER: String = "workspaces.picker"

    /** The list page root. */
    public const val PAGE: String = "workspaces.page"

    /** The screen in place of the content. */
    public const val BLOCKED: String = "workspaces.blocked"

    /** Opens the form of a new workspace. */
    public const val CREATE: String = "workspaces.create"

    /** The form of a new workspace. */
    public const val CREATE_DIALOG: String = "workspaces.create.dialog"

    /** The name field of the form. */
    public const val CREATE_NAME: String = "workspaces.create.name"

    /** Sends the form. */
    public const val CREATE_SUBMIT: String = "workspaces.create.submit"

    /** Starts the second factor. */
    public const val SECOND_FACTOR: String = "workspaces.second_factor"

    /** Opens the list from the screen in place of the content. */
    public const val CHOOSE_ANOTHER: String = "workspaces.choose_another"

    /** "Retry" where a workspace did not let the person in. */
    public const val RETRY: String = "workspaces.retry"

    /** A failed read or a refused action. */
    public const val ERROR: String = "workspaces.error"

    /** The row of the workspace [id]. */
    public fun item(id: String): String = "workspaces.item.$id"
}
