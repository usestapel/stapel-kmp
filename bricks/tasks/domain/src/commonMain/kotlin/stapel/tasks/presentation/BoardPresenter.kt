package stapel.tasks.presentation

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.result.state.dataOrNull
import stapel.tasks.StapelTasks
import stapel.tasks.TasksPermission
import stapel.tasks.api.model.BoardCardsResponse
import stapel.tasks.api.model.BoardResponse
import stapel.tasks.api.model.ColumnResponse
import stapel.tasks.api.model.PriorityLevelResponse
import stapel.tasks.board.BoardCards
import stapel.tasks.board.ColumnDraft
import stapel.tasks.board.applyMove
import stapel.tasks.board.assembleBoard
import stapel.tasks.board.columnOf
import stapel.tasks.board.filterByText
import stapel.tasks.board.orderedColumns
import stapel.tasks.error.TasksError
import stapel.tasks.error.TasksErrorReason
import stapel.tasks.repo.BoardAddress
import stapel.tasks.repo.CardsFilter
import stapel.tasks.repo.MoveAnswer

/**
 * The filter of a board.
 *
 * @property text a part of the title; applied here, the backend has no card search.
 * @property server the part the server applies.
 */
public data class BoardFilter(val text: String = "", val server: CardsFilter = CardsFilter()) {
    /** True when some cards may be hidden. */
    val isActive: Boolean get() = text.isNotBlank() || server != CardsFilter()
}

/** How a move ended. */
public enum class MoveOutcome {
    /** The card is where it was put. */
    Applied,

    /** The card is shown where it was put; somebody has to approve the move. */
    Deferred,

    /** The board's rules forbid it; the card is back. */
    Denied,

    /** It could not be saved; the card is back. */
    Failed,
}

/**
 * The last move of a card.
 *
 * @property taskId the card.
 * @property fromColumn where it was.
 * @property toColumn where it was put.
 * @property outcome how it ended; null while the server has not answered.
 * @property reasonKey for [MoveOutcome.Denied]: the key of the sentence that says why, when known.
 * @property error for [MoveOutcome.Failed]: why.
 */
public data class CardMove(
    val taskId: String,
    val fromColumn: String,
    val toColumn: String,
    val outcome: MoveOutcome? = null,
    val reasonKey: String? = null,
    val error: TasksError? = null,
) {
    /** True until the server answered. */
    val inFlight: Boolean get() = outcome == null
}

/**
 * State of [BoardPresenter].
 *
 * @property boardId the board.
 * @property workspace the workspace it is read in.
 * @property viewer the account it is read by, null while it is not known.
 * @property permission what the person may do.
 * @property board the board itself, once read.
 * @property columns the columns in display order.
 * @property cards every card read, by column, with a move under way already applied; see [visibleCards].
 * @property loaded true once the cards were read.
 * @property error why there are no cards. A refusal (403, 404) also empties what was shown before.
 * @property staleError why the last read again failed; [cards] is the earlier answer.
 * @property truncated the server left older cards out.
 * @property filter the filter.
 * @property move the last move, until it is dismissed.
 * @property deferred cards whose move waits for approval.
 * @property openTaskId the card shown over the board.
 * @property creatingIn the columns a card is being created in.
 * @property created how many cards were created here, by column: a form clears its field when it grows.
 * @property createErrors why the last card of a column was not created.
 * @property savingColumns columns are being reordered.
 * @property reorderError why the order was not saved.
 * @property addingColumn a column is being added.
 * @property columnsAdded how many columns were added here.
 * @property addColumnError why the column was not added.
 * @property priorityScale the deployment's priorities; empty = unknown.
 */
