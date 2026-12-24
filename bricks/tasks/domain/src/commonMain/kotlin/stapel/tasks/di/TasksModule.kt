package stapel.tasks.di

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.cache.ManagedStapelCache
import stapel.di.StapelQualifiers
import stapel.di.requiresSession
import stapel.mvi.PresenterContext
import stapel.network.ActiveWorkspace
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.tasks.StapelTasks
import stapel.tasks.TasksConfig
import stapel.tasks.TasksPermission
import stapel.tasks.api.TasksApi
import stapel.tasks.api.TasksApiClient
import stapel.tasks.presentation.BoardPresenter
import stapel.tasks.presentation.BoardsPresenter
import stapel.tasks.presentation.TaskPresenter
import stapel.wire.ApiTransport
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The tasks library's Koin module: [TasksApi] on the authenticated [ApiTransport], [StapelTasks] over the
 * bound [ActiveWorkspace] (none = no selection), and the presenters as factories taking a
 * [PresenterContext] ([BoardPresenter] also takes the board id, [TaskPresenter] the board and card ids).
 *
 * The workspace header itself is `workspaceHeaderModule()`'s: install it with the [ActiveWorkspace].
 *
 * Needs `runtimeModule()`, `networkModule()`, `sessionModule()` and a [ManagedStapelCache] binding.
 *
 * @param permission what the person may do; a host that changes it passes its own flow.
 * @param workspaceChanges emits when the bound [ActiveWorkspace] may answer differently.
 * @param cardsPollEvery how often a visible board reads its cards again; null = never.
 * @param isPollPaused true skips a tick.
 */
public fun tasksModule(
    permission: StateFlow<TasksPermission>? = null,
    workspaceChanges: Flow<Unit> = emptyFlow(),
    cardsPollEvery: Duration? = 15.seconds,
    isPollPaused: () -> Boolean = { false },
): Module = module {
    single<TasksApi> { TasksApiClient(get<ApiTransport>()) }
    requiresSession("stapel-tasks")
    single {
        val sessions: StateFlow<SessionState> = get<SessionManager>().state
        val defaults = TasksConfig()
        StapelTasks(
            get(),
            get<ManagedStapelCache>(),
            TasksConfig(
                workspace = { getOrNull<ActiveWorkspace>()?.current() },
                workspaceChanges = workspaceChanges,
                viewer = { sessions.value.accountId() },
                permission = permission ?: defaults.permission,
                cardsPollEvery = cardsPollEvery,
                isPollPaused = isPollPaused,
            ),
            get<CoroutineScope>(StapelQualifiers.AppScope),
        )
    }
    factory { (ctx: PresenterContext) -> BoardsPresenter(get(), ctx) }
    factory { (ctx: PresenterContext, boardId: String) -> BoardPresenter(get(), ctx, boardId) }
    factory { (ctx: PresenterContext, boardId: String, taskId: String) -> TaskPresenter(get(), ctx, boardId, taskId) }
}

private fun SessionState.accountId(): String? = when (this) {
    is SessionState.Authenticated -> accountId
    is SessionState.Anonymous -> accountId
    else -> null
}
