package stapel.tasks.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import stapel.runtime.Untracked
import stapel.tasks.api.model.ChecklistItemResponse
import stapel.tasks.api.model.PriorityLevelResponse
import stapel.tasks.api.model.TaskResponse
import stapel.tasks.board.ChecklistState
import stapel.tasks.presentation.ReadOnlyReason
import stapel.tasks.presentation.TaskField
import stapel.tasks.presentation.TaskIntent
import stapel.tasks.presentation.TaskState
import stapel.ui.ConfirmDialog
import stapel.ui.ErrorState
import stapel.ui.LocalStapelChromeTitle
import stapel.ui.SectionHeader
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelChip
import stapel.ui.StapelDialog
import stapel.ui.StapelIconButton
import stapel.ui.StapelIconIds
import stapel.ui.StapelOverflowMenu
import stapel.ui.StapelOverlay
import stapel.ui.StapelPage
import stapel.ui.StapelSelect
import stapel.ui.StapelSizeClass
import stapel.ui.StapelText
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.StapelToggle
import stapel.ui.composerKeys
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ChipKind
import stapel.ui.skin.ControlSize
import stapel.ui.skin.IconButtonSpec
import stapel.ui.skin.MenuItemSpec
import stapel.ui.StapelTone
import stapel.ui.skin.TextFieldKind
import stapel.ui.skin.ToggleKind
import stapel.ui.stapelString

private val FieldEdit = Untracked("edits one field of the card")

/** The card: the whole window on a phone, a dialog otherwise. Text fields are saved when left, by their button, and on closing. */
@Composable
public fun TaskSheet(state: TaskState, place: TaskPlace, onIntent: (TaskIntent) -> Unit, onMove: (String, Int?) -> Unit, onClose: () -> Unit) {
    val title = state.task?.title?.takeIf { it.isNotBlank() } ?: stapelString(TasksStrings.TaskSheetTitle)
    val close = stapelString(TasksStrings.DialogDismiss)
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(vertical = StapelTheme.spacing.s3), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s4)) {
            val task = state.task
            val error = state.error
            when {
                error != null -> ReadFailed(error, "task") { onIntent(TaskIntent.Refresh) }
                task == null -> Loading()
                else -> key(task.id, state.workspace, state.viewer) { TaskBody(task, state, place, onIntent, onMove) }
            }
        }
    }
    if (StapelTheme.layout.sizeClass == StapelSizeClass.Phone) {
        StapelOverlay(onBack = onClose) {
            // The overlay covers the app's chrome, so the page draws its own bar.
            CompositionLocalProvider(LocalStapelChromeTitle provides null) {
                StapelPage(
                    Modifier.testTag(TasksTestTags.TASK), title = title,
                    navigation = IconButtonSpec(StapelIconIds.Close, close, onClose, testTag = TasksTestTags.TASK_CLOSE, event = Untracked("navigation")),
                ) { body() }
            }
        }
    } else {
        StapelDialog(onDismiss = onClose, dismissLabel = close, title = title, testTag = TasksTestTags.TASK) { DialogBody { body() } }
    }
}

@Composable
private fun TaskBody(task: TaskResponse, state: TaskState, place: TaskPlace, onIntent: (TaskIntent) -> Unit, onMove: (String, Int?) -> Unit) {
    when (state.readOnly) {
        ReadOnlyReason.Archived -> StapelBanner(StapelTone.Warning, stapelString(TasksStrings.TaskArchived), testTag = TasksTestTags.TASK_READ_ONLY)
        ReadOnlyReason.Permission -> StapelBanner(StapelTone.Info, stapelString(TasksUiStrings.ReadOnly), testTag = TasksTestTags.TASK_READ_ONLY)
        null -> Unit
    }
    state.staleError?.let { StaleNotice(it, "task", message = stapelString(TasksUiStrings.TaskStale)) { onIntent(TaskIntent.Refresh) } }

    SavedText(TaskField.Title, task.title, state, stapelString(TasksStrings.TaskTitle), required = true) { onIntent(TaskIntent.SaveTitle(it)) }
    SavedText(
        TaskField.Description, task.description, state, stapelString(TasksStrings.TaskDescription),
        placeholder = stapelString(TasksStrings.TaskDescriptionPlaceholder), multiline = true,
    ) { onIntent(TaskIntent.SaveDescription(it)) }

    val features = LocalTasksSlots.current.features
    if (features != null && place.featureDefinitions.isNotEmpty()) {
        SectionHeader(stapelString(TasksStrings.TaskFeatures))
        features.Fields(place.featureDefinitions, task.features ?: JsonObject(emptyMap()))
    }

    ColumnChoice(task, state, place, onMove)
    Priority(task, state, place.priorityScale, onIntent)
    Due(task, state, onIntent)
    Assignees(task, state, onIntent)
    Checklist(state, onIntent)
    Comments(state, onIntent)
    Footer(task, state, onIntent)
}

