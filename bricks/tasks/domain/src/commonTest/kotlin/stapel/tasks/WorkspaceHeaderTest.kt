@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.tasks

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.koin.dsl.module
import stapel.cache.di.cacheModule
import stapel.di.stapelKoin
import stapel.network.ActiveWorkspace
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.network.di.networkModule
import stapel.network.di.workspaceHeaderModule
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.session.RefreshOutcome
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.tasks.api.TasksOperations
import stapel.tasks.api.model.PatchedTaskUpdateRequest
import stapel.tasks.board.ChecklistState
import stapel.tasks.board.ColumnDraft
import stapel.tasks.di.tasksModule
import stapel.tasks.error.TasksErrorReason
import stapel.tasks.repo.MoveAnswer
import stapel.testing.FakeTransport
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import stapel.testing.testEnvironment
import stapel.wire.Maybe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The library over the real pipeline: what leaves on the wire. */
class WorkspaceHeaderTest {
    private val task = """{"id":"1","board_id":"$BOARD_ID","column":"todo","category":"active","position":"1","title":"T","description":"","creator_id":null}"""
    private val column = """{"id":"c","board_id":"$BOARD_ID","key":"todo","name":"To do","name_key":"","order":0,"category":"backlog"}"""
    private val board = """{"id":"$BOARD_ID","workspace_id":null,"name":"B","slug":"b"}"""
    private val step = """{"id":"s","text":"S","state":"done","order":0}"""
    private val comment = """{"id":"c","task_id":"1","author_id":null,"body":"B","created_at":"2026-01-01T00:00:00Z"}"""

    private fun body(method: String, path: String): String = when {
        path == "/boards" -> if (method == "GET") "[$board]" else board
        path == "/boards/presets" -> "{}"
        path.endsWith("/cards") -> """{"board_id":"$BOARD_ID","columns":[$column],"cards":{"todo":[$task]}}"""
        path.endsWith("/columns") -> if (method == "GET") "[$column]" else column
        path.endsWith("/reorder") -> "[$column]"
        path.endsWith("/checklist") -> if (method == "GET") "[$step]" else step
        path.endsWith("/state") -> step
        path.endsWith("/comments") -> if (method == "GET") "[$comment]" else comment
        path.endsWith("/move") -> """{"result":"applied"}"""
        method == "DELETE" -> """{"status":"archived"}"""
        path == "/boards/$BOARD_ID" -> board
        else -> task
    }

    private fun WireRequest.namedWorkspaces(): List<String> = headers.filter { it.first.equals("X-Workspace-Id", ignoreCase = true) }.map { it.second }

