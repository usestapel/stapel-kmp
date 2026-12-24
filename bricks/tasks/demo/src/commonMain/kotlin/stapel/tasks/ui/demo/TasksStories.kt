package stapel.tasks.ui.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.datetime.TimeZone
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.mvi.PresenterContext
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.ServerRefusal
import stapel.result.TransportFailure
import stapel.result.text.ErrorTextResolver
import stapel.runtime.Untracked
import stapel.showcase.CanvasOptions
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import stapel.tasks.StapelTasks
import stapel.tasks.TasksConfig
import stapel.tasks.TasksPermission
import stapel.tasks.api.TasksApiClient
import stapel.tasks.api.model.BoardPresetResponse
import stapel.tasks.api.model.BoardResponse
import stapel.tasks.api.model.BoardVocabularyResponse
import stapel.tasks.api.model.ChecklistItemResponse
import stapel.tasks.api.model.ColumnResponse
import stapel.tasks.api.model.CommentResponse
import stapel.tasks.api.model.PresetColumnResponse
import stapel.tasks.api.model.TaskResponse
import stapel.tasks.board.columnOf
import stapel.tasks.error.TasksError
import stapel.tasks.presentation.BoardIntent
import stapel.tasks.presentation.BoardPresenter
import stapel.tasks.presentation.BoardState
import stapel.tasks.presentation.BoardsPresenter
import stapel.tasks.presentation.BoardsState
import stapel.tasks.presentation.CardMove
import stapel.tasks.presentation.MoveOutcome
import stapel.tasks.presentation.TaskEffect
import stapel.tasks.presentation.TaskPresenter
import stapel.tasks.presentation.TaskState
import stapel.tasks.ui.BoardScreen
import stapel.tasks.ui.BoardsScreen
import stapel.tasks.ui.LocalTasksClock
import stapel.tasks.ui.LocalTasksSlots
import stapel.tasks.ui.TaskPlace
import stapel.tasks.ui.TaskSheet
import stapel.tasks.ui.TasksAssigneePicker
import stapel.tasks.ui.TasksClock
import stapel.tasks.ui.TasksPeople
import stapel.tasks.ui.TasksSlots
import stapel.tasks.ui.TasksUiBundle
import stapel.tasks.ui.tasksErrorCatalogs
import stapel.ui.LocalStapelErrorText
import stapel.ui.StapelToggle
import stapel.ui.skin.ToggleKind
import stapel.wire.WireJson
import kotlin.time.Clock
import kotlin.time.Instant

private val today = Instant.parse("2026-01-10T12:00:00Z")
private val stopped = object : Clock {
    override fun now(): Instant = today
}
private val ru = listOf(StoryState.Default, StoryState("ru", "Russian", locale = "ru"))
private val wide = ru + StoryState("wide", "Side by side", width = 1200.dp)

private fun story(id: String, title: String, screen: String, states: List<StoryState> = emptyList(), content: @Composable StoryScope.() -> Unit): Story =
    Story(
        id, title, "Kanban", StoryKind.Screen, states = states, covers = setOf(StoryTarget.Screen(screen)),
        canvas = CanvasOptions(padding = 0.dp, height = 780.dp), content = content,
    )

private const val BOARD = "b1"
private val names = mapOf("u1" to "Ann Lee", "u2" to "Omar Diaz", "u3" to "Mia Novak")

private fun column(key: String, name: String, order: Int, category: String, limit: Int? = null, board: String = BOARD) = ColumnResponse(
    id = "$board-$key", boardId = board, key = key, name = name, nameKey = if (key == "review") "" else "tasks.column.$key", order = order, category = category, wipLimit = limit,
)

private fun columns(board: String) = listOf(
    column("todo", "To do", 0, "backlog", board = board), column("in_progress", "In progress", 1, "active", limit = 1, board = board),
    column("review", "Print check", 2, "review", board = board), column("done", "Done", 3, "done", board = board),
)

