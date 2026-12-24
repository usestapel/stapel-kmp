package stapel.tasks.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.CollectEffects
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.navigation.compose.ScreenScope
import stapel.runtime.TimeZoneProvider
import stapel.tasks.StapelTasks
import stapel.tasks.api.model.BoardResponse
import stapel.tasks.board.columnOf
import stapel.tasks.error.TasksError
import stapel.tasks.presentation.BoardEffect
import stapel.tasks.presentation.BoardIntent
import stapel.tasks.presentation.BoardPresenter
import stapel.tasks.presentation.BoardState
import stapel.tasks.presentation.BoardsEffect
import stapel.tasks.presentation.BoardsIntent
import stapel.tasks.presentation.BoardsPresenter
import stapel.tasks.presentation.TaskEffect
import stapel.tasks.presentation.TaskIntent
import stapel.tasks.presentation.TaskPresenter
import stapel.ui.rememberTrack
import kotlin.reflect.KClass
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/**
 * Creates this library's presenters for `rememberPresenter` from one [StapelTasks]; other types go to
 * [next]. [BoardPresenter] takes the board id, [TaskPresenter] the board and card ids.
 */
public class TasksPresenterFactory(private val tasks: StapelTasks, private val next: PresenterFactory? = null) : PresenterFactory {
    /** The kanban presenter of [type], or [next]'s for any other type. */
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = when (type) {
        BoardsPresenter::class -> BoardsPresenter(tasks, context)
        BoardPresenter::class -> BoardPresenter(tasks, context, args[0] as String)
        TaskPresenter::class -> TaskPresenter(tasks, context, args[0] as String, args[1] as String)
        else -> next?.create(type, context, args) ?: error("TasksPresenterFactory cannot create ${type.simpleName}")
    } as P
}

/** Provides a [TasksPresenterFactory] over [tasks] (chained to the factory already provided) to [content]. */
@Composable
public fun ProvideTasksPresenters(tasks: StapelTasks, content: @Composable () -> Unit) {
    val outer = LocalPresenterFactory.current
    val factory = remember(tasks, outer) { TasksPresenterFactory(tasks, outer) }
    CompositionLocalProvider(LocalPresenterFactory provides factory, content = content)
}

/** Provides [LocalTasksClock] from the app's [clock] and time zone; the moment is refreshed every minute. */
@Composable
public fun ProvideTasksClock(clock: Clock, zones: TimeZoneProvider, content: @Composable () -> Unit) {
    val zoneId by zones.timeZoneId.collectAsState()
    var now by remember(clock) { mutableStateOf(clock.now()) }
    LaunchedEffect(clock) {
        while (true) {
            delay(1.minutes)
            now = clock.now()
        }
    }
    val zone = remember(zoneId) {
        try {
            TimeZone.of(zoneId)
        } catch (_: IllegalArgumentException) {
            TimeZone.UTC
        }
    }
    CompositionLocalProvider(LocalTasksClock provides TasksClock(now, zone), content = content)
}

/**
 * What the screens tell the app.
 *
 * @property onBoardCreated a board was created here.
 * @property onOpenTaskChange a card was opened (its id) or closed (null) over the board (the first argument).
 * @property onOpenTaskRefused the open card was closed because the server refused it or its board (403, 404).
 */
public class TasksCallbacks(
    public val onBoardCreated: (BoardResponse) -> Unit = {},
    public val onOpenTaskChange: (boardId: String, taskId: String?) -> Unit = { _, _ -> },
    public val onOpenTaskRefused: (TasksError) -> Unit = {},
)

/** `tasks.boards` bound to [tasks]. */
@Composable
public fun ScreenScope.Boards(tasks: StapelTasks, callbacks: TasksCallbacks = TasksCallbacks()) {
    ProvideTasksPresenters(tasks) {
        val presenter = rememberPresenter<BoardsPresenter>()
        val state by presenter.collectState()
        val track = rememberTrack()
        presenter.CollectEffects { effect ->
            when (effect) {
                is BoardsEffect.Created -> {
                    track(TasksUiEvents.BoardCreated.with("preset" to (effect.preset ?: "custom")))
                    callbacks.onBoardCreated(effect.board)
                }
                is BoardsEffect.Archived -> Unit
            }
        }
        WhileStarted(presenter) { if (it) presenter.dispatch(BoardsIntent.Shown) }
        LocalTasksScreens.current.Boards(state, presenter.dispatchFrom(state) { it.workspace to it.viewer }) { navigator.navigate(BoardRoute(it)) }
    }
}

