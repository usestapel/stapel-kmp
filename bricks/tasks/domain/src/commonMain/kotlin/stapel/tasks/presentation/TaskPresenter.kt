package stapel.tasks.presentation

import kotlinx.coroutines.flow.collectLatest
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.result.state.dataOrNull
import stapel.tasks.StapelTasks
import stapel.tasks.TasksPermission
import stapel.tasks.api.model.ChecklistItemResponse
import stapel.tasks.api.model.CommentResponse
import stapel.tasks.api.model.PatchedTaskUpdateRequest
import stapel.tasks.api.model.TaskResponse
import stapel.tasks.board.ChecklistState
import stapel.tasks.error.TasksError
import stapel.tasks.repo.BoardAddress
import stapel.wire.Maybe
import kotlin.time.Instant

/** The fields of a card that are saved one by one. */
public enum class TaskField {
    /** The title. */
    Title,

    /** The description. */
    Description,

    /** The priority. */
    Priority,

    /** The due date. */
    Due,

    /** The assignees. */
    Assignees,
}

/** Why a card can only be read. */
public enum class ReadOnlyReason {
    /** The card is archived. */
    Archived,

    /** The person may not edit cards. */
    Permission,
}

/**
 * State of [TaskPresenter].
 *
 * @property taskId the card.
 * @property workspace the workspace it is read in.
 * @property viewer the account it is read by, null while it is not known.
 * @property permission what the person may do.
 * @property task the card, once read; a priority or date being saved is already in it.
 * @property error why there is no card.
 * @property staleError why the card could not be read again; [task] is the earlier answer.
 * @property saving fields being saved.
 * @property fieldErrors why a field was not saved.
 * @property checklist the steps.
 * @property checklistLoading true until the steps were read.
 * @property checklistError why the steps could not be read, a step not added or its state not set.
 * @property addingStep a step is being added.
 * @property savingSteps steps whose state is being set.
 * @property comments the comments, oldest first.
 * @property commentsLoading true until the comments were read.
 * @property commentsError why the comments could not be read or the last one not added.
 * @property sendingComment a comment is being sent.
 * @property stepsAdded how many steps were added here: a form clears its field when it grows.
 * @property commentsAdded how many comments were added here.
 * @property archiving the card is being archived.
 * @property archiveError why the card was not archived.
 */
public data class TaskState(
    val taskId: String,
    val workspace: String? = null,
    val viewer: String? = null,
    val permission: TasksPermission = TasksPermission.View,
    val task: TaskResponse? = null,
    val error: TasksError? = null,
    val staleError: TasksError? = null,
    val saving: Set<TaskField> = emptySet(),
    val fieldErrors: Map<TaskField, TasksError> = emptyMap(),
    val checklist: List<ChecklistItemResponse> = emptyList(),
    val checklistLoading: Boolean = true,
    val checklistError: TasksError? = null,
    val addingStep: Boolean = false,
    val savingSteps: Set<String> = emptySet(),
    val comments: List<CommentResponse> = emptyList(),
    val commentsLoading: Boolean = true,
    val commentsError: TasksError? = null,
    val sendingComment: Boolean = false,
    val stepsAdded: Int = 0,
    val commentsAdded: Int = 0,
    val archiving: Boolean = false,
    val archiveError: TasksError? = null,
) {
    /** Why the card cannot be changed; null when it can. An archived card says so to everyone. */
    val readOnly: ReadOnlyReason? get() = when {
        task?.isArchived == true -> ReadOnlyReason.Archived
        !permission.canEdit -> ReadOnlyReason.Permission
        else -> null
    }

    /** True when the card may be changed. */
    val editable: Boolean get() = task != null && readOnly == null
}

/** Intents of [TaskPresenter]. Those that change the card are ignored unless [TaskState.editable]. */
public sealed interface TaskIntent {
    /**
     * The card is on screen (true, also the state before the first intent) or was closed (false): a closed
     * card is not read. Saves already made are still sent.
     */
    public data class Visible(
        /** On screen. */
        val visible: Boolean,
    ) : TaskIntent