@Composable
private fun fieldStatus(field: TaskField, state: TaskState): String? = if (field in state.saving) stapelString(TasksStrings.TaskSaving) else null

@Composable
private fun FieldError(field: TaskField, state: TaskState) {
    state.fieldErrors[field]?.let { ErrorState(it, testTag = TasksTestTags.fieldError(field)) }
}

@Composable
private fun SavedText(
    field: TaskField,
    served: String,
    state: TaskState,
    label: String,
    placeholder: String? = null,
    multiline: Boolean = false,
    required: Boolean = false,
    onSave: (String) -> Unit,
) {
    val draft = rememberDraft(served)
    val dirty = draft.value != served && !(required && (draft.value.isBlank() || draft.value.trim() == served))
    val save = { if (dirty) onSave(draft.value) }
    SaveOnLeaving(save)
    Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        StapelTextField(
            draft, label, Modifier.fillMaxWidth().onBlur(save),
            kind = if (multiline) TextFieldKind.Multiline else TextFieldKind.Text, placeholder = placeholder,
            supportingText = fieldStatus(field, state), readOnly = !state.editable,
            imeAction = if (multiline) ImeAction.Default else ImeAction.Done, onImeAction = if (multiline) null else save,
            minLines = if (multiline) 3 else 1, maxLines = if (multiline) 12 else 1, testTag = TasksTestTags.field(field),
        )
        if (dirty && state.editable) {
            StapelButton(
                stapelString(TasksStrings.TaskSave), save, variant = ButtonVariant.Secondary, size = ControlSize.Small, loading = field in state.saving,
                testTag = TasksTestTags.fieldSave(field), event = FieldEdit,
            )
        }
        FieldError(field, state)
    }
}

/** What was typed is not lost when the card is closed with the field still focused. */
@Composable
private fun SaveOnLeaving(save: () -> Unit) {
    val latest by rememberUpdatedState(save)
    DisposableEffect(Unit) { onDispose { latest() } }
}

@Composable
private fun ColumnChoice(task: TaskResponse, state: TaskState, place: TaskPlace, onMove: (String, Int?) -> Unit) {
    if (place.columns.isEmpty()) return
    val current = place.column ?: task.column
    val labels = place.columns.associate { it.key to columnLabel(it) }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        StapelSelect(
            stapelString(TasksStrings.TaskColumn), place.columns.map { it.key }, current, { if (it != current) onMove(it, null) }, { labels[it] ?: it },
            event = Untracked("the outcome of the move is recorded"), modifier = Modifier.weight(1f), enabled = state.editable && place.canMove,
            testTag = TasksTestTags.TASK_COLUMN,
        )
        if (state.editable && place.column != null && place.count > 1) {
            val moves = Untracked("the outcome of the move is recorded")
            StapelIconButton(
                StapelIconIds.ArrowUp, stapelString(TasksUiStrings.MoveUp), { onMove(place.column, place.index - 1) },
                enabled = place.canReorder && place.index > 0, testTag = TasksTestTags.TASK_MOVE_UP, event = moves,
            )
            StapelIconButton(
                StapelIconIds.ChevronDown, stapelString(TasksUiStrings.MoveDown), { onMove(place.column, place.index + 1) },
                enabled = place.canReorder && place.index < place.count - 1, testTag = TasksTestTags.TASK_MOVE_DOWN, event = moves,
            )
        }
    }
}

@Composable
private fun Priority(task: TaskResponse, state: TaskState, scale: List<PriorityLevelResponse>, onIntent: (TaskIntent) -> Unit) {
    // A value outside the scale is offered as it is.
    val values = (listOf(NO_PRIORITY) + priorities(scale).map { it.value } + listOfNotNull(task.priority)).distinct()
    val labels = values.associateWith { if (it == NO_PRIORITY) stapelString(TasksStrings.TaskPriorityNone) else priorityLabel(it, scale) }
    StapelSelect(
        stapelString(TasksStrings.TaskPriority), values, task.priority ?: NO_PRIORITY,
        { onIntent(TaskIntent.SetPriority(it.takeIf { v -> v != NO_PRIORITY })) }, { labels.getValue(it) },
        event = FieldEdit, modifier = Modifier.fillMaxWidth(), enabled = state.editable, supportingText = fieldStatus(TaskField.Priority, state),
        testTag = TasksTestTags.field(TaskField.Priority),
    )
    FieldError(TaskField.Priority, state)
}

private const val NO_PRIORITY = Int.MIN_VALUE