/** `tasks.board` bound to [tasks]; its cards are read again on a timer while the screen is in front. */
@Composable
public fun ScreenScope.Board(tasks: StapelTasks, route: BoardRoute, callbacks: TasksCallbacks = TasksCallbacks()) {
    ProvideTasksPresenters(tasks) {
        val presenter = rememberPresenter<BoardPresenter>(route.boardId)
        val state by presenter.collectState()
        val track = rememberTrack()
        // The open card outlives the presenter: a new one (the system ended the app's process) opens it again.
        var shown by rememberSaveable(route.boardId) { mutableStateOf<String?>(null) }
        LaunchedEffect(presenter) { shown?.let { presenter.dispatch(BoardIntent.OpenTask(it)) } }
        presenter.CollectEffects { effect ->
            when (effect) {
                is BoardEffect.OpenTaskChanged -> if (effect.taskId != shown) {
                    shown = effect.taskId
                    callbacks.onOpenTaskChange(route.boardId, effect.taskId)
                }
                is BoardEffect.OpenTaskRefused -> callbacks.onOpenTaskRefused(effect.error)
                is BoardEffect.TaskCreated -> track(TasksUiEvents.TaskCreated)
                is BoardEffect.Moved -> track(TasksUiEvents.TaskMoved.with("outcome" to effect.outcome.name.lowercase()))
                BoardEffect.ColumnAdded, BoardEffect.ColumnsReordered -> Unit
            }
        }
        WhileStarted(presenter) { presenter.dispatch(BoardIntent.Visible(it)) }
        // The address opens its card once: a card that was closed is not opened again by turning the device.
        var opened by rememberSaveable { mutableStateOf<String?>(null) }
        LaunchedEffect(route.taskId) {
            if (route.taskId != null && route.taskId != opened) presenter.dispatch(BoardIntent.OpenTask(route.taskId))
            opened = route.taskId
        }
        val back = { if (!navigator.back()) navigator.replace(BoardsRoute) }
        val dispatch = presenter.dispatchFrom(state) { it.workspace to it.viewer }
        LocalTasksScreens.current.Board(state, dispatch, back) { taskId -> OpenTask(route.boardId, taskId, state, dispatch) }
    }
}

@Composable
private fun OpenTask(boardId: String, taskId: String, board: BoardState, onBoard: (BoardIntent) -> Unit) {
    val presenter = rememberPresenter<TaskPresenter>(boardId, taskId)
    val state by presenter.collectState()
    val track = rememberTrack()
    DisposableEffect(presenter) {
        presenter.dispatch(TaskIntent.Visible(true))
        onDispose { presenter.dispatch(TaskIntent.Visible(false)) }
    }
    presenter.CollectEffects { effect ->
        when (effect) {
            TaskEffect.StepAdded -> Unit
            is TaskEffect.StepSet -> track(TasksUiEvents.ChecklistStateChanged.with("state" to effect.state.wire))
            TaskEffect.CommentAdded -> track(TasksUiEvents.CommentAdded)
            is TaskEffect.Assigned -> track(TasksUiEvents.TaskAssigned.with("count" to effect.count.toString()))
            TaskEffect.Archived -> onBoard(BoardIntent.OpenTask(null))
        }
    }
    val column = board.cards.columnOf(taskId)
    val cards = board.cards[column].orEmpty()
    val place = TaskPlace(
        columns = board.columns, column = column, index = cards.indexOfFirst { it.id == taskId }, count = cards.size,
        canMove = board.canMoveCards && column != null, canReorder = board.canReorderCards && column != null,
        priorityScale = board.priorityScale, featureDefinitions = board.board?.featureDefs.orEmpty(),
    )
    LocalTasksScreens.current.Task(
        state, place, presenter.dispatchFrom(state) { it.workspace to it.viewer },
        onMove = { to, index -> onBoard(BoardIntent.Move(taskId, to, index)) },
        onClose = { onBoard(BoardIntent.OpenTask(null)) },
    )
}

/**
 * Sends what is done on a screen that shows [shown], unless the presenter has moved to another workspace or account
 * ([place]) since: a text saved by leaving its field is not another account's to write.
 */
private fun <S : Any, I : Any> Presenter<S, I, *>.dispatchFrom(shown: S, place: (S) -> Any): (I) -> Unit =
    { intent -> if (place(state.value) == place(shown)) dispatch(intent) }

/** Tells [onChange] when the screen comes to the front and when it leaves it. */
@Composable
private fun WhileStarted(owner: Any, onChange: (Boolean) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(owner, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                onChange(true)
                awaitCancellation()
            } finally {
                onChange(false)
            }
        }
    }
}
