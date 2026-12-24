package stapel.tasks.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import stapel.runtime.Untracked
import stapel.tasks.board.ColumnCategories
import stapel.tasks.board.ColumnDraft
import stapel.tasks.error.TasksErrorReason
import stapel.tasks.presentation.BoardIntent
import stapel.tasks.presentation.BoardState
import stapel.ui.ErrorState
import stapel.ui.SectionHeader
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelDialog
import stapel.ui.StapelIconButton
import stapel.ui.StapelIconIds
import stapel.ui.StapelListItem
import stapel.ui.StapelText
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.skin.ButtonVariant
import stapel.ui.StapelTone
import stapel.ui.stapelString

private val Upkeep = Untracked("board upkeep; the board shows the result")

/** Reorders the columns and adds one. The new order is kept here until it is saved. */
@Composable
internal fun ColumnsDialog(state: BoardState, onIntent: (BoardIntent) -> Unit, onClose: () -> Unit) {
    val served = state.columns.map { it.key }
    // Another set or order from the server replaces the local one.
    var order by remember(served) { mutableStateOf(served) }
    StapelDialog(onDismiss = onClose, dismissLabel = stapelString(TasksStrings.DialogDismiss), title = stapelString(TasksStrings.ColumnsTitle)) {
        DialogBody {
            StapelText(stapelString(TasksStrings.ColumnsNoRename), style = StapelTheme.type.bodySmall, color = StapelTheme.colors.textMuted)
            state.reorderError?.let { ErrorState(it, testTag = TasksTestTags.COLUMNS_ERROR) }
            Column {
                order.forEachIndexed { i, key ->
                    val column = state.columns.firstOrNull { it.key == key } ?: return@forEachIndexed
                    val label = columnLabel(column)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        StapelListItem(label, Modifier.weight(1f), supporting = categoryLabel(column.category))
                        StapelIconButton(
                            StapelIconIds.ArrowUp, stapelString(TasksUiStrings.MoveUpNamed, "name" to label), { order = order.swapped(i, i - 1) },
                            enabled = i > 0, testTag = TasksTestTags.columnUp(key), event = DraftEdit,
                        )
                        StapelIconButton(
                            StapelIconIds.ChevronDown, stapelString(TasksUiStrings.MoveDownNamed, "name" to label), { order = order.swapped(i, i + 1) },
                            enabled = i < order.lastIndex, testTag = TasksTestTags.columnDown(key), event = DraftEdit,
                        )
                    }
                }
            }
            StapelButton(
                stapelString(TasksStrings.ColumnsSaveOrder), { onIntent(BoardIntent.ReorderColumns(order)) },
                enabled = order != served, loading = state.savingColumns, testTag = TasksTestTags.COLUMNS_SAVE, event = Upkeep,
            )
            NewColumn(state, onIntent)
        }
    }
}

private fun List<String>.swapped(a: Int, b: Int): List<String> = toMutableList().also {
    it[a] = this[b]
    it[b] = this[a]
}

@Composable
private fun NewColumn(state: BoardState, onIntent: (BoardIntent) -> Unit) {
    val name = rememberTextFieldState()
    val limit = rememberTextFieldState()
    var category by rememberSaveable { mutableStateOf(ColumnCategories.first()) }
    ClearWhenSaved(name, state.columnsAdded)
    ClearWhenSaved(limit, state.columnsAdded)
    val draft = ColumnDraft(name.value.trim(), category, limitOf(limit))
    SectionHeader(stapelString(TasksStrings.BoardCreateAddColumn))
    state.addColumnError?.let {
        if (it.reason == TasksErrorReason.ColumnExists) {
            StapelBanner(StapelTone.Error, errorMessage(it), detail = stapelString(TasksStrings.ColumnsExistsHint), testTag = TasksTestTags.COLUMNS_ERROR)
        } else {
            ErrorState(it, testTag = TasksTestTags.COLUMNS_ERROR)
        }
    }
    StapelTextField(
        name, stapelString(TasksStrings.BoardCreateColumnName), Modifier.fillMaxWidth(),
        supportingText = draft.effectiveKey.takeIf { it.isNotEmpty() }?.let { "${stapelString(TasksStrings.BoardCreateColumnKey)}: $it" },
        testTag = TasksTestTags.COLUMN_NAME,
    )
    ColumnOptions(category, { category = it }, limit, TasksTestTags.COLUMN_CATEGORY, TasksTestTags.COLUMN_LIMIT)
    val gate = if (draft.effectiveKey.isEmpty()) stapelString(TasksUiStrings.ColumnNameRequired) else null
    StapelButton(
        stapelString(TasksStrings.BoardCreateAddColumn), { onIntent(BoardIntent.AddColumn(draft)) }, variant = ButtonVariant.Secondary,
        enabled = gate == null, gatedReason = gate, loading = state.addingColumn, testTag = TasksTestTags.COLUMN_ADD, event = Upkeep,
    )
}