@Composable
private fun Due(task: TaskResponse, state: TaskState, onIntent: (TaskIntent) -> Unit) {
    val served = task.dueAt?.let { dueDay(it).toString() }.orEmpty()
    val draft = rememberDraft(served)
    val text = draft.value.trim()
    val day = try {
        LocalDate.parse(text)
    } catch (_: IllegalArgumentException) {
        null
    }
    var left by remember { mutableStateOf(false) }
    // A date that is not finished is not saved.
    val save = {
        left = true
        if (text != served && (day != null || text.isEmpty())) onIntent(TaskIntent.SetDue(day?.let(::dueOf)))
    }
    SaveOnLeaving(save)
    Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        StapelTextField(
            draft, stapelString(TasksStrings.TaskDue), Modifier.fillMaxWidth().onBlur(save), placeholder = stapelString(TasksUiStrings.DueFormat),
            supportingText = fieldStatus(TaskField.Due, state) ?: day?.let { dayLabel(it) } ?: stapelString(TasksUiStrings.DueFormat),
            error = if (left && text.isNotEmpty() && day == null) stapelString(TasksUiStrings.DueInvalid) else null,
            readOnly = !state.editable, leadingIcon = StapelIconIds.Calendar,
            trailingAction = if (state.editable && text.isNotEmpty()) {
                IconButtonSpec(
                    StapelIconIds.Close, stapelString(TasksStrings.TaskDueClear),
                    {
                        draft.edit { replace(0, length, "") }
                        if (served.isNotEmpty()) onIntent(TaskIntent.SetDue(null))
                    },
                    testTag = TasksTestTags.TASK_DUE_CLEAR, event = FieldEdit,
                )
            } else {
                null
            },
            imeAction = ImeAction.Done, onImeAction = save, testTag = TasksTestTags.field(TaskField.Due),
        )
        FieldError(TaskField.Due, state)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Assignees(task: TaskResponse, state: TaskState, onIntent: (TaskIntent) -> Unit) {
    val slots = LocalTasksSlots.current
    val people = task.assigneeIds.orEmpty()
    val gap = Arrangement.spacedBy(StapelTheme.spacing.s2)
    SectionHeader(stapelString(TasksStrings.TaskAssignees), caption = fieldStatus(TaskField.Assignees, state))
    Column(Modifier.testTag(TasksTestTags.field(TaskField.Assignees)), verticalArrangement = gap) {
        val picker = slots.assignees
        if (picker != null) {
            picker.Picker(people, state.editable) { onIntent(TaskIntent.Assign(it)) }
        } else {
            if (people.isEmpty()) Muted(stapelString(TasksStrings.TaskAssigneesEmpty))
            else FlowRow(horizontalArrangement = gap, verticalArrangement = gap) { for (id in people) slots.people.Person(id) }
            if (state.editable) Muted(stapelString(TasksStrings.TaskAssigneesReadOnly))
        }
        FieldError(TaskField.Assignees, state)
    }
}

@Composable
private fun Muted(text: String) {
    StapelText(text, style = StapelTheme.type.bodySmall, color = StapelTheme.colors.textMuted)
}

@Composable
private fun Checklist(state: TaskState, onIntent: (TaskIntent) -> Unit) {
    SectionHeader(stapelString(TasksStrings.TaskChecklist))
    Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        state.checklistError?.let { ErrorState(it) }
        if (state.checklistLoading) Loading()
        else if (state.checklist.isEmpty() && state.checklistError == null) Muted(stapelString(TasksStrings.ChecklistEmpty))
        for (step in state.checklist) key(step.id) { Step(step, state.editable && step.id !in state.savingSteps) { onIntent(TaskIntent.SetStep(step.id, it)) } }
        if (state.editable) {
            val text = rememberTextFieldState()
            val attempt = rememberAttempt(text)
            val add = { attempt.run { onIntent(TaskIntent.AddStep(it)) } }
            ClearWhenSaved(text, state.stepsAdded)
            StapelTextField(
                text, stapelString(TasksStrings.ChecklistAdd), Modifier.fillMaxWidth(), placeholder = stapelString(TasksStrings.ChecklistPlaceholder),
                error = if (attempt.refused) stapelString(TasksUiStrings.StepTextRequired) else null, readOnly = state.addingStep,
                imeAction = ImeAction.Done, onImeAction = add, testTag = TasksTestTags.STEP_TEXT,
            )
            StapelButton(
                stapelString(TasksStrings.ChecklistAdd), add, variant = ButtonVariant.Secondary, loading = state.addingStep,
                testTag = TasksTestTags.STEP_ADD, event = Untracked("adds a step; its later states are recorded"),
            )
        }
    }
}