private val boards = listOf(BOARD to "Spring catalogue", "b2" to "Office move").map { (id, name) ->
    BoardResponse(id = id, workspaceId = null, name = name, slug = id, columns = columns(id), createdAt = Instant.parse("2026-01-02T09:00:00Z"))
}

private fun card(id: String, column: String, position: Int, title: String) = TaskResponse(
    id = id, boardId = BOARD, column = column, category = "active", position = position.toString(), title = title, description = "", creatorId = "u1",
    createdAt = Instant.parse("2026-01-05T10:30:00Z"),
)

private val steps = listOf("Collect samples" to "done", "Ask the printer" to "failed", "Send two options" to "pending").mapIndexed { i, (text, state) ->
    ChecklistItemResponse("s$i", text, state, i)
}
private val cards = listOf(
    card("t1", "todo", 0, "Pick a colour for the cover")
        .copy(priority = 3, dueAt = Instant.parse("2026-01-08T00:00:00Z"), checklist = steps, assigneeIds = listOf("u1", "u2"), description = "It has to work in print and on screen."),
    card("t2", "todo", 1, "Write the introduction").copy(dueAt = Instant.parse("2026-01-20T00:00:00Z"), blockedByIds = listOf("t1")),
    card("t3", "in_progress", 0, "Photograph the garden furniture").copy(priority = 4, assigneeIds = listOf("u3")),
    card("t4", "in_progress", 1, "Check the price list"),
    card("t5", "review", 0, "Proof of page 12"),
)
private val vocabulary = BoardVocabularyResponse(
    presets = listOf(BoardPresetResponse("simple", columns("p").filter { it.key != "review" }.map { PresetColumnResponse(it.key, it.name, it.category, it.nameKey) })),
)

private val refused = TasksError.of(ServerRefusal(ErrorEnvelope(ErrorCode("error.403.tasks_forbidden"), 403, ErrorParams(emptyMap()))))
private val offline = TasksError.of(TransportFailure.Offline("demo"))

private val boardState = BoardState(
    BOARD, permission = TasksPermission.Manage, board = boards.first(), columns = columns(BOARD), loaded = true,
    cards = columns(BOARD).associate { c -> c.key to cards.filter { it.column == c.key } },
)
private val taskState = TaskState(
    "t1", permission = TasksPermission.Edit, task = cards.first(), checklist = steps, checklistLoading = false, commentsLoading = false,
    comments = listOf(CommentResponse("c1", "t1", "u2", "The second sample looks better.", Instant.parse("2026-01-09T15:04:00Z"))),
)
private val place = TaskPlace(columns(BOARD), "todo", index = 0, count = 2, canMove = true, canReorder = true)

private object SamplePeople : TasksPeople {
    @Composable
    override fun name(userId: String): String? = names[userId]
}

/** What a host puts in: its own people picker. */
private val samplePicker = TasksAssigneePicker { value, enabled, onChange ->
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        for ((id, name) in names) {
            StapelToggle(
                ToggleKind.Checkbox, id in value, { on -> onChange(if (on) value + id else value - id) }, name, enabled = enabled,
                event = Untracked("a story"),
            )
        }
    }
}

private fun demoTasks(scope: CoroutineScope): Pair<StapelTasks, suspend () -> Unit> {
    val cache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope, clock = stopped))
    val tasks = StapelTasks(TasksApiClient(DemoServer(boards, cards, vocabulary, today)), cache, TasksConfig(viewer = { "u1" }), scope)
    return tasks to { cache.setAccount("u1") }
}

/** The real presenters over [DemoServer]: everything can be tried, nothing leaves the story. */
@Composable
private fun LiveBoards(start: String?) {
    val scope = rememberCoroutineScope()
    val (tasks, signIn) = remember { demoTasks(scope) }
    LaunchedEffect(tasks) { signIn() }
    var open by remember { mutableStateOf(start) }
    val id = open
    if (id == null) {
        val presenter = remember { BoardsPresenter(tasks, PresenterContext(scope)) }
        val state by presenter.state.collectAsState()
        BoardsScreen(state, presenter::dispatch) { open = it }
    } else {
        val presenter = remember(id) { BoardPresenter(tasks, PresenterContext(scope), id) }
        val state by presenter.state.collectAsState()
        BoardScreen(state, presenter::dispatch, onBack = { open = null }) { LiveTask(tasks, scope, state, presenter::dispatch, it) }
    }
}

