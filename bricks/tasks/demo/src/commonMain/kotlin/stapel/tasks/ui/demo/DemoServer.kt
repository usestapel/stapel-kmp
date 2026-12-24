package stapel.tasks.ui.demo

import kotlinx.serialization.json.jsonPrimitive
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.StapelError
import stapel.result.StapelResult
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
import stapel.tasks.api.model.MoveResponse
import stapel.tasks.api.model.PatchedTaskUpdateRequest
import stapel.tasks.api.model.TaskAssignRequest
import stapel.tasks.api.model.TaskCreateRequest
import stapel.tasks.api.model.TaskMoveRequest
import stapel.tasks.api.model.TaskResponse
import stapel.wire.ApiTransport
import stapel.wire.BinaryBody
import stapel.wire.Maybe
import stapel.wire.OperationCall
import stapel.wire.OperationSpec
import kotlin.time.Instant

/** The tasks backend in memory: seeded boards, and every change stays until the story is left. */
internal class DemoServer(
    private var boards: List<BoardResponse>,
    private var cards: List<TaskResponse>,
    private val vocabulary: BoardVocabularyResponse,
    private val now: Instant,
) : ApiTransport {
    private var steps = mapOf<String, List<ChecklistItemResponse>>()
    private var comments = mapOf<String, List<CommentResponse>>()
    private var ids = 100

    init {
        steps = cards.associate { it.id to it.checklist.orEmpty() }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
        val answer = answer(spec.id, call.pathParams, call.body)
        return if (answer == null) StapelResult.Err(spec.errors.domain(ErrorEnvelope(ErrorCode("error.404.not_found"), 404, ErrorParams(emptyMap()))))
        else StapelResult.Ok(answer as T)
    }

    override suspend fun <B, R, E : StapelError> download(
        spec: OperationSpec<B, Unit, E>,
        call: OperationCall<B>,
        consume: suspend (BinaryBody) -> R,
    ): StapelResult<R, E> = error("the tasks backend serves no files")

    override fun url(spec: OperationSpec<*, *, *>, call: OperationCall<*>): String = error("the tasks backend redirects nowhere")

    private fun answer(operation: String, path: List<String>, body: Any?): Any? {
        val id = path.firstOrNull().orEmpty()
        return when (operation) {
            "tasks_api_v1_boards_list" -> boards
            "tasks_api_v1_boards_presets_retrieve" -> vocabulary
            "tasks_api_v1_boards_create" -> createBoard(body as BoardCreateRequest)
            "tasks_api_v1_boards_destroy" -> ArchivedResponse("archived").also { boards = boards.filter { it.id != id } }
            "tasks_api_v1_boards_retrieve" -> boards.firstOrNull { it.id == id }
            "tasks_api_v1_boards_cards_retrieve" -> boards.firstOrNull { it.id == id }?.let { board ->
                BoardCardsResponse(id, board.columns, cards.filter { it.boardId == id && it.isArchived != true }.groupBy { it.column })
            }
            "tasks_api_v1_boards_columns_create" -> addColumn(id, body as ColumnCreateRequest)
            "tasks_api_v1_boards_columns_reorder_create" -> reorder(id, (body as ColumnReorderRequest).keys.orEmpty())
            "tasks_api_v1_boards_tasks_create" -> createTask(id, body as TaskCreateRequest)
            "tasks_api_v1_tasks_move_create" -> move(id, body as TaskMoveRequest)
            "tasks_api_v1_tasks_retrieve" -> cards.firstOrNull { it.id == id }
            "tasks_api_v1_tasks_partial_update" -> change(id) { patched(it, body as PatchedTaskUpdateRequest) }
            "tasks_api_v1_tasks_assign_create" -> change(id) { it.copy(assigneeIds = (body as TaskAssignRequest).assigneeIds) }
            "tasks_api_v1_tasks_destroy" -> ArchivedResponse("archived").also { change(id) { it.copy(isArchived = true) } }
            "tasks_api_v1_tasks_checklist_list" -> steps[id].orEmpty()
            "tasks_api_v1_tasks_checklist_create" -> {
                val step = ChecklistItemResponse(newId(), (body as ChecklistItemCreateRequest).text, "pending", steps[id].orEmpty().size)
                setSteps(id, steps[id].orEmpty() + step)
                step
            }
            "tasks_api_v1_tasks_checklist_state_create" -> {
                setSteps(id, steps[id].orEmpty().map { if (it.id == path[1]) it.copy(state = (body as ChecklistItemStateRequest).state) else it })
                steps[id].orEmpty().firstOrNull { it.id == path[1] }
            }
            "tasks_api_v1_tasks_comments_list" -> comments[id].orEmpty()
            "tasks_api_v1_tasks_comments_create" -> {
                val comment = CommentResponse(newId(), id, "u1", (body as CommentCreateRequest).body, now)
                comments = comments + (id to comments[id].orEmpty() + comment)
                comment
            }
            else -> null
        }
    }

    private fun newId() = "n${ids++}"

    private fun change(id: String, by: (TaskResponse) -> TaskResponse): TaskResponse? {
        cards = cards.map { if (it.id == id) by(it) else it }
        return cards.firstOrNull { it.id == id }
    }

    private fun setSteps(id: String, list: List<ChecklistItemResponse>) {
        steps = steps + (id to list)
        change(id) { it.copy(checklist = list) }
    }

    private fun patched(card: TaskResponse, change: PatchedTaskUpdateRequest) = card.copy(
        title = change.title.or(card.title) ?: card.title,
        description = change.description.or(card.description) ?: card.description,
        priority = change.priority.or(card.priority),
        dueAt = change.dueAt.or(card.dueAt),
    )

    private fun <T> Maybe<T>.or(held: T): T = if (this is Maybe.Present) value else held

    private fun createBoard(request: BoardCreateRequest): BoardResponse {
        val id = newId()
        val preset = vocabulary.presets.orEmpty().firstOrNull { it.key == request.preset }?.columns.orEmpty()
        val columns = preset.map { ColumnResponse(newId(), id, it.key, it.name, it.nameKey.orEmpty(), 0, it.category, it.wipLimit) } +
            request.columns.orEmpty().map {
                fun text(key: String) = it[key]?.jsonPrimitive?.content.orEmpty()
                ColumnResponse(newId(), id, text("key"), text("name"), "", 0, text("category"), text("wip_limit").toIntOrNull())
            }
        val board = BoardResponse(id = id, workspaceId = null, name = request.name, slug = id, columns = columns.mapIndexed { i, c -> c.copy(order = i) }, createdAt = now)
        boards = boards + board
        return board
    }

    private fun setColumns(board: String, columns: List<ColumnResponse>) {
        boards = boards.map { if (it.id == board) it.copy(columns = columns.mapIndexed { i, c -> c.copy(order = i) }) else it }
    }

    private fun addColumn(board: String, request: ColumnCreateRequest): ColumnResponse {
        val held = boards.first { it.id == board }.columns.orEmpty()
        val column = ColumnResponse(newId(), board, request.key, request.name, "", held.size, request.category, request.wipLimit)
        setColumns(board, held + column)
        return column
    }

    private fun reorder(board: String, keys: List<String>): List<ColumnResponse> {
        val held = boards.first { it.id == board }.columns.orEmpty()
        setColumns(board, keys.mapNotNull { key -> held.firstOrNull { it.key == key } })
        return boards.first { it.id == board }.columns.orEmpty()
    }

    private fun createTask(board: String, request: TaskCreateRequest): TaskResponse {
        val column = request.column ?: boards.first { it.id == board }.columns.orEmpty().first().key
        val card = TaskResponse(
            id = newId(), boardId = board, column = column, category = "active", position = (ids * 100).toString(), title = request.title,
            description = "", creatorId = "u1", createdAt = now,
        )
        cards = cards + card
        return card
    }

    private fun move(id: String, request: TaskMoveRequest): MoveResponse? {
        val card = cards.firstOrNull { it.id == id } ?: return null
        val group = cards.filter { it.boardId == card.boardId && it.column == request.toColumn && it.id != id }.sortedBy { it.position.toInt() }.toMutableList()
        group.add((request.index ?: group.size).coerceIn(0, group.size), card.copy(column = request.toColumn))
        val placed = group.mapIndexed { i, c -> c.copy(position = i.toString()) }.associateBy { it.id }
        cards = cards.map { placed[it.id] ?: it }
        return MoveResponse("applied")
    }
}
