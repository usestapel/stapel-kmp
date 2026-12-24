package stapel.tasks.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.datetime.toLocalDateTime
import stapel.runtime.Untracked
import stapel.tasks.api.model.BoardPresetResponse
import stapel.tasks.api.model.BoardResponse
import stapel.tasks.board.ColumnCategories
import stapel.tasks.board.ColumnDraft
import stapel.tasks.error.TasksErrorReason
import stapel.tasks.presentation.BoardsIntent
import stapel.tasks.presentation.BoardsState
import stapel.ui.ConfirmDialog
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.SectionHeader
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelDialog
import stapel.ui.StapelIconButton
import stapel.ui.StapelIconIds
import stapel.ui.StapelListItem
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelSelect
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ListItemAccessory
import stapel.ui.skin.PullToRefreshSpec
import stapel.ui.StapelTone
import stapel.ui.skin.TextFieldKind
import stapel.ui.stapelString

/** The boards of the workspace; a manager also creates and archives them. */
@Composable
public fun BoardsScreen(state: BoardsState, onIntent: (BoardsIntent) -> Unit, onOpen: (String) -> Unit) {
    // A form or a question of one workspace and account is never answered in another.
    key(state.workspace, state.viewer) { Boards(state, onIntent, onOpen) }
}

@Composable
private fun Boards(state: BoardsState, onIntent: (BoardsIntent) -> Unit, onOpen: (String) -> Unit) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var archiving by rememberSaveable { mutableStateOf<String?>(null) }
    val spacing = StapelTheme.spacing
    val manager = state.permission.canManage
    val create = {
        onIntent(BoardsIntent.CreateFormOpened)
        creating = true
    }
    val opensForm = Untracked("opens the form; the created board is recorded")
    Box {
        StapelPage(
            Modifier.testTag(TasksTestTags.BOARDS),
            title = stapelString(TasksStrings.BoardsTitle),
            refresh = PullToRefreshSpec(
                refreshing = false, onRefresh = { onIntent(BoardsIntent.Refresh) }, label = stapelString(TasksStrings.BoardStaleRetry),
                event = TasksUiEvents.LoadRetried.with("screen" to "boards", "via" to "pull"),
            ),
        ) {
            Column(Modifier.fillMaxWidth().padding(vertical = spacing.s3), verticalArrangement = Arrangement.spacedBy(spacing.s3)) {
                if (manager && state.boards.isNotEmpty()) {
                    StapelButton(
                        stapelString(TasksStrings.BoardsCreate), create, leadingIcon = StapelIconIds.Plus,
                        testTag = TasksTestTags.BOARDS_CREATE, event = opensForm,
                    )
                }
                state.archiveError?.let { ErrorState(it) }
                state.staleError?.let { StaleNotice(it, "boards", message = stapelString(TasksStrings.BoardsFailed)) { onIntent(BoardsIntent.Refresh) } }
                val error = state.error
                when {
                    error != null -> ReadFailed(error, "boards") { onIntent(BoardsIntent.Refresh) }
                    state.loading -> Box(Modifier.fillMaxWidth().padding(spacing.s6), contentAlignment = Alignment.Center) {
                        StapelProgress(label = stapelString(TasksStrings.BoardsLoading))
                    }
                    state.boards.isEmpty() -> EmptyState(
                        stapelString(TasksStrings.BoardsEmpty), description = stapelString(TasksStrings.BoardsEmptyHint), icon = StapelIconIds.Apps,
                        action = if (manager) {
                            ButtonSpec(stapelString(TasksStrings.BoardsCreate), create, testTag = TasksTestTags.BOARDS_CREATE, event = opensForm)
                        } else {
                            null
                        },
                    )
                    else -> Column { for (board in state.boards) BoardRow(board, manager, state.archiving == board.id, onOpen) { archiving = board.id } }
                }
            }
        }
        if (manager && creating) CreateBoard(state, onIntent) { creating = false }
        archiving?.takeIf { manager }?.let { id ->
            ConfirmDialog(
                stapelString(TasksStrings.BoardsArchiveQuestion),
                confirmLabel = stapelString(TasksStrings.BoardsArchive),
                onConfirm = {
                    archiving = null
                    onIntent(BoardsIntent.Archive(id))
                },
                onDismiss = { archiving = null },
                message = stapelString(TasksStrings.BoardsArchiveBody),
                danger = true,
                testTag = TasksTestTags.ARCHIVE_CONFIRM,
                event = Untracked("board upkeep; the list shows the result"),
            )
        }
    }
}

@Composable
private fun BoardRow(board: BoardResponse, manager: Boolean, archiving: Boolean, onOpen: (String) -> Unit, onArchive: () -> Unit) {
    val clock = LocalTasksClock.current
    val count = stapelString(TasksStrings.BoardsColumnCount, "count" to board.columns.orEmpty().size)
    val created = board.createdAt?.let { stapelString(TasksStrings.BoardsCreated, "date" to dayLabel(it.toLocalDateTime(clock.zone).date)) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        StapelListItem(
            board.name,
            Modifier.weight(1f),
            supporting = listOfNotNull(count, created).joinToString(" · "),
            onClick = { onOpen(board.id) },
            testTag = TasksTestTags.board(board.id),
            accessory = ListItemAccessory.Chevron.takeIf { !manager },
            event = Untracked("navigation; the board records its own events"),
        )
        if (manager) {
            StapelButton(
                stapelString(TasksStrings.BoardsArchive), onArchive, variant = ButtonVariant.Text, loading = archiving,
                testTag = TasksTestTags.boardArchive(board.id), event = Untracked("asks for the confirmation"),
            )
        }
    }
}