@Composable
private fun Step(step: ChecklistItemResponse, enabled: Boolean, onState: (ChecklistState) -> Unit) {
    val recorded = Untracked("the saved state is recorded")
    val done = step.state == ChecklistState.Done.wire
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        StapelToggle(
            ToggleKind.Checkbox, done, { onState(if (it) ChecklistState.Done else ChecklistState.Pending) }, step.text, Modifier.weight(1f),
            enabled = enabled, testTag = TasksTestTags.step(step.id), event = recorded,
        )
        if (step.state == ChecklistState.Failed.wire) {
            StapelChip(stapelString(TasksStrings.ChecklistStateFailed), kind = ChipKind.Status, tone = StapelTone.Error, size = ControlSize.Small)
        }
        StapelOverflowMenu(
            listOf(
                MenuItemSpec(stapelString(TasksStrings.ChecklistMarkDone, "text" to step.text), { onState(ChecklistState.Done) }, enabled = !done, event = recorded),
                MenuItemSpec(
                    stapelString(TasksStrings.ChecklistMarkPending, "text" to step.text), { onState(ChecklistState.Pending) },
                    enabled = step.state != ChecklistState.Pending.wire, event = recorded,
                ),
                MenuItemSpec(
                    stapelString(TasksStrings.ChecklistMarkFailed, "text" to step.text), { onState(ChecklistState.Failed) },
                    enabled = step.state != ChecklistState.Failed.wire, event = recorded,
                ),
            ),
            stapelString(TasksStrings.ChecklistMore, "text" to step.text), enabled = enabled,
        )
    }
}

@Composable
private fun Comments(state: TaskState, onIntent: (TaskIntent) -> Unit) {
    val clock = LocalTasksClock.current
    SectionHeader(stapelString(TasksStrings.TaskComments))
    Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
        state.commentsError?.let { ErrorState(it) }
        if (state.commentsLoading) Loading()
        else if (state.comments.isEmpty() && state.commentsError == null) Muted(stapelString(TasksStrings.CommentEmpty))
        for (comment in state.comments) {
            key(comment.id) {
                Column {
                    val author = comment.authorId?.let { personLabel(it) } ?: stapelString(TasksUiStrings.UnknownAuthor)
                    StapelText(author, style = StapelTheme.type.label)
                    StapelText(comment.body)
                    Muted(momentLabel(comment.createdAt, clock))
                }
            }
        }
        if (state.editable) {
            val text = rememberTextFieldState()
            val attempt = rememberAttempt(text)
            val send = { attempt.run { onIntent(TaskIntent.Comment(it)) } }
            ClearWhenSaved(text, state.commentsAdded)
            StapelTextField(
                text, stapelString(TasksStrings.CommentPlaceholder),
                Modifier.fillMaxWidth().composerKeys({ text.asValue() }, text::take, canSend = text.text.isNotBlank() && !state.sendingComment, onSend = send),
                kind = TextFieldKind.Multiline, supportingText = stapelString(TasksStrings.CommentHint),
                error = if (attempt.refused) stapelString(TasksStrings.GateCommentEmpty) else null, readOnly = state.sendingComment,
                minLines = 2, maxLines = 8, testTag = TasksTestTags.COMMENT_TEXT,
            )
            StapelButton(
                stapelString(TasksStrings.CommentSend), send, loading = state.sendingComment, testTag = TasksTestTags.COMMENT_SEND,
                event = Untracked("the added comment is recorded"),
            )
        }
    }
}

private fun TextFieldState.asValue() = TextFieldValue(text.toString(), selection, composition)

private fun TextFieldState.take(value: TextFieldValue) = edit {
    replace(0, length, value.text)
    selection = value.selection
}

@Composable
private fun Footer(task: TaskResponse, state: TaskState, onIntent: (TaskIntent) -> Unit) {
    val clock = LocalTasksClock.current
    var asking by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        task.createdAt?.let { Muted(stapelString(TasksStrings.TaskCreated, "date" to momentLabel(it, clock))) }
        task.completedAt?.let { Muted(stapelString(TasksStrings.TaskCompleted, "date" to momentLabel(it, clock))) }
        state.archiveError?.let { ErrorState(it) }
        if (state.editable) {
            StapelButton(
                stapelString(TasksStrings.TaskArchive), { asking = true }, variant = ButtonVariant.Danger, loading = state.archiving,
                testTag = TasksTestTags.TASK_ARCHIVE, event = Untracked("asks for the confirmation"),
            )
        }
    }
    if (asking && state.editable) {
        ConfirmDialog(
            stapelString(TasksStrings.TaskArchiveQuestion), confirmLabel = stapelString(TasksStrings.TaskArchive),
            onConfirm = {
                asking = false
                onIntent(TaskIntent.Archive)
            },
            onDismiss = { asking = false }, danger = true, testTag = TasksTestTags.ARCHIVE_CONFIRM, event = Untracked("the card leaves the board"),
        )
    }
}
