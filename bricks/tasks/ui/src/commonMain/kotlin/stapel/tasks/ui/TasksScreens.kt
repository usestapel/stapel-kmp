package stapel.tasks.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.serialization.json.JsonElement
import stapel.tasks.api.model.ColumnResponse
import stapel.tasks.api.model.PriorityLevelResponse
import stapel.tasks.presentation.BoardIntent
import stapel.tasks.presentation.BoardState
import stapel.tasks.presentation.BoardsIntent
import stapel.tasks.presentation.BoardsState
import stapel.tasks.presentation.TaskField
import stapel.tasks.presentation.TaskIntent
import stapel.tasks.presentation.TaskState

/**
 * Where the open card is on its board, and what the board lets the person do with it.
 *
 * @property columns the board's columns in order.
 * @property column the key of the card's column; null when the board does not list the card.
 * @property index the card's place in the column.
 * @property count how many cards the column has.
 * @property canMove the card may be put in another column now.
 * @property canReorder the card may be put higher or lower now.
 * @property priorityScale the deployment's priorities; empty = unknown.
 * @property featureDefinitions the fields the board defines beyond the fixed ones.
 */
public data class TaskPlace(
    val columns: List<ColumnResponse> = emptyList(),
    val column: String? = null,
    val index: Int = 0,
    val count: Int = 0,
    val canMove: Boolean = false,
    val canReorder: Boolean = false,
    val priorityScale: List<PriorityLevelResponse> = emptyList(),
    val featureDefinitions: List<JsonElement> = emptyList(),
)

/**
 * The screen table: every kanban screen as a stateless composable of its presenter's state and callbacks.
 * A project replaces one by delegation: `object MyScreens : TasksScreens by DefaultTasksScreens { … }`.
 */
@Stable
public interface TasksScreens {
    /** The boards of the workspace. */
    @Composable
    public fun Boards(state: BoardsState, onIntent: (BoardsIntent) -> Unit, onOpen: (String) -> Unit)

    /**
     * One board.
     *
     * @param onBack leaves the board; null when there is nowhere to go.
     * @param task draws the open card over the board.
     */
    @Composable
    public fun Board(state: BoardState, onIntent: (BoardIntent) -> Unit, onBack: (() -> Unit)?, task: @Composable (String) -> Unit)

    /**
     * One card.
     *
     * @param onMove puts the card in a column (key) at a place; a null place is the end.
     */
    @Composable
    public fun Task(state: TaskState, place: TaskPlace, onIntent: (TaskIntent) -> Unit, onMove: (String, Int?) -> Unit, onClose: () -> Unit)
}

/** This library's screens. */
public object DefaultTasksScreens : TasksScreens {
    /** [BoardsScreen]. */
    @Composable
    override fun Boards(state: BoardsState, onIntent: (BoardsIntent) -> Unit, onOpen: (String) -> Unit) {
        BoardsScreen(state, onIntent, onOpen)
    }

    /** [BoardScreen]. */
    @Composable
    override fun Board(state: BoardState, onIntent: (BoardIntent) -> Unit, onBack: (() -> Unit)?, task: @Composable (String) -> Unit) {
        BoardScreen(state, onIntent, onBack, task)
    }

    /** [TaskSheet]. */
    @Composable
    override fun Task(state: TaskState, place: TaskPlace, onIntent: (TaskIntent) -> Unit, onMove: (String, Int?) -> Unit, onClose: () -> Unit) {
        TaskSheet(state, place, onIntent, onMove, onClose)
    }
}

/** The screen table the bindings draw through; [DefaultTasksScreens] unless a project provides its own. */
public val LocalTasksScreens: ProvidableCompositionLocal<TasksScreens> = staticCompositionLocalOf { DefaultTasksScreens }

/** Stable test tags of the default screens. */
public object TasksTestTags {
    /** The boards list root. */
    public const val BOARDS: String = "tasks.boards"

    /** Opens the form of a new board. */
    public const val BOARDS_CREATE: String = "tasks.boards.create"

    /** The board name field of the form. */
    public const val CREATE_NAME: String = "tasks.board.create.name"

    /** The shape choice of the form. */
    public const val CREATE_PRESET: String = "tasks.board.create.preset"

    /** Adds a column of its own to the new board. */
    public const val CREATE_COLUMN_ADD: String = "tasks.board.create.column.add"

    /** Creates the board. */
    public const val CREATE_SUBMIT: String = "tasks.board.create.submit"

    /** Why the board was not created. */
    public const val CREATE_ERROR: String = "tasks.board.create.error"

    /** The board root. */
    public const val BOARD: String = "tasks.board"

    /** A read that failed with nothing to show. */
    public const val ERROR: String = "tasks.error"

    /** The notice that earlier data is shown. */
    public const val STALE: String = "tasks.stale"

    /** The notice about the last move. */
    public const val MOVE_STATUS: String = "tasks.move.status"