public data class BoardState(
    val boardId: String,
    val workspace: String? = null,
    val viewer: String? = null,
    val permission: TasksPermission = TasksPermission.View,
    val board: BoardResponse? = null,
    val columns: List<ColumnResponse> = emptyList(),
    val cards: BoardCards = emptyMap(),
    val loaded: Boolean = false,
    val error: TasksError? = null,
    val staleError: TasksError? = null,
    val truncated: Boolean = false,
    val filter: BoardFilter = BoardFilter(),
    val move: CardMove? = null,
    val deferred: Set<String> = emptySet(),
    val openTaskId: String? = null,
    val creatingIn: Set<String> = emptySet(),
    val created: Map<String, Int> = emptyMap(),
    val createErrors: Map<String, TasksError> = emptyMap(),
    val savingColumns: Boolean = false,
    val reorderError: TasksError? = null,
    val addingColumn: Boolean = false,
    val columnsAdded: Int = 0,
    val addColumnError: TasksError? = null,
    val priorityScale: List<PriorityLevelResponse> = emptyList(),
) {
    /** The cards the filter leaves. */
    val visibleCards: BoardCards get() = filterByText(cards, filter.text)

    /** True while nothing can be shown yet. */
    val loading: Boolean get() = !loaded && error == null

    /**
     * True when a card's place among the shown cards is its place on the server: no filter hides cards and
     * none are left out. Only then can a card be put between two others.
     */
    val canReorderCards: Boolean get() = permission.canEdit && loaded && !filter.isActive && !truncated && move?.inFlight != true

    /** True when a card may be put in another column now. */
    val canMoveCards: Boolean get() = permission.canEdit && loaded && move?.inFlight != true
}

/** Intents of [BoardPresenter]. */
public sealed interface BoardIntent {
    /** The board came to the front (true) or left it (false): cards are read again on a timer only in front. */
    public data class Visible(
        /** In front. */
        val visible: Boolean,
    ) : BoardIntent

    /** Reads the board again; after a refusal it asks the server anew. */
    public data object Refresh : BoardIntent

    /** Changes the filter. */
    public data class Filter(
        /** The new filter. */
        val filter: BoardFilter,
    ) : BoardIntent

    /** Opens a card over the board; null closes it. */
    public data class OpenTask(
        /** The card, or null. */
        val taskId: String?,
    ) : BoardIntent

    /** Moves a card; ignored without [TasksPermission.canEdit] and while another move is under way. */
    public data class Move(
        /** The card. */
        val taskId: String,
        /** The target column's key. */
        val toColumn: String,
        /** The place in the column, counted without the card; null = at the end. */
        val index: Int? = null,
    ) : BoardIntent

    /** Takes the notice about the last move away. */
    public data object DismissMove : BoardIntent

    /** Creates a card at the end of a column; ignored without [TasksPermission.canEdit] or a title. */
    public data class CreateTask(
        /** The column's key. */
        val column: String,
        /** The title. */
        val title: String,
    ) : BoardIntent

    /** Forgets the errors of the column form (it was opened). */
    public data object ColumnsOpened : BoardIntent

    /** Puts the columns in this order; ignored without [TasksPermission.canManage]. */
    public data class ReorderColumns(
        /** Column keys. */
        val keys: List<String>,
    ) : BoardIntent

    /** Adds a column; ignored without [TasksPermission.canManage] or a name. */
    public data class AddColumn(
        /** The column. */
        val column: ColumnDraft,
    ) : BoardIntent
}

/** Effects of [BoardPresenter]. */
public sealed interface BoardEffect {
    /** The open card changed: opened, closed, or closed because it is not on this board or was refused. */
    public data class OpenTaskChanged(
        /** The card, or null for none. */
        val taskId: String?,
    ) : BoardEffect

    /** The open card was closed because the server refused it or its board (403, 404). */
    public data class OpenTaskRefused(
        /** The refusal. */
        val error: TasksError,
    ) : BoardEffect

    /** A card was created. */
    public data class TaskCreated(
        /** The column it is in. */
        val column: String,
        /** The card. */
        val taskId: String,
    ) : BoardEffect

    /** A move ended. */
    public data class Moved(
        /** How. */
        val outcome: MoveOutcome,
    ) : BoardEffect

    /** A column was added. */
    public data object ColumnAdded : BoardEffect

    /** The column order was saved. */
    public data object ColumnsReordered : BoardEffect
}

