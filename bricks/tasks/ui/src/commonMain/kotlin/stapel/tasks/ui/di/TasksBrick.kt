package stapel.tasks.ui.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.koin.core.module.Module
import stapel.app.di.BrickContext
import stapel.app.di.StapelBrick
import stapel.i18n.I18nBundle
import stapel.mvi.compose.PresenterFactory
import stapel.navigation.compose.NavContribution
import stapel.result.text.ErrorCatalog
import stapel.runtime.TimeZoneProvider
import stapel.tasks.StapelTasks
import stapel.tasks.TasksPermission
import stapel.tasks.di.tasksModule
import stapel.tasks.ui.Board
import stapel.tasks.ui.Boards
import stapel.tasks.ui.DefaultTasksScreens
import stapel.tasks.ui.LocalTasksScreens
import stapel.tasks.ui.LocalTasksSlots
import stapel.tasks.ui.ProvideTasksClock
import stapel.tasks.ui.TasksCallbacks
import stapel.tasks.ui.TasksPresenterFactory
import stapel.tasks.ui.TasksScreens
import stapel.tasks.ui.TasksSlots
import stapel.tasks.ui.TasksUiBundle
import stapel.tasks.ui.generated.StapelBuildInfo
import stapel.tasks.ui.tasksErrorCatalogs
import stapel.tasks.ui.tasksNavContribution
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The tasks brick, for `stapelApp { bricks(TasksBrick(permission = …)) }`: the boards list and the board
 * over the app's [StapelTasks]. The workspace is the bound `ActiveWorkspace`; install
 * `workspaceHeaderModule()` next to it so that every call names it.
 *
 * @param permission what the person may do; null = manage, the server still decides.
 * @param workspaceChanges emits when the bound `ActiveWorkspace` may answer differently.
 * @param slots names, people picker, back slot, failure view and board fields of the app.
 * @param callbacks what the screens tell the app.
 * @param cardsPollEvery how often a visible board reads its cards again; null = never.
 * @param isPollPaused true skips a tick.
 * @param screens the screen table (replace single screens by delegation to [DefaultTasksScreens]).
 */
public class TasksBrick(
    private val permission: StateFlow<TasksPermission>? = null,
    private val workspaceChanges: Flow<Unit> = emptyFlow(),
    private val slots: TasksSlots = TasksSlots.None,
    private val callbacks: TasksCallbacks = TasksCallbacks(),
    private val cardsPollEvery: Duration? = 15.seconds,
    private val isPollPaused: () -> Boolean = { false },
    private val screens: TasksScreens = DefaultTasksScreens,
) : StapelBrick {
    /** `tasks`, the backend library key. */
    override val key: String = "tasks"

    /** [TasksUiBundle] (en, ru). */
    override val strings: List<I18nBundle> = listOf(TasksUiBundle)

    /** The contract's English texts and the Russian catalog ([tasksErrorCatalogs]). */
    override val errorCatalogs: List<ErrorCatalog> = tasksErrorCatalogs()

    /** `tasksModule(…)`. */
    override fun modules(): List<Module> = listOf(tasksModule(permission, workspaceChanges, cardsPollEvery, isPollPaused))

    /** The two destinations over the app's [StapelTasks]. */
    override fun navigation(context: BrickContext): NavContribution {
        fun tasks(): StapelTasks = context.koin.get()
        return tasksNavContribution(
            version = StapelBuildInfo.VERSION,
            boards = { Seams(context) { Boards(remember(context) { tasks() }, callbacks) } },
            board = { route -> Seams(context) { Board(remember(context) { tasks() }, route, callbacks) } },
        )
    }

    /** [TasksPresenterFactory] over the app's [StapelTasks], chained before [next]. */
    override fun presenters(context: BrickContext, next: PresenterFactory): PresenterFactory =
        TasksPresenterFactory(context.koin.get<StapelTasks>(), next)

    @Composable
    private fun Seams(context: BrickContext, content: @Composable () -> Unit) {
        val clock = remember(context) { context.koin.get<Clock>() }
        val zones = remember(context) { context.koin.get<TimeZoneProvider>() }
        CompositionLocalProvider(LocalTasksScreens provides screens, LocalTasksSlots provides slots) { ProvideTasksClock(clock, zones, content) }
    }
}