    /** Older cards were left out. */
    public const val TRUNCATED: String = "tasks.board.truncated"

    /** The phone's column switcher. */
    public const val COLUMN_SWITCHER: String = "tasks.board.column_switcher"

    /** Opens the column manager. */
    public const val MANAGE_COLUMNS: String = "tasks.board.manage_columns"

    /** Shows and hides the filters on a phone. */
    public const val FILTERS_TOGGLE: String = "tasks.board.filters.toggle"

    /** The title filter. */
    public const val FILTER_TEXT: String = "tasks.board.filters.text"

    /** The category filter. */
    public const val FILTER_CATEGORY: String = "tasks.board.filters.category"

    /** The assignee filter. */
    public const val FILTER_ASSIGNEE: String = "tasks.board.filters.assignee"

    /** Takes the filters away. */
    public const val FILTERS_CLEAR: String = "tasks.board.filters.clear"

    /** Saves the column order. */
    public const val COLUMNS_SAVE: String = "tasks.columns.save"

    /** The name field of a new column. */
    public const val COLUMN_NAME: String = "tasks.columns.name"

    /** The category of a new column. */
    public const val COLUMN_CATEGORY: String = "tasks.columns.category"

    /** The card limit of a new column. */
    public const val COLUMN_LIMIT: String = "tasks.columns.limit"

    /** Adds the column. */
    public const val COLUMN_ADD: String = "tasks.columns.add"

    /** Why the columns were not changed. */
    public const val COLUMNS_ERROR: String = "tasks.columns.error"

    /** The card sheet root. */
    public const val TASK: String = "tasks.task"

    /** Closes the card. */
    public const val TASK_CLOSE: String = "tasks.task.close"

    /** Why the card can only be read. */
    public const val TASK_READ_ONLY: String = "tasks.task.read_only"

    /** The "move to" choice of a column. */
    public const val TASK_COLUMN: String = "tasks.task.column"

    /** Puts the card one place higher. */
    public const val TASK_MOVE_UP: String = "tasks.task.move_up"

    /** Puts the card one place lower. */
    public const val TASK_MOVE_DOWN: String = "tasks.task.move_down"

    /** Takes the due date away. */
    public const val TASK_DUE_CLEAR: String = "tasks.task.field.due.clear"

    /** The new step field. */
    public const val STEP_TEXT: String = "tasks.checklist.text"

    /** Adds the step. */
    public const val STEP_ADD: String = "tasks.checklist.add"

    /** The comment field. */
    public const val COMMENT_TEXT: String = "tasks.comment.text"

    /** Sends the comment. */
    public const val COMMENT_SEND: String = "tasks.comment.send"

    /** Archives the card. */
    public const val TASK_ARCHIVE: String = "tasks.task.archive"

    /** The question before archiving. */
    public const val ARCHIVE_CONFIRM: String = "tasks.archive.confirm"

    /** The row of a board. */
    public fun board(id: String): String = "tasks.boards.row.$id"

    /** Archives a board. */
    public fun boardArchive(id: String): String = "tasks.boards.archive.$id"

    /** The name field of a new board's own column; [number] counts from 0 and is not used again after a removal. */
    public fun createColumnName(number: Int): String = "tasks.board.create.column.$number.name"

    /** Takes that column away. */
    public fun createColumnRemove(number: Int): String = "tasks.board.create.column.$number.remove"

    /** The category of that column. */
    public fun createColumnCategory(number: Int): String = "tasks.board.create.column.$number.category"

    /** The card limit of that column. */
    public fun createColumnLimit(number: Int): String = "tasks.board.create.column.$number.limit"

    /** A column of the board. */
    public fun column(key: String): String = "tasks.column.$key"

    /** The card limit of a column. */
    public fun wip(key: String): String = "tasks.column.$key.wip"

    /** The new card field of a column. */
    public fun newCard(key: String): String = "tasks.column.$key.new"

    /** Creates the card. */
    public fun newCardSubmit(key: String): String = "tasks.column.$key.new.submit"

    /** A column in the column manager, moved up. */
    public fun columnUp(key: String): String = "tasks.columns.up.$key"

    /** A column in the column manager, moved down. */
    public fun columnDown(key: String): String = "tasks.columns.down.$key"

    /** A card on the board. */
    public fun card(id: String): String = "tasks.card.$id"

    /** A field of the card sheet. */
    public fun field(field: TaskField): String = "tasks.task.field.${field.name.lowercase()}"

    /** Saves a text field. */
    public fun fieldSave(field: TaskField): String = "tasks.task.field.${field.name.lowercase()}.save"

    /** Why a field was not saved. */
    public fun fieldError(field: TaskField): String = "tasks.task.field.${field.name.lowercase()}.error"

    /** A checklist step. */
    public fun step(id: String): String = "tasks.checklist.step.$id"
}
