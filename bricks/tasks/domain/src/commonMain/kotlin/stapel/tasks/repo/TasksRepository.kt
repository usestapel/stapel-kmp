package stapel.tasks.repo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import stapel.cache.BoundEntry
import stapel.cache.QuerySpec
import stapel.cache.StapelCache
import stapel.network.deliver
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.tasks.TasksConfig
import stapel.tasks.api.TasksApi
import stapel.tasks.api.TasksInvalidation
import stapel.tasks.api.TasksKeys
import stapel.tasks.api.TasksOperations
import stapel.tasks.api.model.ArchivedResponse
import stapel.tasks.api.model.BoardCardsResponse
import stapel.tasks.api.model.BoardCreateRequest
import stapel.tasks.api.model.BoardResponse
import stapel.tasks.api.model.BoardVocabularyResponse
import stapel.tasks.api.model.ChecklistItemCreateRequest
import stapel.tasks.api.model.ChecklistItemResponse
import stapel.tasks.api.model.ChecklistItemStateRequest
import stapel.tasks.api.model.ColumnCreateRequest
import stapel.tasks.api.model.ColumnReorderRequest
import stapel.tasks.api.model.ColumnResponse
import stapel.tasks.api.model.CommentCreateRequest
import stapel.tasks.api.model.CommentResponse
import stapel.tasks.api.model.PatchedTaskUpdateRequest
import stapel.tasks.api.model.TaskAssignRequest
import stapel.tasks.api.model.TaskCreateRequest
import stapel.tasks.api.model.TaskMoveRequest
import stapel.tasks.api.model.TaskResponse
import stapel.tasks.board.ChecklistState
import stapel.tasks.board.ColumnDraft
import stapel.tasks.error.TasksError
import stapel.tasks.internal.BoardLedger
import stapel.tasks.internal.BoardRef
import stapel.tasks.internal.Place
import stapel.tasks.internal.StartedWrite
import stapel.tasks.internal.boardPattern
import stapel.tasks.internal.canonicalId
import stapel.tasks.internal.planned
import stapel.tasks.internal.scoped
import stapel.tasks.internal.selectedWorkspaceSpec
import stapel.tasks.internal.workspacePattern
import stapel.wire.CallWorkspace
import stapel.wire.KeyPattern

/**
 * A board in the workspace and by the account it is read in. Made by [TasksRepository.board]; every call takes one, so an
 * answer can never be filed under another workspace.
 */
public class BoardAddress internal constructor(internal val ref: BoardRef) {
    /** The board id. */
    public val boardId: String get() = ref.boardId

    /** The workspace the board was addressed in, null for no selection. */
    public val workspace: String? get() = ref.workspace

    /** Equal when the board, the workspace and the account are. */
    override fun equals(other: Any?): Boolean = other is BoardAddress && other.ref == ref

    /** Consistent with [equals]. */
    override fun hashCode(): Int = ref.hashCode()

    /** Debug form. */
    override fun toString(): String = "BoardAddress(${ref.boardId} in ${ref.workspace})"
}

/**
 * The part of a board's filter the server applies.
 *
 * @property category one of the column categories, null for all.
 * @property assigneeId a user id, null for anyone.
 */
public data class CardsFilter(val category: String? = null, val assigneeId: String? = null)

/** What the server answered to a move it understood. */
public sealed interface MoveAnswer {
    /** The card is where it was put. */
    public data object Applied : MoveAnswer

    /** Somebody has to approve the move; the server has not moved the card. */
    public data object Deferred : MoveAnswer

    /**
     * The board's rules forbid the move.
     *
     * @property reasonKey the key of the sentence that says why, when it is known.
     */
    public data class Denied(val reasonKey: String?) : MoveAnswer
}

/**
 * Boards, cards, comments and checklists of the selected workspace.
 *
 * Every cache key but the vocabulary's starts with the workspace. A read is made in the selected workspace only,
 * and its answer is dropped when the workspace changed meanwhile. A write is sent as the workspace it was made
 * in, whichever is selected by then, and never by another account or while the account is not known. A 403 or 404 on
 * a board or its cards drops everything held about that board in that workspace ([refusal]); its reads are not sent again until [reread]. Any other failure keeps what
 * is held. A read of a board never answers with a state older than a write made through this class.
 */
