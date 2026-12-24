package stapel.tasks.presentation

import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.result.state.dataOrNull
import stapel.tasks.StapelTasks
import stapel.tasks.TasksPermission
import stapel.tasks.api.model.BoardPresetResponse
import stapel.tasks.api.model.BoardResponse
import stapel.tasks.board.ColumnDraft
import stapel.tasks.error.TasksError
import stapel.tasks.internal.Place

/**
 * State of [BoardsPresenter].
 *
 * @property workspace the workspace the list belongs to.
 * @property viewer the account the list was read by, null while it is not known. A screen keeps nothing typed for
 *   one [workspace] and account when either changes.
 * @property permission what the person may do.
 * @property boards the boards; empty also while [loading] or after an [error].
 * @property loading true until the first read settled.
 * @property error why there is no list.
 * @property staleError why the list could not be read again; [boards] is the earlier answer.
 * @property presets the shapes a board can be created from (those with columns).
 * @property presetsError why the presets could not be read; custom columns still work.
 * @property creating a board is being created.
 * @property created how many boards were created here: the form closes when it grows.
 * @property createError why the last board was not created.
 * @property archiving the board being archived.
 * @property archiveError why the last board was not archived.
 */
public data class BoardsState(
    val workspace: String? = null,
    val viewer: String? = null,
    val permission: TasksPermission = TasksPermission.View,
    val boards: List<BoardResponse> = emptyList(),
    val loading: Boolean = true,
    val error: TasksError? = null,
    val staleError: TasksError? = null,
    val presets: List<BoardPresetResponse> = emptyList(),
    val presetsError: TasksError? = null,
    val creating: Boolean = false,
    val created: Int = 0,
    val createError: TasksError? = null,
    val archiving: String? = null,
    val archiveError: TasksError? = null,
)

/** Intents of [BoardsPresenter]. */
public sealed interface BoardsIntent {
    /** The screen came to the front: a workspace switch is noticed and the list read again. */
    public data object Shown : BoardsIntent

    /** Reads the list again. */
    public data object Refresh : BoardsIntent

    /** Forgets the last create error (the form was opened or closed). */
    public data object CreateFormOpened : BoardsIntent

    /** Creates a board; ignored without [TasksPermission.canManage] or a name. */
    public data class Create(
        /** The board's name. */
        val name: String,
        /** The preset's key; null = [columns]. */
        val preset: String?,
        /** The board's own columns, used when [preset] is null; those without a name are left out. */
        val columns: List<ColumnDraft> = emptyList(),
    ) : BoardsIntent

    /** Archives a board; ignored without [TasksPermission.canManage]. */
    public data class Archive(
        /** The board. */
        val boardId: String,
    ) : BoardsIntent
}

/** Effects of [BoardsPresenter]. */
public sealed interface BoardsEffect {
    /** A board was created here. */
    public data class Created(
        /** The board. */
        val board: BoardResponse,
        /** The preset it was made from, null for its own columns. */
        val preset: String?,
    ) : BoardsEffect

    /** A board was archived here. */
    public data class Archived(
        /** The board. */
        val boardId: String,
    ) : BoardsEffect
}

/** The boards of the selected workspace, creating one and archiving one. */
public class BoardsPresenter(
    private val tasks: StapelTasks,
    context: PresenterContext,
) : Presenter<BoardsState, BoardsIntent, BoardsEffect>(
    tasks.boards.place.let { BoardsState(it.workspace, it.viewer, tasks.config.permission.value) },
    context,
) {
    init {
        launch { tasks.config.permission.collect { reduce { copy(permission = it) } } }
        launch { tasks.boards.places.collect { follow() } }
        launch {
            tasks.boards.vocabulary().collect { r ->
                reduce {
                    copy(
                        presets = r.dataOrNull()?.presets.orEmpty().filter { !it.columns.isNullOrEmpty() },
                        presetsError = (r as? Resource.Failed)?.let { TasksError.of(it.error) },
                    )
                }
            }
        }
        observe()
    }

    override suspend fun handle(intent: BoardsIntent) {
        if (follow()) return
        val s = state.value
        when (intent) {
            BoardsIntent.Shown -> if (!s.loading) reload()
            BoardsIntent.Refresh -> reload()
            BoardsIntent.CreateFormOpened -> reduce { copy(createError = null) }
            is BoardsIntent.Create -> if (s.permission.canManage && !s.creating) create(intent)
            is BoardsIntent.Archive -> if (s.permission.canManage && s.archiving == null) archive(intent.boardId)
        }
    }

    private val place: Place get() = state.value.let { Place(it.workspace, it.viewer) }

    /** Starts over when another workspace is selected or another account is signed in; true when one is. */
    private fun follow(): Boolean {
        val now = tasks.boards.place
        if (now == place) return false
        reduce { BoardsState(now.workspace, now.viewer, permission, presets = presets, presetsError = presetsError) }
        observe()
        return true
    }

    private suspend fun reload() {
        if (state.value.error != null) {
            reduce { copy(loading = true, error = null) }
            observe()
        } else {
            tasks.boards.refreshBoards(state.value.workspace)
        }
    }

    private fun observe() {
        val workspace = state.value.workspace
        launch(OBSERVE) {
            tasks.boards.boards(workspace).collect { r ->
                if (r.problem().isAboutAnotherWorkspace && follow()) return@collect
                when (r) {
                    is Resource.Loading -> Unit
                    is Resource.Ready -> {
                        val failure = r.freshness.refreshError?.let(TasksError::of)
                        if (failure?.isAccessRefusal == true) refused(failure)
                        else reduce { copy(boards = r.data, loading = false, error = null, staleError = failure) }
                    }
                    is Resource.Failed -> refused(TasksError.of(r.error))
                }
            }
        }
    }

    private fun refused(failure: TasksError) {
        reduce { copy(boards = emptyList(), loading = false, error = failure, staleError = null) }
    }

    private fun create(intent: BoardsIntent.Create) {
        val columns = intent.columns.filter { it.name.isNotBlank() && it.effectiveKey.isNotEmpty() }
        if (intent.name.isBlank() || intent.preset == null && columns.isEmpty()) return
        val from = place
        val workspace = from.workspace
        reduce { copy(creating = true, createError = null) }
        launch {
            val answer = when (val preset = intent.preset) {
                null -> tasks.boards.createBoard(workspace, intent.name, columns)
                else -> tasks.boards.createBoard(workspace, intent.name, preset)
            }
            if (place != from) return@launch
            when (answer) {
                is StapelResult.Ok -> {
                    reduce { copy(creating = false, created = created + 1) }
                    emit(BoardsEffect.Created(answer.value, intent.preset))
                }
                is StapelResult.Err -> reduce { copy(creating = false, createError = answer.error) }
            }
        }
    }

    private fun archive(boardId: String) {
        val board = tasks.boards.board(boardId)
        reduce { copy(archiving = boardId, archiveError = null) }
        launch {
            val answer = tasks.boards.archiveBoard(board)
            if (place != board.ref.place) return@launch
            when (answer) {
                is StapelResult.Ok -> {
                    reduce { copy(archiving = null) }
                    emit(BoardsEffect.Archived(boardId))
                }
                is StapelResult.Err -> reduce { copy(archiving = null, archiveError = answer.error) }
            }
        }
    }

    private companion object {
        const val OBSERVE = "observe"
    }
}
