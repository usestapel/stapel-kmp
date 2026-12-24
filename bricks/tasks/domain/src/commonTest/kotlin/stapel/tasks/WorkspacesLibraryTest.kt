@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.tasks

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.koin.core.parameter.parametersOf
import org.koin.dsl.module
import stapel.cache.di.cacheModule
import stapel.cache.session.di.cacheSessionModule
import stapel.di.stapelKoin
import stapel.mvi.PresenterContext
import stapel.network.HttpTransport
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.network.di.networkModule
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.session.RefreshOutcome
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.tasks.di.tasksModule
import stapel.tasks.presentation.BoardIntent
import stapel.tasks.presentation.BoardPresenter
import stapel.tasks.presentation.BoardsPresenter
import stapel.tasks.presentation.TaskIntent
import stapel.tasks.presentation.TaskPresenter
import stapel.testing.FakeTransport
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import stapel.testing.testEnvironment
import stapel.workspaces.StapelWorkspaces
import stapel.workspaces.di.workspacesModule
import stapel.workspaces.model.ActiveWorkspaceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** This library next to `stapel-workspaces`, which it does not know: the real header, cache partitions and moves. */
class WorkspacesLibraryTest {
    private var patchGate: CompletableDeferred<Unit>? = null

    private val wire = FakeTransport().apply {
        fallback = { request ->
            val path = request.path()
            val space = request.space()
            when {
                path == "/workspaces/api/v1/" -> json("""{"workspaces":[${row("a")},${row("b")}],"is_guest":false,"preferred_workspace_id":""}""")
                path.startsWith("/workspaces/") -> json("""{"preferred_workspace_id":"b"}""")
                path.endsWith("/boards/presets") -> json("{}")
                path.endsWith("/boards") -> json("[${board(space)}]")
                path.endsWith("/cards") -> json("""{"board_id":"$BOARD_ID","columns":[$COLUMN],"cards":{"todo":[${task(space)}]}}""")
                path.endsWith("/boards/$BOARD_ID") -> json(board(space))
                path.endsWith("/checklist") || path.endsWith("/comments") -> json("[]")
                else -> json(task(space))
            }
        }
    }

    /** Saves reach the server at once and are answered when [patchGate] opens. */
    private val slow = object : HttpTransport by wire {
        override suspend fun send(request: WireRequest): WireOutcome =
            wire.send(request).also { if (request.method == "PATCH") patchGate?.await() }
    }

    private fun WireRequest.path(): String = "/" + url.substringAfter("://").substringAfter('/').substringBefore('?')

    private fun WireRequest.space(): String? = headers.firstOrNull { it.first == "X-Workspace-Id" }?.second

    private fun json(body: String) = WireOutcome.Response(200, listOf("Content-Type" to "application/json"), body.encodeToByteArray())

    @Test
    fun aMoveIsFollowedAtOnceAndWhatWasWrittenBeforeItGoesWhereItWasWritten() = runTest {
        val app = stapelKoin(
            modules = listOf(
                runtimeModule(object : PlatformContext {}), networkModule(testEnvironment()), sessionModule(), cacheModule(), cacheSessionModule(),
                module { single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } } },
                workspacesModule(), tasksModule(cardsPollEvery = null),
            ),
            overrides = listOf(
                testOverridesModule(
                    appScope = backgroundScope, dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
                    transport = slow, vault = InMemoryTokenVault(),
                ),
            ),
            global = false,
        )
        try {
            app.koin.get<SessionManager>().apply { restore(); adopt(TokenPair(accessTokenOf("me"), "refresh"), SessionKind.Authenticated) }
            val workspaces = app.koin.get<StapelWorkspaces>()
            workspaces.active.first { it is ActiveWorkspaceState.Active }
            val ctx = PresenterContext(backgroundScope)
            val boards = app.koin.get<BoardsPresenter> { parametersOf(ctx) }
            val board = app.koin.get<BoardPresenter> { parametersOf(ctx, BOARD_ID) }
            val task = app.koin.get<TaskPresenter> { parametersOf(ctx, BOARD_ID, "1") }
            board.dispatch(BoardIntent.Visible(true))
            runCurrent()
            assertEquals(listOf("Board of a"), boards.state.value.boards.map { it.name })
            assertEquals(listOf("Card of a"), board.state.value.cards.values.flatten().map { it.title })

            val gate = CompletableDeferred<Unit>().also { patchGate = it }
            task.dispatch(TaskIntent.SetPriority(1))
            task.dispatch(TaskIntent.SetPriority(2))
            runCurrent()
            val before = wire.requests.size
            workspaces.select("b")
            runCurrent()
            assertEquals("b", board.state.value.workspace)
            assertEquals(listOf("Board of b"), boards.state.value.boards.map { it.name })
            assertEquals(listOf("Card of b"), board.state.value.cards.values.flatten().map { it.title })
            assertEquals("Card of b", task.state.value.task?.title)
            assertTrue(wire.requests.drop(before).filter { it.path().startsWith("/tasks/") }.all { it.space() == "b" }, "reads after the move are the new workspace's")

            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf<String?>("a", "a"), wire.requests.filter { it.method == "PATCH" }.map { it.space() }, "written in a, sent as a")
            assertEquals("Card of b", task.state.value.task?.title)
            assertEquals(null, task.state.value.task?.priority)
        } finally {
            app.close()
        }
    }

    private companion object {
        const val COLUMN = """{"id":"c","board_id":"$BOARD_ID","key":"todo","name":"To do","name_key":"","order":0,"category":"backlog"}"""

        fun board(space: String?) = """{"id":"$BOARD_ID","workspace_id":null,"name":"Board of $space","slug":"b","columns":[$COLUMN]}"""

        fun task(space: String?) =
            """{"id":"1","board_id":"$BOARD_ID","column":"todo","category":"active","position":"1","title":"Card of $space","description":"","creator_id":null}"""

        fun row(id: String) = """{"id":"$id","name":"$id","slug":"$id","type":"team","owner_id":"o","settings":{},"storage_used_bytes":0,
            "storage_limit_bytes":0,"member_count":1,"my_role":"member","created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z"}"""
    }
}