    @Test
    fun everyCallNamesTheSelectedWorkspace() = runTest {
        var selected: String? = "ws-a"
        val wire = FakeTransport()
        wire.fallback = { request ->
            val path = request.url.substringAfter("/tasks/api/v1").substringBefore('?')
            WireOutcome.Response(if (request.method == "POST" && !path.endsWith("/move")) 201 else 200, listOf("Content-Type" to "application/json"), body(request.method, path).encodeToByteArray())
        }
        val app = stapelKoin(
            modules = listOf(
                runtimeModule(object : PlatformContext {}), networkModule(testEnvironment()), workspaceHeaderModule(), sessionModule(), cacheModule(),
                module {
                    single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } }
                    single<ActiveWorkspace> { ActiveWorkspace { selected } }
                },
                tasksModule(),
            ),
            overrides = listOf(
                testOverridesModule(
                    appScope = backgroundScope, dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
                    transport = wire, vault = InMemoryTokenVault(),
                ),
            ),
            global = false,
        )
        try {
            app.koin.get<SessionManager>().apply { restore(); adopt(TokenPair(accessTokenOf("me"), "refresh"), SessionKind.Authenticated) }
            app.koin.get<stapel.cache.ManagedStapelCache>().setAccount("me")
            val tasks = app.koin.get<StapelTasks>().boards
            val address = tasks.board(BOARD_ID)
            suspend fun read(resource: kotlinx.coroutines.flow.Flow<Resource<*>>) = assertIs<Resource.Ready<*>>(resource.first { it !is Resource.Loading })
            read(tasks.vocabulary())
            read(tasks.boards("ws-a"))
            read(tasks.details(address))
            read(tasks.cards(address))
            read(tasks.task(address, "1"))
            read(tasks.checklist(address, "1"))
            read(tasks.comments(address, "1"))
            val writes = listOf(
                tasks.reread(address), tasks.createBoard("ws-a", "B", "simple"), tasks.createBoard("ws-a", "B", listOf(ColumnDraft("A"))),
                tasks.createTask(address, "todo", "T"), tasks.move(address, "1", "todo", 0),
                tasks.updateTask(address, "1", PatchedTaskUpdateRequest(title = Maybe.Present("X"))), tasks.assign(address, "1", listOf("u")),
                tasks.addStep(address, "1", "S"), tasks.setStep(address, "1", "s", ChecklistState.Done), tasks.addComment(address, "1", "C"),
                tasks.addColumn(address, ColumnDraft("A")), tasks.reorderColumns(address, listOf("todo")),
                tasks.archiveTask(address, "1"), tasks.archiveBoard(address),
            )
            writes.forEach { assertIs<StapelResult.Ok<*>>(it, "$it") }
            assertTrue(wire.requests.size >= 20, "${wire.requests.size}")
            for (request in wire.requests) {
                assertEquals(listOf("ws-a"), request.namedWorkspaces(), "${request.method} ${request.url}")
            }

            // The address belongs to a workspace: after a switch what is written to it still goes there, and it is not read.
            selected = "ws-b"
            assertIs<StapelResult.Ok<*>>(tasks.move(address, "1", "todo", 0))
            assertEquals(listOf("ws-a"), wire.requests.last().namedWorkspaces())
            val before = wire.requests.size
            val late = assertIs<StapelResult.Err<stapel.tasks.error.TasksError>>(tasks.reread(address))
            assertEquals(TasksErrorReason.WorkspaceChanged, late.error.reason)
            assertEquals(before, wire.requests.size)

            // Written before a workspace was selected: the server would have to guess whose it is.
            selected = null
            val nobodys = tasks.board(BOARD_ID)
            selected = "ws-b"
            assertIs<StapelResult.Err<*>>(tasks.move(nobodys, "1", "todo", 0))
            assertEquals(before, wire.requests.size)

            // A denied move is a 409 whose body is not an error envelope.
            wire.enqueueJson(409, """{"result":"denied","reason_key":"tasks.reason.locked"}""")
            assertIs<MoveAnswer.Denied>(assertIs<StapelResult.Ok<MoveAnswer>>(tasks.move(tasks.board(BOARD_ID), "1", "todo", 0)).value)
            assertEquals(listOf("ws-b"), wire.requests.last { it.url.endsWith("/move") }.namedWorkspaces())

            // A write is its account's: another one signed in, or a session that names none, does not send it.
            val mine = tasks.board(BOARD_ID)
            val session = app.koin.get<SessionManager>()
            suspend fun moves(board: stapel.tasks.repo.BoardAddress): StapelResult<MoveAnswer, stapel.tasks.error.TasksError> = tasks.move(board, "1", "todo", 0)
            for (next in listOf(accessTokenOf("other"), "names-nobody")) {
                session.adopt(TokenPair(next, "refresh"), SessionKind.Authenticated)
                val sentBefore = wire.requests.size
                val held = assertIs<StapelResult.Err<stapel.tasks.error.TasksError>>(moves(mine))
                assertEquals(TasksErrorReason.SignedOut, held.error.reason)
                assertEquals(sentBefore, wire.requests.size)
                assertIs<StapelResult.Ok<*>>(moves(tasks.board(BOARD_ID)), "the one signed in writes as itself")
            }
        } finally {
            app.close()
        }
    }

    @Test
    fun everyOperationIsAddressedUnderOneBaseAndNeedsASession() {
        val operations = listOf(
            TasksOperations.listBoards, TasksOperations.createBoards, TasksOperations.getBoards, TasksOperations.getBoardsCards,
            TasksOperations.getTasks, TasksOperations.tasksMove, TasksOperations.patchTasks,
        )
        assertTrue(operations.all { it.path.startsWith("/tasks/api/v1/") && it.auth == stapel.wire.AuthRequirement.Required })
    }
}
