@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.tasks

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import stapel.cache.ManagedStapelCache
import stapel.cache.QuerySpec
import stapel.wire.CacheKey
import stapel.tasks.api.TasksContract
import stapel.tasks.api.TasksKeys
import kotlinx.serialization.builtins.ListSerializer
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.WorkspacePartitions
import stapel.cache.WorkspaceScope
import stapel.mvi.PresenterContext
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.tasks.api.TasksApiClient
import stapel.tasks.api.TasksOperations
import stapel.tasks.api.model.ArchivedResponse
import stapel.tasks.api.model.BoardCardsResponse
import stapel.tasks.api.model.BoardPresetResponse
import stapel.tasks.api.model.BoardResponse
import stapel.tasks.api.model.BoardVocabularyResponse
import stapel.tasks.api.model.ColumnResponse
import stapel.tasks.api.model.MoveResponse
import stapel.tasks.api.model.PresetColumnResponse
import stapel.tasks.api.model.PriorityLevelResponse
import stapel.tasks.api.model.TaskMoveRequest
import stapel.tasks.api.model.TaskResponse
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.ApiTransport
import stapel.wire.CallAccount
import stapel.wire.CallWorkspace
import stapel.wire.OperationCall
import stapel.wire.OperationSpec
import stapel.wire.WireJson
import kotlin.io.encoding.Base64
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Operation ids used by the tests. */
internal object Ops {
    val BOARDS: String = TasksOperations.listBoards.id
    val PRESETS: String = TasksOperations.getBoardsPresets.id
    val CREATE_BOARD: String = TasksOperations.createBoards.id
    val ARCHIVE_BOARD: String = TasksOperations.deleteBoards.id
    val BOARD: String = TasksOperations.getBoards.id
    val CARDS: String = TasksOperations.getBoardsCards.id
    val TASK: String = TasksOperations.getTasks.id
    val CHECKLIST: String = TasksOperations.listTasksChecklist.id
    val COMMENTS: String = TasksOperations.listTasksComments.id
    val MOVE: String = TasksOperations.tasksMove.id
    val CREATE_TASK: String = TasksOperations.createBoardsTasks.id
    val PATCH_TASK: String = TasksOperations.patchTasks.id
    val ASSIGN: String = TasksOperations.tasksAssign.id
    val ARCHIVE_TASK: String = TasksOperations.deleteTasks.id
    val ADD_STEP: String = TasksOperations.createTasksChecklist.id
    val SET_STEP: String = TasksOperations.tasksChecklistState.id
    val ADD_COMMENT: String = TasksOperations.createTasksComments.id
    val ADD_COLUMN: String = TasksOperations.createBoardsColumns.id
    val REORDER: String = TasksOperations.boardsColumnsReorder.id
}

internal const val BOARD_ID: String = "11111111-1111-4111-8111-111111111111"
internal const val OTHER_BOARD_ID: String = "22222222-2222-4222-8222-222222222222"

internal fun column(key: String, order: Int, category: String = "active", boardId: String = BOARD_ID): ColumnResponse =
    ColumnResponse(id = "c-$key", boardId = boardId, key = key, name = key, nameKey = "", order = order, category = category)

internal val columns: List<ColumnResponse> = listOf(column("todo", 0, "backlog"), column("doing", 1), column("done", 2, "done"))

internal fun board(id: String = BOARD_ID, name: String = "Board", archived: Boolean = false): BoardResponse =
    BoardResponse(id = id, workspaceId = null, name = name, slug = "board", columns = columns, isArchived = archived)

internal fun card(
    id: String,
    column: String = "todo",
    position: String = "1",
    title: String = "Card $id",
    boardId: String = BOARD_ID,
    archived: Boolean = false,
    priority: Int? = null,
): TaskResponse = TaskResponse(
    id = id, boardId = boardId, column = column, category = "active", position = position, title = title, description = "",
    creatorId = null, isArchived = archived, priority = priority,
)

internal fun value(value: Any?): FakeAnswer = FakeAnswer.Value(value)

internal fun refusal(code: String, status: Int): FakeAnswer =
    FakeAnswer.Refusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(emptyMap()), serverText = code))

internal val forbidden: FakeAnswer = refusal("error.403.tasks_forbidden", 403)
internal val boardGone: FakeAnswer = refusal("error.404.tasks_board_not_found", 404)
internal val taskGone: FakeAnswer = refusal("error.404.tasks_task_not_found", 404)
internal val offline: FakeAnswer = FakeAnswer.Failure(TransportFailure.Offline("test"))
internal val signedOut: FakeAnswer = FakeAnswer.Failure(TransportFailure.Unauthenticated())

/** A token that names [account], as the backend's do: without one nothing is written. */
internal fun accessTokenOf(account: String): String =
    "e30." + Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("{\"user_id\":\"$account\"}".encodeToByteArray()) + ".sig"

/**
 * Holds the answers of an operation until its gate opens. As the pipeline does, it sends a call made as an account
 * only while [signedIn] is that one (`WorkspaceHeaderTest` has the real pipeline).
 */
internal class HeldTransport(private val inner: FakeApiTransport, private val signedIn: () -> String?) : ApiTransport by inner {
    private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

    /** Every call with the workspace it was made as; "not said" = the header would name whichever is selected. */
    val sentAs = mutableListOf<Pair<String, String?>>()

    fun hold(operationId: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gates[operationId] = it }

