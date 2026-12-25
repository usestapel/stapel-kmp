package stapel.workspaces.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiStrings
import stapel.runtime.Untracked
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.PaneMeasure
import stapel.ui.StapelAvatar
import stapel.ui.StapelButton
import stapel.ui.StapelChip
import stapel.ui.StapelDialog
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelListItem
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.TrackedAction
import stapel.ui.skin.AvatarSize
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.DialogActionsLayout
import stapel.ui.stapelPlural
import stapel.ui.stapelString
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.Workspace
import stapel.workspaces.model.WorkspaceRefusal
import stapel.workspaces.presentation.WorkspacesIntent
import stapel.workspaces.presentation.WorkspacesState

/** A long workspace name never pushes the rest of a phone's top bar away. */
private val ChipMaxWidth = 240.dp

/** Longer names are cut: a chip wraps its label, and a top bar has one line for it. */
private const val CHIP_NAME_LENGTH = 22

private const val OPENS_LIST = "opens the list of workspaces; the pick is recorded"

/**
 * The current workspace as a chip that opens the list. After a failed read it says so and reads again; while
 * the list is read it waits; without a workspace it offers the list when there is something to do there, and
 * is absent otherwise.
 */
@Composable
public fun WorkspaceChip(state: WorkspacesState, actions: WorkspacesActions, modifier: Modifier = Modifier) {
    val bounded = modifier.widthIn(max = ChipMaxWidth)
    val current = state.current
    when {
        current != null -> {
            val name = stapelString(WorkspacesStrings.SwitcherLabel) + ": " + current.name
            StapelChip(
                shortened(current.name), bounded.describedAs(name),
                onClick = actions.onChoose,
                leadingIcon = if (state.active is ActiveWorkspaceState.SecondFactorRequired) StapelIconIds.Lock else StapelIconIds.ChevronDown,
                testTag = WorkspacesTestTags.SWITCHER,
                event = Untracked(OPENS_LIST),
            )
        }
        state.loadError != null -> StapelChip(
            stapelString(CoreUiStrings.Retry), bounded.describedAs(stapelString(WorkspacesStrings.SwitcherFailed)),
            onClick = { actions.onIntent(WorkspacesIntent.Refresh) },
            leadingIcon = StapelIconIds.Refresh,
            testTag = WorkspacesTestTags.SWITCHER,
            event = WorkspacesUiEvents.Retried,
        )
        state.active == ActiveWorkspaceState.Loading -> StapelChip(
            stapelString(WorkspacesStrings.Title), bounded.describedAs(stapelString(WorkspacesStrings.Loading)),
            onClick = actions.onChoose,
            enabled = false,
            testTag = WorkspacesTestTags.SWITCHER,
            event = Untracked(OPENS_LIST),
        )
        state.active is ActiveWorkspaceState.None && (actions.onCreate != null || !state.list?.items.isNullOrEmpty()) -> StapelChip(
            stapelString(WorkspacesStrings.Title), bounded,
            onClick = actions.onChoose,
            leadingIcon = StapelIconIds.ChevronDown,
            testTag = WorkspacesTestTags.SWITCHER,
            event = Untracked(OPENS_LIST),
        )
    }
}

private fun Modifier.describedAs(text: String): Modifier = semantics { contentDescription = text }

/** The start of [name] with an ellipsis when it is too long; never half of a surrogate pair. */
internal fun shortened(name: String): String {
    if (name.length <= CHIP_NAME_LENGTH) return name
    val end = if (name[CHIP_NAME_LENGTH - 1].isHighSurrogate()) CHIP_NAME_LENGTH - 1 else CHIP_NAME_LENGTH
    return name.take(end).trimEnd() + "…"
}

/** The list to pick from as a dialog. */
@Composable
public fun WorkspacePicker(state: WorkspacesState, actions: WorkspacesActions, onDismiss: () -> Unit) {
    StapelDialog(onDismiss, title = stapelString(WorkspacesStrings.Title), testTag = WorkspacesTestTags.PICKER, scrollContent = true) {
        WorkspaceRows(state, actions)
    }
}

/** The list as a page (`workspaces.list`). */
@Composable
public fun WorkspacesPageScreen(state: WorkspacesState, actions: WorkspacesActions, modifier: Modifier = Modifier) {
    StapelPage(modifier.testTag(WorkspacesTestTags.PAGE), measure = PaneMeasure.Reading) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            StapelScreenTitle(stapelString(WorkspacesStrings.Title))
            WorkspaceRows(state, actions)
        }
    }
}