/**
 * One board: its columns and cards, moving and creating cards, managing columns, and which card is open.
 *
 * A moved card is shown in its new place at once. The place is kept when the server applied or deferred the
 * move and until the server's next different answer; it is taken back when the move was denied or not saved.
 *
 * @param boardId the board.
 */
public class BoardPresenter(
    private val tasks: StapelTasks,
    context: PresenterContext,
    boardId: String,
) : Presenter<BoardState, BoardIntent, BoardEffect>(
    tasks.boards.board(boardId).let { BoardState(it.boardId, it.workspace, it.ref.viewer, tasks.config.permission.value) },
    context,
) {
    private class Placement(val base: BoardCardsResponse, val cards: BoardCards)

    private var address: BoardAddress = tasks.boards.board(boardId)

    /** The cards as the server last described them: where a refused move goes back to. */
    private var served: BoardCardsResponse? = null
    private var placement: Placement? = null

    init {
        launch { tasks.config.permission.collect { reduce { copy(permission = it) } } }
        launch { tasks.boards.places.collect { follow() } }
        launch {
            tasks.boards.vocabulary().collect { r -> r.dataOrNull()?.let { reduce { copy(priorityScale = it.priorityScale.orEmpty()) } } }
        }
        observe()
    }

    override suspend fun handle(intent: BoardIntent) {
        val switched = follow()
        if (intent is BoardIntent.Visible) return visible(intent.visible, fresh = switched)
        // The intent was about the board of the workspace that is gone.
        if (switched) return
        val s = state.value
        when (intent) {
            is BoardIntent.Visible -> Unit
            BoardIntent.Refresh -> refresh()
            is BoardIntent.Filter -> filter(intent.filter)
            is BoardIntent.OpenTask -> open(intent.taskId)
            is BoardIntent.Move -> if (s.canMoveCards) move(intent)
            BoardIntent.DismissMove -> if (s.move?.inFlight == false) reduce { copy(move = null) }
            is BoardIntent.CreateTask -> if (s.permission.canEdit) create(intent)
            BoardIntent.ColumnsOpened -> reduce { copy(reorderError = null, addColumnError = null) }
            is BoardIntent.ReorderColumns -> if (s.permission.canManage && !s.savingColumns) reorder(intent.keys)
            is BoardIntent.AddColumn -> if (s.permission.canManage && !s.addingColumn) addColumn(intent.column)
        }
    }

    /**
     * Starts over when another workspace is selected or another account is signed in: no card, filter or error of the
     * old one stays. A card asked for before either was known (the address opens it at once) stays open.
     */
    private fun follow(): Boolean {
        val now = tasks.boards.board(address.boardId)
        if (now == address) return false
        val asked = state.value.openTaskId.takeIf { address.ref.place.isLearnedAs(now.ref.place) }
        address = now
        served = null
        placement = null
        if (asked == null) closeTask()
        reduce { BoardState(boardId, now.workspace, now.ref.viewer, permission, openTaskId = asked, priorityScale = priorityScale) }
        observe()
        asked?.let(::watch)
        return true
    }

    private suspend fun visible(visible: Boolean, fresh: Boolean) {
        if (!visible) {
            launch(POLL) {}
            return
        }
        if (!fresh && state.value.loaded) tasks.boards.refresh(address)
        val every = tasks.config.cardsPollEvery ?: return
        launch(POLL) {
            while (true) {
                delay(every)
                if (follow()) continue
                // A read asked for while a move is under way waits for it in the repository.
                if (state.value.loaded && !tasks.config.isPollPaused()) tasks.boards.refreshCards(address)
            }
        }
    }

    private fun observe() {
        val board = address
        val filter = state.value.filter.server
        launch(OBSERVE) {
            tasks.boards.refusal(board).collectLatest { refusal ->
                if (refusal != null) return@collectLatest refused(refusal)
                combine(tasks.boards.details(board), tasks.boards.cards(board, filter), ::Pair).collect { (details, cards) -> show(details, cards) }
            }
        }
    }

    private fun show(details: Resource<BoardResponse>, cards: Resource<BoardCardsResponse>) {
        val failure = details.problem() ?: cards.problem()
        // The refusal itself arrives through `refusal`; showing it here would keep the old cards for a frame.
        if (failure?.isAccessRefusal == true || failure.isAboutAnotherWorkspace && follow()) return
        if (cards is Resource.Ready) served = cards.data
        reduce {
            copy(
                board = details.dataOrNull() ?: board,
                error = cards.problem().takeIf { cards is Resource.Failed },
                staleError = (cards.problem() ?: details.problem()).takeIf { cards is Resource.Ready },
                loaded = cards is Resource.Ready,
            )
        }
        project()
    }

    /** Puts [served], with the placement of a move over it, into the state. */
    private fun project() {
        val answer = served
        val placed = placement?.takeIf { it.base == answer }
        placement = placed
        reduce {
            if (answer == null || !loaded) copy(columns = emptyList(), cards = emptyMap(), truncated = false)
            else copy(columns = orderedColumns(answer), cards = placed?.cards ?: assembleBoard(answer), truncated = answer.truncated == true)
        }
    }

    private fun refused(error: TasksError) {
        served = null
        placement = null
        val open = state.value.openTaskId
        closeTask()
        reduce { BoardState(boardId, workspace, viewer, permission, error = error, filter = filter, priorityScale = priorityScale) }
        if (open != null) emit(BoardEffect.OpenTaskRefused(error))
    }

    private suspend fun refresh() {
        val s = state.value
        reduce { copy(deferred = emptySet()) }
        when {
            s.error?.isAccessRefusal == true -> {
                val board = address
                // The refusal stays on screen until both reads succeed; then `refusal` turns null and the board is observed again.
                launch(REREAD) {
                    val answer = tasks.boards.reread(board, s.filter.server)
                    if (answer is StapelResult.Err && board == address) reduce { copy(error = answer.error.takeIf { it.isAccessRefusal } ?: error) }
                }
            }
            s.error != null -> {
                reduce { copy(error = null) }
                observe()
            }
            else -> tasks.boards.refresh(address)
        }
    }

    private fun filter(filter: BoardFilter) {
        val server = filter.server != state.value.filter.server
        reduce { copy(filter = filter) }
        if (!server || state.value.error?.isAccessRefusal == true) return
        placement = null
        served = null
        reduce { copy(loaded = false, error = null, staleError = null) }
        project()
        observe()
    }

    // ---- the open card

    private fun open(taskId: String?) {
        if (taskId == state.value.openTaskId) return
        if (taskId == null) return closeTask()
        if (state.value.error?.isAccessRefusal == true) return
        reduce { copy(openTaskId = taskId) }
        emit(BoardEffect.OpenTaskChanged(taskId))
        watch(taskId)
    }

    /** Closes the open card when it is refused or is not on this board. */
    private fun watch(taskId: String) {
        val board = address
        launch(OPEN) {
            tasks.boards.task(board, taskId).collect { r ->
                val refusal = r.problem()?.takeIf { it.isAccessRefusal }
                val elsewhere = r.dataOrNull()?.let { !it.boardId.equals(board.boardId, ignoreCase = true) } == true
                if (refusal == null && !elsewhere) return@collect
                // A refusal of the whole board is reported by `refused`, once.
                if (refusal != null && state.value.error?.isAccessRefusal == true) return@collect
                closeTask()
                if (refusal != null) emit(BoardEffect.OpenTaskRefused(refusal))
            }
        }
    }

    private fun closeTask() {
        if (state.value.openTaskId == null) return
        reduce { copy(openTaskId = null) }
        emit(BoardEffect.OpenTaskChanged(null))
        launch(OPEN) {}
    }

    // ---- writes

    private fun move(intent: BoardIntent.Move) {
        val base = served ?: return
        val shown = state.value
        val from = shown.cards.columnOf(intent.taskId) ?: return
        val target = shown.columns.firstOrNull { it.key == intent.toColumn } ?: return
        val moved = applyMove(shown.cards, intent.taskId, target.key, intent.index, target.category)
        if (moved == shown.cards) return
        val board = address
        placement = Placement(base, moved)
        reduce { copy(cards = moved, move = CardMove(intent.taskId, from, target.key), deferred = deferred - intent.taskId) }
        launch {
            val answer = tasks.boards.move(board, intent.taskId, target.key, intent.index)
            if (board != address || state.value.move?.taskId != intent.taskId) return@launch
            val ended = when (answer) {
                is StapelResult.Err -> Ended(MoveOutcome.Failed, error = answer.error)
                is StapelResult.Ok -> when (val a = answer.value) {
                    MoveAnswer.Applied -> Ended(MoveOutcome.Applied)
                    MoveAnswer.Deferred -> Ended(MoveOutcome.Deferred)
                    is MoveAnswer.Denied -> Ended(MoveOutcome.Denied, a.reasonKey)
                }
            }
            val kept = ended.outcome == MoveOutcome.Applied || ended.outcome == MoveOutcome.Deferred
            reduce {
                copy(
                    move = move?.copy(outcome = ended.outcome, reasonKey = ended.reasonKey, error = ended.error),
                    deferred = if (ended.outcome == MoveOutcome.Deferred) deferred + intent.taskId else deferred,
                )
            }
            if (!kept) {
                placement = null
                project()
            }
            emit(BoardEffect.Moved(ended.outcome))
        }
    }

    private class Ended(val outcome: MoveOutcome, val reasonKey: String? = null, val error: TasksError? = null)

    private fun create(intent: BoardIntent.CreateTask) {
        if (intent.title.isBlank() || intent.column in state.value.creatingIn) return
        val board = address
        reduce { copy(creatingIn = creatingIn + intent.column, createErrors = createErrors - intent.column) }
        launch {
            val answer = tasks.boards.createTask(board, intent.column, intent.title)
            if (board != address) return@launch
            reduce { copy(creatingIn = creatingIn - intent.column) }
            when (answer) {
                is StapelResult.Ok -> {
                    reduce { copy(created = created + (intent.column to (created[intent.column] ?: 0) + 1)) }
                    emit(BoardEffect.TaskCreated(intent.column, answer.value.id))
                }
                is StapelResult.Err -> reduce { copy(createErrors = createErrors + (intent.column to answer.error)) }
            }
        }
    }

    private fun reorder(keys: List<String>) {
        val board = address
        reduce { copy(savingColumns = true, reorderError = null) }
        launch {
            val answer = tasks.boards.reorderColumns(board, keys)
            if (board != address) return@launch
            reduce { copy(savingColumns = false, reorderError = (answer as? StapelResult.Err)?.error) }
            if (answer is StapelResult.Ok) emit(BoardEffect.ColumnsReordered)
        }
    }

    private fun addColumn(column: ColumnDraft) {
        if (column.effectiveKey.isEmpty()) return
        val board = address
        reduce { copy(addingColumn = true, addColumnError = null) }
        launch {
            val answer = tasks.boards.addColumn(board, column)
            if (board != address) return@launch
            reduce { copy(addingColumn = false, columnsAdded = columnsAdded + answer.added, addColumnError = (answer as? StapelResult.Err)?.error) }
            if (answer is StapelResult.Ok) emit(BoardEffect.ColumnAdded)
        }
    }

    private companion object {
        const val OBSERVE = "observe"
        const val POLL = "poll"
        const val OPEN = "open"
        const val REREAD = "reread"
    }
}

/** The read was refused here because its workspace or account is not the current one: start over instead of showing an error. */
internal val TasksError?.isAboutAnotherWorkspace: Boolean get() = this?.reason == TasksErrorReason.WorkspaceChanged

/** Why the last read failed, whether or not older data is held. */
internal fun Resource<*>.problem(): TasksError? {
    val error: StapelError? = when (this) {
        is Resource.Failed -> error
        is Resource.Ready -> freshness.refreshError
        is Resource.Loading -> null
    }
    return error?.let(TasksError::of)
}