@Composable
private fun LiveTask(tasks: StapelTasks, scope: CoroutineScope, board: BoardState, onBoard: (BoardIntent) -> Unit, taskId: String) {
    val presenter = remember(taskId) { TaskPresenter(tasks, PresenterContext(scope), board.boardId, taskId) }
    val state by presenter.state.collectAsState()
    LaunchedEffect(presenter) { presenter.effects.collect { if (it == TaskEffect.Archived) onBoard(BoardIntent.OpenTask(null)) } }
    val column = board.cards.columnOf(taskId)
    val group = board.cards[column].orEmpty()
    TaskSheet(
        state, TaskPlace(board.columns, column, group.indexOfFirst { it.id == taskId }, group.size, board.canMoveCards, board.canReorderCards),
        presenter::dispatch, { to, index -> onBoard(BoardIntent.Move(taskId, to, index)) }, { onBoard(BoardIntent.OpenTask(null)) },
    )
}

private val stories: List<Story> = listOf(
    story("live", "A working board", "Board") { LiveBoards(BOARD) },
    story("live.boards", "A working boards list", "Boards") { LiveBoards(null) },
    story("boards.ready", "Boards", "Boards", ru) {
        BoardsScreen(BoardsState(permission = TasksPermission.Manage, boards = boards, loading = false), { event(it.toString()) }, { event("open $it") })
    },
    story("boards.viewer", "Boards, read only", "Boards") {
        BoardsScreen(BoardsState(permission = TasksPermission.View, boards = boards, loading = false), { event(it.toString()) }, { event("open $it") })
    },
    story("boards.empty", "Boards, none yet", "Boards", ru) {
        BoardsScreen(BoardsState(permission = TasksPermission.Manage, loading = false), { event(it.toString()) }, { event("open $it") })
    },
    story("board.ready", "Board", "Board", wide) { BoardScreen(boardState, { event(it.toString()) }, { event("back") }, {}) },
    story("board.moved", "Board, a move waits for approval", "Board") {
        BoardScreen(boardState.copy(move = CardMove("t1", "done", "todo", MoveOutcome.Deferred), deferred = setOf("t1")), { event(it.toString()) }, { event("back") }, {})
    },
    story("board.stale", "Board, earlier cards", "Board", ru) { BoardScreen(boardState.copy(staleError = offline), { event(it.toString()) }, { event("back") }, {}) },
    story("board.refused", "Board, refused", "Board", ru) {
        BoardScreen(BoardState(BOARD, permission = TasksPermission.Manage, error = refused), { event(it.toString()) }, { event("back") }, {})
    },
    story("task.ready", "Card", "Task", wide) { TaskSheet(taskState, place, { event(it.toString()) }, { to, at -> event("move to $to at $at") }, { event("close") }) },
    story("task.archived", "Card, archived", "Task", ru) {
        TaskSheet(
            taskState.copy(task = cards.first().copy(isArchived = true)), place, { event(it.toString()) }, { to, at -> event("move to $to at $at") }, { event("close") },
        )
    },
)

/** The stories of the kanban screens. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "tasks",
    title = "Tasks",
    stories = stories,
    environment = StoryEnvironment(
        bundles = listOf(TasksUiBundle),
        locales = listOf("en", "ru"),
        provide = { content ->
            CompositionLocalProvider(
                LocalStapelErrorText provides ErrorTextResolver(tasksErrorCatalogs()),
                LocalTasksSlots provides TasksSlots(people = SamplePeople, assignees = samplePicker),
                LocalTasksClock provides TasksClock(today, TimeZone.UTC),
            ) { content() }
        },
    ),
)