    override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
        currentCoroutineContext()[CallAccount]?.let { made ->
            if (made.id != signedIn()) return StapelResult.Err(spec.errors.transport(TransportFailure.Unauthenticated()))
        }
        sentAs += spec.id to currentCoroutineContext()[CallWorkspace].let { if (it == null) "not said" else it.id }
        // Decided when the request arrives, answered when the gate opens: what a slow server does.
        val answer = inner.execute(spec, call)
        gates.remove(spec.id)?.await()
        return answer
    }
}

/**
 * The library over a scripted transport and a memory cache. The board has three columns; [cards] may change between reads.
 *
 * @param partitions the cache keeps workspaces apart and [moveTo] moves it, as `stapel-workspaces` does.
 * @param appScope where writes run.
 */
internal class Fixture(
    private val scope: TestScope,
    pollEvery: Duration? = 15.seconds,
    permission: TasksPermission = TasksPermission.Manage,
    private val partitions: Boolean = false,
    appScope: CoroutineScope = scope.backgroundScope,
) {
    var workspace: String? = "ws-a"
    var viewer: String? = "me"
    var pollPaused: Boolean = false
    val permission = MutableStateFlow(permission)
    var cards: List<TaskResponse> = listOf(card("1"), card("2", position = "2"), card("3", column = "doing"))
    var boards: List<BoardResponse> = listOf(board(), board(OTHER_BOARD_ID, "Other"))

    val transport = FakeApiTransport()
    val held = HeldTransport(transport) { viewer }
    val cache: ManagedStapelCache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope.backgroundScope, clock = scope.virtualTimeClock(), workspaces = WorkspacePartitions().takeIf { partitions }))
    val tasks = StapelTasks(
        TasksApiClient(held), cache,
        TasksConfig({ workspace }, { viewer }, this.permission, pollEvery) { pollPaused },
        appScope,
    )
    val context = PresenterContext(scope.backgroundScope)

    init {
        transport.on(Ops.PRESETS) {
            value(
                BoardVocabularyResponse(
                    presets = listOf(BoardPresetResponse("empty"), BoardPresetResponse("simple", listOf(PresetColumnResponse("todo", "To do", "backlog")))),
                    priorityScale = listOf(PriorityLevelResponse(1, "tasks.priority.low")),
                ),
            )
        }
        transport.on(Ops.BOARDS) { value(boards) }
        transport.on(Ops.BOARD) { value(board()) }
        answerCards()
        transport.on(Ops.TASK) { call -> cards.firstOrNull { it.id == call.pathParams.single() }?.let(::value) ?: taskGone }
        transport.on(Ops.CHECKLIST) { value(emptyList<Any>()) }
        transport.on(Ops.COMMENTS) { value(emptyList<Any>()) }
        transport.on(Ops.MOVE) { call ->
            applyOnServer(call)
            value(MoveResponse("applied"))
        }
        transport.on(Ops.ARCHIVE_TASK) { value(ArchivedResponse("archived")) }
    }

    fun answerCards() {
        transport.on(Ops.CARDS) { value(BoardCardsResponse(BOARD_ID, columns, cards.groupBy { it.column })) }
    }

    /** The server puts the card at the end of its new column. */
    fun applyOnServer(call: OperationCall<*>) {
        val id = call.pathParams.single()
        val to = (call.body as TaskMoveRequest).toColumn
        cards = cards.map { if (it.id == id) it.copy(column = to, position = "9") else it }
    }

    suspend fun signIn() {
        cache.setAccount("me")
        if (partitions) cache.setWorkspace("me", WorkspaceScope.Of(workspace!!))
        settle()
    }

    /** Reads wait, then requests name [to], then its data opens. */
    suspend fun moveTo(to: String) {
        cache.setWorkspace("me", WorkspaceScope.Pending)
        settle()
        workspace = to
        cache.setWorkspace("me", WorkspaceScope.Of(to))
    }

    /** Another account takes over: the session names it, then its data opens. */
    suspend fun signInAs(account: String?) {
        viewer = account
        cache.setAccount(account)
        settle()
    }

    fun settle() = scope.runCurrent()

    fun pass(time: Duration) {
        scope.advanceTimeBy(time)
        scope.runCurrent()
    }

    fun count(operationId: String): Int = transport.calls.count { it.first == operationId }

    fun bodies(operationId: String): List<Any?> = transport.calls.filter { it.first == operationId }.map { it.second.body }
}

/** The cache entries the library keeps, spelled the way it spells them: a changed layout must change here. */
internal fun Fixture.boardsSpecOf(workspace: String = "ws-a"): QuerySpec<List<BoardResponse>> = QuerySpec(
    CacheKey.of("tasks", "ws=$workspace", "boards"),
    ListSerializer(BoardResponse.serializer()), TasksContract.SCHEMA_SHA256,
)

internal fun Fixture.cardsSpecOf(workspace: String): QuerySpec<BoardCardsResponse> = QuerySpec(
    CacheKey.of("tasks", "ws=$workspace", "b=$BOARD_ID", "u=me", "cards", BOARD_ID),
    BoardCardsResponse.serializer(), TasksContract.SCHEMA_SHA256,
)

internal fun Fixture.taskSpecOf(workspace: String, taskId: String): QuerySpec<TaskResponse> = QuerySpec(
    TasksKeys.getTasks(taskId).let { CacheKey.of("tasks", "ws=$workspace", "b=$BOARD_ID", "u=me", *it.path.toTypedArray()) },
    TaskResponse.serializer(), TasksContract.SCHEMA_SHA256,
)
