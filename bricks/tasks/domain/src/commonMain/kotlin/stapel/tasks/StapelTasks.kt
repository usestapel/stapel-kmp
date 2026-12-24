package stapel.tasks

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import stapel.cache.StapelCache
import stapel.tasks.api.TasksApi
import stapel.tasks.repo.TasksRepository
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What the person may do with boards, as the app knows it. The server decides on every call; this only
 * keeps controls that would be refused off the screen.
 */
public enum class TasksPermission {
    /** Read boards and cards. */
    View,

    /** Also create, edit, move and archive cards. */
    Edit,

    /** Also create and archive boards and manage columns. */
    Manage,
    ;

    /** True when cards may be created and changed. */
    public val canEdit: Boolean get() = this >= Edit

    /** True when boards and columns may be changed. */
    public val canManage: Boolean get() = this == Manage
}

/**
 * What the app decides for the tasks library.
 *
 * @property workspace the selected workspace, read before every call; the same value the app's
 *   `ActiveWorkspace` sends in the header. Null or blank = no selection.
 * @property workspaceChanges emits when [workspace] may answer differently. Without it a switch is seen
 *   at the next poll tick, intent or return to the screen.
 * @property viewer the signed-in account id; a refusal or a queued write of one account never reaches another.
 * @property permission what the person may do.
 * @property cardsPollEvery how often a visible board reads its cards again; null = never.
 * @property isPollPaused true skips a tick (the app is showing something over the board).
 */
public class TasksConfig(
    public val workspace: () -> String? = { null },
    public val workspaceChanges: Flow<Unit> = emptyFlow(),
    public val viewer: () -> String? = { null },
    public val permission: StateFlow<TasksPermission> = MutableStateFlow(TasksPermission.Manage).asStateFlow(),
    public val cardsPollEvery: Duration? = 15.seconds,
    public val isPollPaused: () -> Boolean = { false },
) {
    init {
        require(cardsPollEvery == null || cardsPollEvery.isPositive()) { "cardsPollEvery must be positive" }
    }
}

/**
 * The tasks library's façade: everything a project wires, built from plain values (`di.tasksModule()` is
 * one way to call it).
 *
 * @param api the generated client, on the authenticated transport.
 * @param cache the app's cache.
 * @param config the app's decisions.
 * @param scope the app's scope: a write that was started finishes there even when its screen is gone.
 */
public class StapelTasks(
    /** The generated client. */
    public val api: TasksApi,
    cache: StapelCache,
    /** The app's decisions. */
    public val config: TasksConfig,
    scope: CoroutineScope,
) {
    /** Boards, cards, comments and checklists of the selected workspace. */
    public val boards: TasksRepository = TasksRepository(api, cache, config, scope)
}