    /** Reads the card, its steps and comments again. */
    public data object Refresh : TaskIntent

    /** Saves the title; a blank or unchanged one is not sent. */
    public data class SaveTitle(
        /** The title. */
        val title: String,
    ) : TaskIntent

    /** Saves the description; an unchanged one is not sent. */
    public data class SaveDescription(
        /** The description. */
        val description: String,
    ) : TaskIntent

    /** Sets the priority; null removes it. */
    public data class SetPriority(
        /** A value of the deployment's scale, or null. */
        val priority: Int?,
    ) : TaskIntent

    /** Sets the due date; null removes it. */
    public data class SetDue(
        /** The moment, or null. */
        val due: Instant?,
    ) : TaskIntent

    /** Replaces the assignees. */
    public data class Assign(
        /** User ids. */
        val userIds: List<String>,
    ) : TaskIntent

    /** Adds a checklist step; blank text is not sent. */
    public data class AddStep(
        /** What to do. */
        val text: String,
    ) : TaskIntent

    /** Sets the state of a step. */
    public data class SetStep(
        /** The step. */
        val stepId: String,
        /** Its new state. */
        val state: ChecklistState,
    ) : TaskIntent

    /** Adds a comment; blank text is not sent. */
    public data class Comment(
        /** The text. */
        val body: String,
    ) : TaskIntent

    /** Archives the card. */
    public data object Archive : TaskIntent
}

/** Effects of [TaskPresenter]. */
public sealed interface TaskEffect {
    /** A step was added. */
    public data object StepAdded : TaskEffect

    /** The state of a step was set. */
    public data class StepSet(
        /** The state. */
        val state: ChecklistState,
    ) : TaskEffect

    /** A comment was added. */
    public data object CommentAdded : TaskEffect

    /** The assignees were replaced. */
    public data class Assigned(
        /** How many there are now. */
        val count: Int,
    ) : TaskEffect

    /** The card was archived: its screen has nothing more to do. */
    public data object Archived : TaskEffect
}

/**
 * One card in full. Every field is saved by itself, so a failure names its field; the saves of a card are
 * sent one at a time, in the order they were made. A priority or date shows at once and goes back to what
 * the server last confirmed when it is refused.
 *
 * Closing the card because it was refused is [BoardPresenter]'s part.
 *
 * @param boardId the board the card was opened from.
 * @param taskId the card.
 */