/** A column of a board that does not exist yet. */
private class DraftColumn(val id: Int) {
    val name = TextFieldState()
    val limit = TextFieldState()
    var category by mutableStateOf(ColumnCategories.first())

    fun draft() = ColumnDraft(name.value.trim(), category, limitOf(limit))
}

/** The card limit typed into [field]; null for none. */
internal fun limitOf(field: TextFieldState): Int? = field.value.trim().toIntOrNull()?.takeIf { it > 0 }

@Composable
private fun CreateBoard(state: BoardsState, onIntent: (BoardsIntent) -> Unit, onClose: () -> Unit) {
    val name = rememberTextFieldState()
    var preset by rememberSaveable { mutableStateOf<String?>("simple") }
    var nextId by remember { mutableIntStateOf(1) }
    val columns = remember { mutableStateListOf(DraftColumn(0)) }
    val before = remember { state.created }
    LaunchedEffect(state.created) { if (state.created > before) onClose() }

    // Without the presets (not read, or this one is not offered) custom columns still work.
    val chosen = state.presets.firstOrNull { it.key == preset } ?: state.presets.firstOrNull().takeIf { preset != null }
    val drafts = columns.map { it.draft() }.filter { it.effectiveKey.isNotEmpty() }
    val gate = when {
        name.text.isBlank() -> stapelString(TasksStrings.GateNameRequired)
        chosen == null && drafts.isEmpty() -> stapelString(TasksStrings.GateColumnsRequired)
        else -> null
    }
    StapelDialog(
        onDismiss = onClose,
        dismissLabel = stapelString(TasksStrings.DialogDismiss),
        title = stapelString(TasksStrings.BoardCreateTitle),
        actions = listOf(
            ButtonSpec(
                stapelString(TasksStrings.BoardCreateSubmit),
                { onIntent(BoardsIntent.Create(name.value.trim(), chosen?.key, if (chosen == null) drafts else emptyList())) },
                enabled = gate == null, loading = state.creating, gatedReason = gate, testTag = TasksTestTags.CREATE_SUBMIT,
                event = Untracked("the created board is recorded"),
            ),
        ),
    ) {
        DialogBody(actions = 96.dp) {
            state.createError?.let {
                if (it.reason == TasksErrorReason.WorkspaceUnresolved) {
                    StapelBanner(StapelTone.Error, stapelString(TasksStrings.ScopeUnresolved), testTag = TasksTestTags.CREATE_ERROR)
                } else {
                    ErrorState(it, testTag = TasksTestTags.CREATE_ERROR)
                }
            }
            state.presetsError?.let { StapelBanner(StapelTone.Warning, errorMessage(it)) }
            StapelTextField(
                name, stapelString(TasksStrings.BoardCreateName), Modifier.fillMaxWidth(),
                placeholder = stapelString(TasksStrings.BoardCreateNamePlaceholder), testTag = TasksTestTags.CREATE_NAME,
            )
            val custom = stapelString(TasksStrings.BoardCreatePresetCustom)
            val labels = state.presets.associate { it.key to presetLabel(it) }
            StapelSelect(
                stapelString(TasksStrings.BoardCreatePreset), state.presets.map { it.key } + "", chosen?.key.orEmpty(),
                onSelect = { preset = it.ifEmpty { null } },
                optionLabel = { labels[it] ?: custom },
                event = DraftEdit, modifier = Modifier.fillMaxWidth(), testTag = TasksTestTags.CREATE_PRESET,
            )
            if (chosen == null) {
                SectionHeader(stapelString(TasksStrings.BoardCreateColumns))
                for (column in columns) key(column.id) { ColumnFields(column) { columns.remove(column) } }
                StapelButton(
                    stapelString(TasksStrings.BoardCreateAddColumn), { columns += DraftColumn(nextId++) },
                    variant = ButtonVariant.Secondary, testTag = TasksTestTags.CREATE_COLUMN_ADD, event = DraftEdit,
                )
            }
        }
    }
}

@Composable
private fun presetLabel(preset: BoardPresetResponse): String = preset.columns.orEmpty().map { translated(it.nameKey) ?: it.name }.joinToString(" / ")

@Composable
private fun ColumnFields(column: DraftColumn, onRemove: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            StapelTextField(column.name, stapelString(TasksStrings.BoardCreateColumnName), Modifier.weight(1f), testTag = TasksTestTags.createColumnName(column.id))
            StapelIconButton(
                StapelIconIds.Close, stapelString(TasksStrings.BoardCreateRemoveColumn, "name" to column.name.value), onRemove,
                testTag = TasksTestTags.createColumnRemove(column.id), event = DraftEdit,
            )
        }
        ColumnOptions(
            column.category, { column.category = it }, column.limit,
            TasksTestTags.createColumnCategory(column.id), TasksTestTags.createColumnLimit(column.id),
        )
    }
}

/** The category and card limit of a new column. */
@Composable
internal fun ColumnOptions(category: String, onCategory: (String) -> Unit, limit: TextFieldState, categoryTag: String, limitTag: String) {
    val labels = ColumnCategories.associateWith { categoryLabel(it) }
    StapelSelect(
        stapelString(TasksStrings.BoardCreateCategory), ColumnCategories, category, onCategory, { labels.getValue(it) },
        event = DraftEdit, modifier = Modifier.fillMaxWidth(), testTag = categoryTag,
    )
    StapelTextField(limit, stapelString(TasksStrings.BoardCreateWipLimit), Modifier.fillMaxWidth(), kind = TextFieldKind.Number, testTag = limitTag)
}