/** The workspaces with the active one marked, the refusal of the last action, and "create" where it is offered. */
@Composable
private fun WorkspaceRows(state: WorkspacesState, actions: WorkspacesActions) {
    val list = state.list
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        state.error?.let { ErrorState(it, onDismiss = { actions.onIntent(WorkspacesIntent.DismissError) }, testTag = WorkspacesTestTags.ERROR) }
        when {
            list == null && state.loadError != null -> LoadFailure(state, actions)
            list == null -> StapelProgress(modifier = Modifier.fillMaxWidth(), label = stapelString(WorkspacesStrings.Loading))
            list.items.isEmpty() -> NoWorkspace(state, actions)
            else -> {
                for (workspace in list.items) {
                    WorkspaceRow(workspace, state, list.unavailable[workspace.id]) { actions.onIntent(WorkspacesIntent.Select(workspace.id)) }
                }
                actions.onCreate?.let {
                    StapelButton(
                        stapelString(WorkspacesStrings.Create), it,
                        variant = ButtonVariant.Secondary, leadingIcon = StapelIconIds.Plus, fillWidth = true,
                        testTag = WorkspacesTestTags.CREATE, event = Untracked("opens the form; sending it is recorded"),
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceRow(workspace: Workspace, state: WorkspacesState, refused: WorkspaceRefusal?, onPick: () -> Unit) {
    val here = workspace.id == state.current?.id
    val role = workspace.role?.let { key -> WorkspacesStrings.role(key)?.let { stapelString(it) } ?: key }
    StapelListItem(
        workspace.name,
        supporting = when (refused) {
            null -> listOfNotNull(role, stapelPlural(WorkspacesStrings.Members, workspace.memberCount.toLong())).joinToString(" · ")
            WorkspaceRefusal.SecondFactorRequired -> stapelString(WorkspacesStrings.AsksSecondFactor)
            is WorkspaceRefusal.Suspended -> stapelString(WorkspacesStrings.suspended(refused.reason))
            WorkspaceRefusal.NotAdmitted, WorkspaceRefusal.NotFound -> stapelString(WorkspacesStrings.NoAccess)
        },
        leading = { StapelAvatar(workspace.name, size = AvatarSize.Small) },
        trailing = when {
            state.switchingTo == workspace.id -> ({ StapelProgress() })
            here -> ({ StapelIconView(StapelIconIds.Check, contentDescription = null) })
            else -> null
        },
        onClick = onPick,
        selected = here,
        enabled = state.switchingTo == null,
        testTag = WorkspacesTestTags.item(workspace.id),
        event = WorkspacesUiEvents.WorkspaceSelected,
    )
}

/** The form of a new workspace: its name. */
@Composable
public fun CreateWorkspaceDialog(state: WorkspacesState, onIntent: (WorkspacesIntent) -> Unit, onDismiss: () -> Unit) {
    val name = rememberTextFieldState()
    val blank = name.text.isBlank()
    val submit = { onIntent(WorkspacesIntent.Create(name.text.toString())) }
    StapelDialog(
        onDismiss,
        title = stapelString(WorkspacesStrings.CreateTitle),
        dismissible = !state.creating,
        testTag = WorkspacesTestTags.CREATE_DIALOG,
        scrollContent = true,
        actionsLayout = DialogActionsLayout.Stacked,
        actions = listOf(
            ButtonSpec(
                stapelString(WorkspacesStrings.CreateSubmit), submit,
                loading = state.creating, gatedReason = if (blank) stapelString(WorkspacesStrings.CreateNoName) else null,
                testTag = WorkspacesTestTags.CREATE_SUBMIT, event = WorkspacesUiEvents.CreateSubmitted,
            ),
            ButtonSpec(
                stapelString(CoreUiStrings.Cancel), onDismiss,
                variant = ButtonVariant.Secondary, enabled = !state.creating, event = Untracked("closes the form without sending it"),
            ),
        ),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            StapelTextField(
                name, stapelString(WorkspacesStrings.CreateName), Modifier.fillMaxWidth(),
                placeholder = stapelString(WorkspacesStrings.CreateNamePlaceholder), enabled = !state.creating,
                imeAction = ImeAction.Done, onImeAction = { if (!blank && !state.creating) submit() }, testTag = WorkspacesTestTags.CREATE_NAME,
            )
            state.error?.let { ErrorState(it, testTag = WorkspacesTestTags.ERROR) }
        }
    }
}

/** What stands in place of the content while there is no workspace to work in; nothing in an active one or signed out. */
@Composable
public fun WorkspaceBlockedScreen(state: WorkspacesState, actions: WorkspacesActions, modifier: Modifier = Modifier) {
    when (state.active) {
        ActiveWorkspaceState.SignedOut, is ActiveWorkspaceState.Active -> return
        else -> Unit
    }
    StapelPage(modifier.testTag(WorkspacesTestTags.BLOCKED), measure = PaneMeasure.Reading) {
        when (state.active) {
            is ActiveWorkspaceState.Failed -> LoadFailure(state, actions)
            is ActiveWorkspaceState.None -> NoWorkspace(state, actions)
            is ActiveWorkspaceState.SecondFactorRequired -> SecondFactor(state, actions)
            else -> StapelProgress(modifier = Modifier.fillMaxWidth(), label = stapelString(WorkspacesStrings.Loading))
        }
    }
}

@Composable
private fun LoadFailure(state: WorkspacesState, actions: WorkspacesActions) {
    val error = state.loadError ?: (state.active as? ActiveWorkspaceState.Failed)?.error ?: return
    ErrorState(
        error,
        retry = TrackedAction({ actions.onIntent(WorkspacesIntent.Refresh) }, WorkspacesUiEvents.Retried),
        testTag = WorkspacesTestTags.ERROR,
    )
}

@Composable
private fun NoWorkspace(state: WorkspacesState, actions: WorkspacesActions) {
    val none = state.active as? ActiveWorkspaceState.None
    val create = actions.onCreate
    // Listed, but every one of them refused: there is a list to look at and to try again.
    val refused = none != null && !state.list?.items.isNullOrEmpty()
    val suspended = state.list?.takeIf { none != null }?.unavailable?.values?.firstNotNullOfOrNull { it as? WorkspaceRefusal.Suspended }
    val reason = suspended?.let { WorkspacesStrings.suspended(it.reason) }
    // A member who is refused admission has a workspace; say so, and let them ask again.
    if (refused && suspended == null && state.list?.unavailable?.containsValue(WorkspaceRefusal.NotAdmitted) == true) {
        EmptyState(
            stapelString(WorkspacesStrings.NotAdmitted),
            description = stapelString(WorkspacesStrings.NotAdmittedHint),
            action = ButtonSpec(
                stapelString(CoreUiStrings.Retry), { actions.onIntent(WorkspacesIntent.Refresh) },
                leadingIcon = StapelIconIds.Refresh, testTag = WorkspacesTestTags.RETRY, event = WorkspacesUiEvents.Retried,
            ),
            secondaryAction = chooseAnother(actions, ButtonVariant.Secondary),
        )
        return
    }
    EmptyState(
        stapelString(if (suspended != null) WorkspacesStrings.Suspended else WorkspacesStrings.NoneTitle),
        description = stapelString(
            when {
                reason != null -> reason.takeIf { it != WorkspacesStrings.Suspended } ?: WorkspacesStrings.SuspendedHint
                none?.isGuest == true || state.list?.isGuest == true -> WorkspacesStrings.GuestNotice
                create != null -> WorkspacesStrings.NoneHint
                else -> WorkspacesStrings.NoneClosed
            },
        ),
        action = when {
            refused -> chooseAnother(actions, ButtonVariant.Primary)
            create != null -> ButtonSpec(
                stapelString(WorkspacesStrings.Create), create,
                leadingIcon = StapelIconIds.Plus, testTag = WorkspacesTestTags.CREATE, event = Untracked("opens the form; sending it is recorded"),
            )
            else -> null
        },
    )
}

@Composable
private fun SecondFactor(state: WorkspacesState, actions: WorkspacesActions) {
    val start = actions.onSecondFactor
    EmptyState(
        stapelString(WorkspacesStrings.SecondFactorTitle),
        description = stapelString(WorkspacesStrings.SecondFactorHint),
        icon = StapelIconIds.Lock,
        action = if (start != null) {
            ButtonSpec(
                stapelString(WorkspacesStrings.SecondFactorConfirm), start,
                testTag = WorkspacesTestTags.SECOND_FACTOR, event = WorkspacesUiEvents.SecondFactorStarted,
            )
        } else {
            ButtonSpec(
                stapelString(CoreUiStrings.Retry), { actions.onIntent(WorkspacesIntent.Refresh) },
                testTag = WorkspacesTestTags.SECOND_FACTOR, event = WorkspacesUiEvents.Retried,
            )
        },
        secondaryAction = chooseAnother(actions, ButtonVariant.Secondary).takeIf { (state.list?.items?.size ?: 0) > 1 },
    )
}

@Composable
private fun chooseAnother(actions: WorkspacesActions, variant: ButtonVariant): ButtonSpec = ButtonSpec(
    stapelString(WorkspacesStrings.ChooseAnother), actions.onChoose,
    variant = variant, testTag = WorkspacesTestTags.CHOOSE_ANOTHER, event = Untracked(OPENS_LIST),
)
