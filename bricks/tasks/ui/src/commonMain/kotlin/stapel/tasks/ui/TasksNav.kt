package stapel.tasks.ui

import androidx.compose.runtime.Composable
import kotlinx.serialization.Serializable
import stapel.navigation.DestinationId
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.Placement
import stapel.navigation.Route
import stapel.navigation.RouteAddress
import stapel.navigation.Surface
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.ScreenScope
import stapel.navigation.compose.navContribution

/** Ids of what this library contributes to navigation; equal to the web pair's manifest ids. */
public object TasksNavIds {
    /** The boards of the workspace. */
    public val Boards: DestinationId = DestinationId("tasks.boards")

    /** One board. */
    public val Board: DestinationId = DestinationId("tasks.board")
}

/** Route of `tasks.boards`. */
@Serializable
public data object BoardsRoute : Route

/**
 * Route of `tasks.board`.
 *
 * @property boardId the board.
 * @property taskId a card to open over it (`?task=` in the address).
 */
@Serializable
public data class BoardRoute(val boardId: String, val taskId: String? = null) : Route

/** Maven coordinates of this library without version (the manifest's `package`). */
public const val TASKS_UI_ARTIFACT: String = "io.github.usestapel:stapel-tasks-ui"

private val BoardCodec: PathCodec<BoardRoute> = PathCodec(
    parse = { path, query -> path["boardId"]?.let { BoardRoute(it, query["task"]?.firstOrNull()?.takeIf(String::isNotBlank)) } },
    format = { r -> RouteAddress(path = mapOf("boardId" to r.boardId), query = r.taskId?.let { mapOf("task" to listOf(it)) }.orEmpty()) },
)

/**
 * This library's navigation contribution, equal to the web pair's manifest: `tasks.boards` (`tasks`, top,
 * in the menu, order 30) and `tasks.board` (`tasks/:boardId`, top, order 31), both for signed-in members.
 *
 * @param version this library's version (the manifest's `version`).
 */
public fun tasksNavContribution(
    version: String,
    boards: @Composable ScreenScope.(BoardsRoute) -> Unit,
    board: @Composable ScreenScope.(BoardRoute) -> Unit,
): NavContribution = navContribution(TASKS_UI_ARTIFACT, version) {
    destination<BoardsRoute>(
        id = TasksNavIds.Boards.value,
        path = "tasks",
        labelKey = TasksStrings.NavBoards.key,
        icon = NavIcons.ListOrdered,
        codec = PathCodec.constant(BoardsRoute),
        placement = Placement.Top,
        menuVisibleDefault = true,
        requiresAuth = true,
        surface = Surface.Member,
        order = 30,
        content = boards,
    )
    destination<BoardRoute>(
        id = TasksNavIds.Board.value,
        path = "tasks/:boardId",
        labelKey = TasksStrings.NavBoard.key,
        icon = NavIcons.Apps,
        codec = BoardCodec,
        placement = Placement.Top,
        menuVisibleDefault = false,
        requiresAuth = true,
        surface = Surface.Member,
        order = 31,
        content = board,
    )
}