public class TaskPresenter(
    private val tasks: StapelTasks,
    context: PresenterContext,
    boardId: String,
    taskId: String,
) : Presenter<TaskState, TaskIntent, TaskEffect>(
    tasks.boards.place.let { TaskState(taskId, it.workspace, it.viewer, tasks.config.permission.value) },
    context,
) {
    private var address: BoardAddress = tasks.boards.board(boardId)

    /** The card as the server last described it. */
    private var served: TaskResponse? = null

    /** Fields shown before the server confirmed them, oldest first. */
    private var pending: List<Pending> = emptyList()

    private class Pending(val field: TaskField, val apply: (TaskResponse) -> TaskResponse)

    private var observing = false

    /** The last text sent for a field, so that leaving a field and closing the card do not send it twice. */
    private val sent = mutableMapOf<TaskField, String>()

    init {
        launch { tasks.config.permission.collect { reduce { copy(permission = it) } } }
        launch { tasks.boards.places.collect { follow() } }
        observe()
    }

    override suspend fun handle(intent: TaskIntent) {
        if (follow()) return
        if (intent is TaskIntent.Visible) return visible(intent.visible)
        if (intent == TaskIntent.Refresh) return refresh()
        val s = state.value
        val card = s.task
        if (!s.editable || card == null) return
        when (intent) {
            TaskIntent.Refresh, is TaskIntent.Visible -> Unit
            is TaskIntent.SaveTitle -> intent.title.trim().let { if (it.isNotEmpty()) saveText(TaskField.Title, it, card.title) }
            is TaskIntent.SaveDescription -> saveText(TaskField.Description, intent.description, card.description)
            is TaskIntent.SetPriority -> if (intent.priority != card.priority) {
                save(TaskField.Priority, PatchedTaskUpdateRequest(priority = Maybe.Present(intent.priority))) { it.copy(priority = intent.priority) }
            }
            is TaskIntent.SetDue -> if (intent.due != card.dueAt) {
                save(TaskField.Due, PatchedTaskUpdateRequest(dueAt = Maybe.Present(intent.due))) { it.copy(dueAt = intent.due) }
            }
            is TaskIntent.Assign -> if (intent.userIds != card.assigneeIds.orEmpty()) assign(intent.userIds)
            is TaskIntent.AddStep -> if (intent.text.isNotBlank() && !s.addingStep) addStep(intent.text)
            is TaskIntent.SetStep -> if (intent.stepId !in s.savingSteps) setStep(intent.stepId, intent.state)
            is TaskIntent.Comment -> if (intent.body.isNotBlank() && !s.sendingComment) comment(intent.body)
            TaskIntent.Archive -> if (!s.archiving) archive()
        }
    }

    /** Starts over when another workspace is selected or another account is signed in; true when one is. */
    private fun follow(): Boolean {
        val now = tasks.boards.board(address.boardId)
        if (now == address) return false
        address = now
        served = null
        pending = emptyList()
        sent.clear()
        reduce { TaskState(taskId, now.workspace, now.ref.viewer, permission) }
        observe()
        return true
    }

    private suspend fun refresh() {
        if (state.value.error != null) {
            reduce { TaskState(taskId, workspace, viewer, permission) }
            observe()
        } else {
            tasks.boards.refreshTask(address, state.value.taskId)
        }
    }

    private fun visible(visible: Boolean) {
        if (visible == observing) return
        if (visible) {
            reduce { copy(error = null, archiveError = null, fieldErrors = emptyMap(), checklistError = null, commentsError = null) }
            observe()
        } else {
            observing = false
            for (key in listOf(OBSERVE_TASK, OBSERVE_CHECKLIST, OBSERVE_COMMENTS)) launch(key) {}
        }
    }

    private fun observe() {
        observing = true
        val board = address
        val taskId = state.value.taskId
        launch(OBSERVE_TASK) {
            tasks.boards.task(board, taskId).collectLatest { r ->
                val problem = r.problem()
                if (problem?.isAccessRefusal == true) return@collectLatest refused(problem)
                if (problem.isAboutAnotherWorkspace && follow()) return@collectLatest
                served = r.dataOrNull() ?: served.takeIf { r is Resource.Loading }
                reduce { copy(error = problem.takeIf { r is Resource.Failed }, staleError = problem.takeIf { r is Resource.Ready }) }
                project()
            }
        }
        launch(OBSERVE_CHECKLIST) {
            tasks.boards.checklist(board, taskId).collect { r ->
                reduce { copy(checklist = r.dataOrNull()?.sortedBy { it.order }.orEmpty(), checklistLoading = r is Resource.Loading, checklistError = r.problem()) }
            }
        }
        launch(OBSERVE_COMMENTS) {
            tasks.boards.comments(board, taskId).collect { r ->
                reduce { copy(comments = r.dataOrNull()?.sortedBy { it.createdAt }.orEmpty(), commentsLoading = r is Resource.Loading, commentsError = r.problem()) }
            }
        }
    }

    /** Nothing that was read before the refusal stays on screen. */
    private fun refused(error: TasksError) {
        served = null
        pending = emptyList()
        launch(OBSERVE_CHECKLIST) {}
        launch(OBSERVE_COMMENTS) {}
        reduce { TaskState(taskId, workspace, viewer, permission, error = error, checklistLoading = false, commentsLoading = false) }
    }

    private fun project() {
        reduce { copy(task = served?.let { row -> pending.fold(row) { card, p -> p.apply(card) } }) }
    }

    private fun saveText(field: TaskField, text: String, held: String) {
        if (text == (sent[field] ?: held)) return
        sent[field] = text
        val change = if (field == TaskField.Title) PatchedTaskUpdateRequest(title = Maybe.Present(text)) else PatchedTaskUpdateRequest(description = Maybe.Present(text))
        save(field, change, onEnd = { if (sent[field] == text) sent.remove(field) }) { it }
    }

    private fun save(field: TaskField, change: PatchedTaskUpdateRequest, onEnd: () -> Unit = {}, apply: (TaskResponse) -> TaskResponse) {
        val board = address
        write(field, board, Pending(field, apply), onEnd) { tasks.boards.updateTask(board, state.value.taskId, change) }
    }

    private fun assign(userIds: List<String>) {
        val board = address
        write(TaskField.Assignees, board, Pending(TaskField.Assignees) { it.copy(assigneeIds = userIds) }, {}, { emit(TaskEffect.Assigned(userIds.size)) }) {
            tasks.boards.assign(board, state.value.taskId, userIds)
        }
    }

    private fun write(
        field: TaskField,
        board: BoardAddress,
        shown: Pending,
        onEnd: () -> Unit,
        onSaved: () -> Unit = {},
        send: suspend () -> StapelResult<TaskResponse, TasksError>,
    ) {
        pending = pending + shown
        reduce { copy(saving = saving + field, fieldErrors = fieldErrors - field) }
        project()
        launch {
            val answer = send()
            if (board != address) return@launch
            onEnd()
            pending = pending - shown
            if (answer is StapelResult.Ok) served = answer.value
            val more = pending.any { it.field == field }
            reduce {
                copy(
                    saving = if (more) saving else saving - field,
                    // An error of an older save says nothing about the value that is being saved now.
                    fieldErrors = if (answer is StapelResult.Err && !more) fieldErrors + (field to answer.error) else fieldErrors,
                )
            }
            project()
            if (answer is StapelResult.Ok) onSaved()
        }
    }

    private fun addStep(text: String) {
        val board = address
        reduce { copy(addingStep = true, checklistError = null) }
        launch {
            val answer = tasks.boards.addStep(board, state.value.taskId, text)
            if (board != address) return@launch
            reduce { copy(addingStep = false, stepsAdded = stepsAdded + answer.added, checklistError = (answer as? StapelResult.Err)?.error) }
            if (answer is StapelResult.Ok) emit(TaskEffect.StepAdded)
        }
    }

    private fun setStep(stepId: String, step: ChecklistState) {
        val board = address
        reduce { copy(savingSteps = savingSteps + stepId, checklistError = null) }
        launch {
            val answer = tasks.boards.setStep(board, state.value.taskId, stepId, step)
            if (board != address) return@launch
            reduce {
                copy(
                    savingSteps = savingSteps - stepId,
                    checklist = if (answer is StapelResult.Ok) checklist.map { if (it.id == stepId) answer.value else it } else checklist,
                    checklistError = (answer as? StapelResult.Err)?.error,
                )
            }
            if (answer is StapelResult.Ok) emit(TaskEffect.StepSet(step))
        }
    }

    private fun comment(body: String) {
        val board = address
        reduce { copy(sendingComment = true, commentsError = null) }
        launch {
            val answer = tasks.boards.addComment(board, state.value.taskId, body)
            if (board != address) return@launch
            reduce { copy(sendingComment = false, commentsAdded = commentsAdded + answer.added, commentsError = (answer as? StapelResult.Err)?.error) }
            if (answer is StapelResult.Ok) emit(TaskEffect.CommentAdded)
        }
    }

    private fun archive() {
        val board = address
        reduce { copy(archiving = true, archiveError = null) }
        launch {
            val answer = tasks.boards.archiveTask(board, state.value.taskId)
            if (board != address) return@launch
            reduce { copy(archiving = false, archiveError = (answer as? StapelResult.Err)?.error) }
            if (answer is StapelResult.Ok) emit(TaskEffect.Archived)
        }
    }

    private companion object {
        const val OBSERVE_TASK = "task"
        const val OBSERVE_CHECKLIST = "checklist"
        const val OBSERVE_COMMENTS = "comments"
    }
}

/** 1 for a success: what an "added" counter grows by. */
internal val StapelResult<*, *>.added: Int get() = if (this is StapelResult.Ok) 1 else 0