public class TasksRepository internal constructor(
    private val api: TasksApi,
    private val cache: StapelCache,
    private val config: TasksConfig,
    private val scope: CoroutineScope,
) {
    private val ledger = BoardLedger()

    /** The selected workspace now; null for no selection. */
    public val workspace: String? get() = config.workspace()?.takeIf { it.isNotBlank() }

    /** [workspace] and the account now. */
    internal val place: Place get() = Place(workspace, config.viewer())

    /** [place] now and after each move of the cache to another workspace or account. */
    internal val places: Flow<Place> =
        cache.observe(selectedWorkspaceSpec) { StapelResult.Ok(workspace.orEmpty()) as StapelResult<String, TasksError> }
            .map { place }.distinctUntilChanged()

    /**
     * [workspace] now and after each move the cache makes with it (`stapel-workspaces` moves it). An app that
     * selects the workspace without moving the cache is asked again when it comes to the foreground; a board on
     * screen also asks on its timer, and every screen at the next intent.
     */
    public val workspaces: Flow<String?> = places.map { it.workspace }.distinctUntilChanged()

    /** The address of [boardId] in the selected workspace. */
    public fun board(boardId: String): BoardAddress = BoardAddress(BoardRef(workspace, canonicalId(boardId.trim()), config.viewer()))

    // ---- reads

    /** The presets, categories and priority scale of the deployment; the same in every workspace. */
    public fun vocabulary(): Flow<Resource<BoardVocabularyResponse>> = cache.observe(
        planned(TasksOperations.getBoardsPresets.id, TasksKeys.getBoardsPresets(), BoardVocabularyResponse.serializer()),
    ) { api.getBoardsPresets() }

    /** The boards of [workspace]. A 403 or 404 drops everything held for the workspace. */
    public fun boards(workspace: String?): Flow<Resource<List<BoardResponse>>> = cache.observe(boardsSpec(workspace)) {
        val answer = inWorkspace(workspace) { api.listBoards() }
        if (answer.isRefusal() && cache.peek(boardsSpec(workspace)) != null) scope.launch { cache.remove(workspacePattern(workspace)) }
        answer
    }

    /** Why the server refuses the board; null while it does not. */
    public fun refusal(board: BoardAddress): Flow<TasksError?> = ledger.refusals.map { it[board.ref] }.distinctUntilChanged()

    /** The board itself: its name, columns and custom field definitions. */
    public fun details(board: BoardAddress): Flow<Resource<BoardResponse>> =
        cache.observe(detailsSpec(board.ref)) { boardRead(board.ref) { api.getBoards(board.boardId) } }

    /** The board's cards by column. */
    public fun cards(board: BoardAddress, filter: CardsFilter = CardsFilter()): Flow<Resource<BoardCardsResponse>> =
        cache.observe(cardsSpec(board.ref, filter)) { boardRead(board.ref) { readCards(board, filter) } }

    /** One card in full. A 403 or 404 drops what is held about the card. */
    public fun task(board: BoardAddress, taskId: String): Flow<Resource<TaskResponse>> =
        cache.observe(taskSpec(board.ref, taskId)) { taskRead(board.ref, taskId) { api.getTasks(taskId) } }

    /** The card's checklist. A 403 or 404 drops the checklist only: what is held about the card is the card's own read to refuse. */
    public fun checklist(board: BoardAddress, taskId: String): Flow<Resource<List<ChecklistItemResponse>>> {
        val spec = planned(
            TasksOperations.listTasksChecklist.id, scoped(TasksKeys.listTasksChecklist(taskId), board.ref),
            ListSerializer(ChecklistItemResponse.serializer()),
        )
        return cache.observe(spec) { partRead(board.ref, spec) { api.listTasksChecklist(taskId) } }
    }

    /** The card's comments, oldest first; refused as [checklist] is. */
    public fun comments(board: BoardAddress, taskId: String): Flow<Resource<List<CommentResponse>>> {
        val spec = planned(
            TasksOperations.listTasksComments.id, scoped(TasksKeys.listTasksComments(taskId), board.ref),
            ListSerializer(CommentResponse.serializer()),
        )
        return cache.observe(spec) { partRead(board.ref, spec) { api.listTasksComments(taskId) } }
    }

    /** Reads the boards of [workspace] again where they are observed. */
    public suspend fun refreshBoards(workspace: String?) {
        cache.invalidate(KeyPattern.exact(boardsSpec(workspace).key))
    }

    /** Reads the observed cards of [board] again; joins a read under way. */
    public suspend fun refreshCards(board: BoardAddress) {
        cache.invalidate(scoped(KeyPattern.of("tasks", "cards"), board.ref))
    }

    /** Reads a card, its checklist and its comments again where they are observed. */
    public suspend fun refreshTask(board: BoardAddress, taskId: String) {
        for (pattern in taskPatterns(board.ref, taskId)) cache.invalidate(pattern)
    }

    /** Reads everything observed about [board] again. */
    public suspend fun refresh(board: BoardAddress) {
        cache.invalidate(boardPattern(board.ref))
    }

    /**
     * Asks the server about a refused [board] again: only when the board and its cards both answer is the
     * refusal lifted, for every screen that shows the board.
     */
    public suspend fun reread(board: BoardAddress, filter: CardsFilter = CardsFilter()): StapelResult<Unit, TasksError> = coroutineScope {
        val ref = board.ref
        val heldDetails = cache.bind(detailsSpec(ref))
        val heldCards = cache.bind(cardsSpec(ref, filter))
        val details = async { inWorkspace(ref.workspace, ref.viewer) { api.getBoards(board.boardId) } }
        val cards = async { inWorkspace(ref.workspace, ref.viewer) { readCards(board, filter) } }
        val boardAnswer = details.await()
        val cardsAnswer = cards.await()
        if (boardAnswer is StapelResult.Ok && cardsAnswer is StapelResult.Ok) {
            heldDetails.write(boardAnswer.value)
            heldCards.write(cardsAnswer.value)
            ledger.refusals.update { it - ref }
            refreshBoards(ref.workspace)
            return@coroutineScope StapelResult.Ok(Unit)
        }
        val errors = listOfNotNull(boardAnswer.failure(), cardsAnswer.failure())
        val error = errors.firstOrNull { it.isAccessRefusal } ?: errors.first()
        if (error.isAccessRefusal) ledger.refusals.update { it + (ref to error) }
        StapelResult.Err(error)
    }

    // ---- writes: each finishes in the app's scope once it was started

    /** Creates a board from a preset. */
    public suspend fun createBoard(workspace: String?, name: String, preset: String): StapelResult<BoardResponse, TasksError> =
        createBoard(workspace, BoardCreateRequest(name = name.trim(), preset = preset))

    /** Creates a board with its own [columns]. */
    public suspend fun createBoard(workspace: String?, name: String, columns: List<ColumnDraft>): StapelResult<BoardResponse, TasksError> =
        createBoard(
            workspace,
            BoardCreateRequest(
                name = name.trim(),
                columns = columns.map { column ->
                    buildJsonObject {
                        put("key", column.effectiveKey)
                        put("name", column.name.trim())
                        put("category", column.category)
                        column.wipLimit?.let { put("wip_limit", it) }
                    }
                },
            ),
        )

    private suspend fun createBoard(workspace: String?, body: BoardCreateRequest): StapelResult<BoardResponse, TasksError> = detached(workspace) { write ->
        write.sent { api.createBoards(body) }.also { if (it is StapelResult.Ok) refreshBoards(workspace) }
    }

    /** Archives [board]: it leaves the list, nothing is deleted. */
    public suspend fun archiveBoard(board: BoardAddress): StapelResult<ArchivedResponse, TasksError> = detached(board.workspace, board.ref.viewer) { write ->
        val listed = cache.bind(boardsSpec(board.workspace))
        write.sent { api.deleteBoards(board.boardId) }.also { answer ->
            if (answer is StapelResult.Ok) {
                listed.update { boards -> boards.filterNot { it.id == board.boardId } }
                refreshBoards(board.workspace)
            }
        }
    }

    /** Creates a card at the end of [column]. */
    public suspend fun createTask(board: BoardAddress, column: String, title: String): StapelResult<TaskResponse, TasksError> =
        write(board, TasksOperations.createBoardsTasks.id) {
            api.createBoardsTasks(board.boardId, TaskCreateRequest(title = title.trim(), column = column))
        }

    /** Moves a card to [index] of [toColumn], counted without the card itself; null = at the end. */
    public suspend fun move(board: BoardAddress, taskId: String, toColumn: String, index: Int?): StapelResult<MoveAnswer, TasksError> {
        val answer = write(board, TasksOperations.tasksMove.id) { api.tasksMove(taskId, TaskMoveRequest(toColumn, index)) }
        return when (answer) {
            is StapelResult.Ok -> StapelResult.Ok(
                when (answer.value.result) {
                    "applied" -> MoveAnswer.Applied
                    "deferred" -> MoveAnswer.Deferred
                    // An answer this version does not know must not leave the card where the server may not have put it.
                    else -> MoveAnswer.Denied(answer.value.reasonKey?.takeIf { it.isNotBlank() })
                },
            )
            is StapelResult.Err ->
                // The server says "denied" with a 409 whose body is not an error envelope; the pipeline keeps the status only.
                if (answer.error.status == 409) StapelResult.Ok(MoveAnswer.Denied(answer.error.code.value.takeIf { it.startsWith("error.") }))
                else answer
        }
    }

    /** Changes the named fields of a card. Writes to one card are sent one at a time, in order. */
    public suspend fun updateTask(board: BoardAddress, taskId: String, change: PatchedTaskUpdateRequest): StapelResult<TaskResponse, TasksError> =
        writeCard(board, taskId, TasksOperations.patchTasks.id) { api.patchTasks(taskId, change) }

    /** Replaces the card's assignees. */
    public suspend fun assign(board: BoardAddress, taskId: String, userIds: List<String>): StapelResult<TaskResponse, TasksError> =
        writeCard(board, taskId, TasksOperations.tasksAssign.id) { api.tasksAssign(taskId, TaskAssignRequest(userIds)) }

    private suspend fun writeCard(
        board: BoardAddress,
        taskId: String,
        operationId: String,
        send: suspend () -> StapelResult<TaskResponse, StapelError>,
    ): StapelResult<TaskResponse, TasksError> = detached(board.workspace, board.ref.viewer) { write ->
        settle(board, operationId) {
            ledger.inOrder(board.ref, taskId, prepare = { cache.bind(taskSpec(board.ref, taskId)) }) { held ->
                write.sent(send).also { if (it is StapelResult.Ok) held.write(it.value) }
            }
        }
    }

    /** Archives a card: it leaves the board, nothing is deleted. */
    public suspend fun archiveTask(board: BoardAddress, taskId: String): StapelResult<ArchivedResponse, TasksError> =
        write(board, TasksOperations.deleteTasks.id) { api.deleteTasks(taskId) }

    /** Adds a checklist step. */
    public suspend fun addStep(board: BoardAddress, taskId: String, text: String): StapelResult<ChecklistItemResponse, TasksError> =
        write(board, TasksOperations.createTasksChecklist.id, cards = true) {
            api.createTasksChecklist(taskId, ChecklistItemCreateRequest(text = text.trim()))
        }

    /** Sets the state of a checklist step. */
    public suspend fun setStep(
        board: BoardAddress,
        taskId: String,
        stepId: String,
        state: ChecklistState,
    ): StapelResult<ChecklistItemResponse, TasksError> = write(board, TasksOperations.tasksChecklistState.id, cards = true) {
        api.tasksChecklistState(taskId, stepId, ChecklistItemStateRequest(state.wire))
    }

    /** Adds a comment. */
    public suspend fun addComment(board: BoardAddress, taskId: String, body: String): StapelResult<CommentResponse, TasksError> =
        write(board, TasksOperations.createTasksComments.id) { api.createTasksComments(taskId, CommentCreateRequest(body.trim())) }

    /** Adds a column at the end of the board. */
    public suspend fun addColumn(board: BoardAddress, column: ColumnDraft): StapelResult<ColumnResponse, TasksError> =
        write(board, TasksOperations.createBoardsColumns.id) {
            api.createBoardsColumns(
                board.boardId,
                ColumnCreateRequest(key = column.effectiveKey, name = column.name.trim(), category = column.category, wipLimit = column.wipLimit),
            )
        }

    /** Puts the columns in the order of [keys]. */
    public suspend fun reorderColumns(board: BoardAddress, keys: List<String>): StapelResult<List<ColumnResponse>, TasksError> =
        write(board, TasksOperations.boardsColumnsReorder.id) { api.boardsColumnsReorder(board.boardId, ColumnReorderRequest(keys)) }

    // ---- how a call is made

    private suspend fun readCards(board: BoardAddress, filter: CardsFilter) =
        api.getBoardsCards(board.boardId, assigneeId = filter.assigneeId, category = filter.category)

    /** A read: [send] is made as [workspace] while that is the selected one; an answer that arrives after a change is dropped. */
    private suspend fun <T> inWorkspace(
        workspace: String?,
        viewer: String? = config.viewer(),
        send: suspend () -> StapelResult<T, StapelError>,
    ): StapelResult<T, TasksError> {
        if (!isCurrent(workspace, viewer)) return StapelResult.Err(TasksError.workspaceChanged())
        val answer = withContext(CallWorkspace(workspace)) { send() }
        return if (isCurrent(workspace, viewer)) answer.typed() else StapelResult.Err(TasksError.workspaceChanged())
    }

    /**
     * Sends this write as the workspace it was made in, also when another one is selected by now. Not sent for
     * another account, nor while either account is not known (it could be another one), nor when it was made before
     * a workspace was selected: a call without the header is the server's guess.
     */
    private suspend fun <T> StartedWrite.sent(send: suspend () -> StapelResult<T, StapelError>): StapelResult<T, TasksError> {
        val now = config.viewer()
        if (viewer == null || now == null) return StapelResult.Err(TasksError.accountUnknown())
        if (viewer != now || workspaceId == null && workspace != null) return StapelResult.Err(TasksError.workspaceChanged())
        val answer = deliver(send)
        return if (isBy(viewer)) answer.typed() else StapelResult.Err(TasksError.workspaceChanged())
    }

    private fun isCurrent(workspace: String?, viewer: String?): Boolean = this.workspace == workspace && isBy(viewer)

    /** For reads: an account id that is not known yet does not count as another account. */
    private fun isBy(viewer: String?): Boolean {
        val now = config.viewer()
        return viewer == null || now == null || viewer == now
    }

    private suspend fun <T> boardRead(ref: BoardRef, send: suspend () -> StapelResult<T, StapelError>): StapelResult<T, TasksError> {
        ledger.refusals.value[ref]?.let { return StapelResult.Err(it) }
        val listed = cache.bind(boardsSpec(ref.workspace))
        val answer = ledger.settled(ref) { inWorkspace(ref.workspace, ref.viewer, send) }
        // Refused while this read was under way: its answer must not refill what was dropped.
        ledger.refusals.value[ref]?.let { return StapelResult.Err(it) }
        answer.failure()?.takeIf { it.isAccessRefusal }?.let { refuse(ref, it, listed) }
        return answer
    }

    private suspend fun taskRead(ref: BoardRef, taskId: String, send: suspend () -> StapelResult<TaskResponse, StapelError>): StapelResult<TaskResponse, TasksError> =
        readOnBoard(ref, send).also { answer ->
            if (answer.isRefusal() && cache.peek(taskSpec(ref, taskId)) != null) scope.launch { dropTask(ref, taskId) }
        }

    /** A read of a part of a card. Its refusal removes its own entry: removing the card's would have all of them read again, and refused again. */
    private suspend fun <T> partRead(ref: BoardRef, spec: QuerySpec<T>, send: suspend () -> StapelResult<T, StapelError>): StapelResult<T, TasksError> =
        readOnBoard(ref, send).also { answer ->
            if (answer.isRefusal() && cache.peek(spec) != null) scope.launch { cache.remove(KeyPattern.exact(spec.key)) }
        }

    private suspend fun <T> readOnBoard(ref: BoardRef, send: suspend () -> StapelResult<T, StapelError>): StapelResult<T, TasksError> {
        ledger.refusals.value[ref]?.let { return StapelResult.Err(it) }
        val answer = ledger.settled(ref) { inWorkspace(ref.workspace, ref.viewer, send) }
        return ledger.refusals.value[ref]?.let { StapelResult.Err(it) } ?: answer
    }

    /** The refusal first, so that a read started by the removal is answered here and not sent. */
    private fun refuse(ref: BoardRef, error: TasksError, listed: BoundEntry<List<BoardResponse>>) {
        ledger.refusals.update { it + (ref to error) }
        scope.launch {
            cache.remove(boardPattern(ref))
            listed.update { boards -> boards.filterNot { it.id == ref.boardId } }
        }
    }

    private suspend fun dropTask(ref: BoardRef, taskId: String) {
        for (pattern in taskPatterns(ref, taskId)) cache.remove(pattern)
    }

    private fun taskPatterns(ref: BoardRef, taskId: String): List<KeyPattern> =
        listOf(TasksKeys.getTasks(taskId), TasksKeys.listTasksChecklist(taskId), TasksKeys.listTasksComments(taskId))
            .map { KeyPattern.exact(scoped(it, ref)) }

    private suspend fun <T> write(
        board: BoardAddress,
        operationId: String,
        cards: Boolean = false,
        send: suspend () -> StapelResult<T, StapelError>,
    ): StapelResult<T, TasksError> = detached(board.workspace, board.ref.viewer) { write -> settle(board, operationId, cards) { write.sent(send) } }

    /** Makes reads of [board] wait for [write], and has what it changed read again. */
    private suspend fun <T> settle(
        board: BoardAddress,
        operationId: String,
        cards: Boolean = false,
        write: suspend () -> StapelResult<T, TasksError>,
    ): StapelResult<T, TasksError> {
        val ref = board.ref
        val answer = ledger.writing(ref, write)
        // A failed write may still have reached the server, so its board is read again as well.
        for (pattern in TasksInvalidation.after(operationId)) cache.invalidate(scoped(pattern, ref))
        if (cards) refreshCards(board)
        return answer
    }

    /**
     * Runs a write made in [workspace] now by [viewer] in the app's scope. It starts before this returns to its caller's
     * dispatcher, so two writes of one card queue in the order they were made, not in the order a pool runs them.
     */
    private suspend fun <T> detached(workspace: String?, viewer: String? = config.viewer(), block: suspend (StartedWrite) -> T): T {
        val write = StartedWrite(workspace, viewer)
        return scope.async(start = CoroutineStart.UNDISPATCHED) { block(write) }.await()
    }

    private fun boardsSpec(workspace: String?): QuerySpec<List<BoardResponse>> =
        planned(TasksOperations.listBoards.id, scoped(TasksKeys.listBoards(), workspace), ListSerializer(BoardResponse.serializer()))

    private fun detailsSpec(ref: BoardRef): QuerySpec<BoardResponse> =
        planned(TasksOperations.getBoards.id, scoped(TasksKeys.getBoards(ref.boardId), ref), BoardResponse.serializer())

    private fun cardsSpec(ref: BoardRef, filter: CardsFilter): QuerySpec<BoardCardsResponse> = planned(
        TasksOperations.getBoardsCards.id,
        scoped(TasksKeys.getBoardsCards(ref.boardId, assigneeId = filter.assigneeId, category = filter.category), ref),
        BoardCardsResponse.serializer(),
    )

    private fun taskSpec(ref: BoardRef, taskId: String): QuerySpec<TaskResponse> =
        planned(TasksOperations.getTasks.id, scoped(TasksKeys.getTasks(taskId), ref), TaskResponse.serializer())
}

private fun <T> StapelResult<T, StapelError>.typed(): StapelResult<T, TasksError> = when (this) {
    is StapelResult.Ok -> this
    is StapelResult.Err -> StapelResult.Err(TasksError.of(error))
}

private fun StapelResult<*, TasksError>.failure(): TasksError? = (this as? StapelResult.Err)?.error

private fun StapelResult<*, TasksError>.isRefusal(): Boolean = failure()?.isAccessRefusal == true
