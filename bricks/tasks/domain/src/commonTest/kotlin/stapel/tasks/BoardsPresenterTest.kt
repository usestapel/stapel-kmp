@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.tasks

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.launch
import stapel.tasks.presentation.BoardsState
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import stapel.cache.WorkspaceScope
import stapel.mvi.record
import stapel.tasks.api.model.ArchivedResponse
import stapel.tasks.api.model.BoardCreateRequest
import stapel.tasks.board.ColumnDraft
import stapel.tasks.error.TasksErrorReason
import stapel.tasks.presentation.BoardsEffect
import stapel.tasks.presentation.BoardsIntent
import stapel.tasks.presentation.BoardsPresenter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BoardsPresenterTest {
    private suspend fun TestScope.open(fixture: Fixture): BoardsPresenter {
        fixture.signIn()
        return BoardsPresenter(fixture.tasks, fixture.context).also { fixture.settle() }
    }

    private fun Fixture.act(presenter: BoardsPresenter, vararg intents: BoardsIntent) {
        intents.forEach(presenter::dispatch)
        settle()
    }

    @Test
    fun theListAndThePresetsWithColumnsAreRead() = runTest {
        val f = Fixture(this)
        val s = open(f).state.value
        assertEquals(listOf(BOARD_ID, OTHER_BOARD_ID), s.boards.map { it.id })
        assertEquals(listOf("simple"), s.presets.map { it.key }, "a preset without columns makes no board")
    }

    @Test
    fun aBoardIsCreatedFromAPresetOrFromColumnsAndReported() = runTest {
        val f = Fixture(this)
        val boards = open(f)
        val effects = boards.record(backgroundScope)
        val created = board("33333333-3333-4333-8333-333333333333", "New")
        f.transport.on(Ops.CREATE_BOARD) { value(created.also { f.boards = f.boards + it }) }
        f.act(boards, BoardsIntent.Create(" New ", "simple"))
        assertEquals(listOf<BoardsEffect>(BoardsEffect.Created(created, "simple")), effects.effects)
        assertEquals(3, boards.state.value.boards.size)
        f.act(boards, BoardsIntent.Create("New", null, listOf(ColumnDraft("In review", "review", 2), ColumnDraft(" "))))
        val (preset, custom) = f.bodies(Ops.CREATE_BOARD).map { it as BoardCreateRequest }
        assertEquals("New" to "simple", preset.name to preset.preset)
        assertNull(custom.preset)
        assertEquals(
            mapOf("key" to JsonPrimitive("in_review"), "name" to JsonPrimitive("In review"), "category" to JsonPrimitive("review"), "wip_limit" to JsonPrimitive(2)),
            custom.columns!!.single().toMap(),
        )
        f.act(boards, BoardsIntent.Create(" ", "simple"), BoardsIntent.Create("New", null))
        assertEquals(2, f.count(Ops.CREATE_BOARD), "no name or no column: nothing is sent")
    }

    @Test
    fun aRefusedCreateKeepsTheListAndSaysWhy() = runTest {
        val f = Fixture(this)
        val boards = open(f)
        f.transport.on(Ops.CREATE_BOARD) { refusal("error.503.tasks_scope_unresolved", 503) }
        f.act(boards, BoardsIntent.Create("New", "simple"))
        assertEquals(TasksErrorReason.WorkspaceUnresolved, boards.state.value.createError?.reason)
        assertEquals(2, boards.state.value.boards.size)
        f.act(boards, BoardsIntent.CreateFormOpened)
        assertNull(boards.state.value.createError)
    }

    @Test
    fun anArchivedBoardLeavesTheList() = runTest {
        val f = Fixture(this)
        val boards = open(f)
        f.transport.on(Ops.ARCHIVE_BOARD) { value(ArchivedResponse("archived")) }
        f.boards = listOf(board(OTHER_BOARD_ID))
        f.act(boards, BoardsIntent.Archive(BOARD_ID))
        assertEquals(listOf(OTHER_BOARD_ID), boards.state.value.boards.map { it.id })
        assertNull(boards.state.value.archiving)
    }

    @Test
    fun onlyAManagerCreatesAndArchives() = runTest {
        for (permission in listOf(TasksPermission.View, TasksPermission.Edit)) {
            val f = Fixture(this, permission = permission)
            val boards = open(f)
            f.act(boards, BoardsIntent.Create("New", "simple"), BoardsIntent.Archive(BOARD_ID))
            assertEquals(0, f.count(Ops.CREATE_BOARD) + f.count(Ops.ARCHIVE_BOARD), "$permission")
        }
    }

    @Test
    fun aRefusalEmptiesTheListAndTheWorkspacesCacheAnythingElseKeepsIt() = runTest {
        val f = Fixture(this)
        val boards = open(f)
        for (failure in listOf(offline, signedOut)) {
            f.transport.on(Ops.BOARDS) { failure }
            f.act(boards, BoardsIntent.Refresh)
            assertNotNull(boards.state.value.staleError)
            assertEquals(2, boards.state.value.boards.size)
        }
        f.transport.on(Ops.BOARDS) { forbidden }
        f.act(boards, BoardsIntent.Refresh)
        assertEquals(TasksErrorReason.Forbidden, boards.state.value.error?.reason)
        assertEquals(emptyList(), boards.state.value.boards)
        assertNull(boards.state.value.staleError)
        assertNull(f.cache.peek(f.boardsSpecOf()))
        assertTrue(f.count(Ops.BOARDS) <= 6, "a refusal does not start a loop of reads")
        f.transport.on(Ops.BOARDS) { value(f.boards) }
        f.act(boards, BoardsIntent.Refresh)
        assertEquals(2, boards.state.value.boards.size)
    }

    @Test
    fun anotherWorkspaceHasItsOwnList() = runTest {
        val f = Fixture(this)
        val boards = open(f)
        val gate = f.held.hold(Ops.BOARDS)
        f.boards = listOf(board(OTHER_BOARD_ID, "Theirs"))
        f.workspace = "ws-b"
        f.act(boards, BoardsIntent.Shown)
        assertEquals("ws-b", boards.state.value.workspace)
        assertEquals(emptyList(), boards.state.value.boards)
        assertTrue(boards.state.value.loading)
        gate.complete(Unit)
        f.settle()
        assertEquals(listOf("Theirs"), boards.state.value.boards.map { it.name })
        assertEquals(2, f.cache.peek(f.boardsSpecOf("ws-a"))?.data?.size, "kept apart, not overwritten")
    }

    @Test
    fun aMoveIsNoticedWithoutAnIntent() = runTest {
        val f = Fixture(this, partitions = true)
        val boards = open(f)
        f.boards = listOf(board(OTHER_BOARD_ID, "Theirs"))
        val states = mutableListOf<BoardsState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { boards.state.collect { states += it } }
        f.moveTo("ws-b")
        f.settle()
        assertEquals("ws-b", boards.state.value.workspace)
        assertEquals(listOf("Theirs"), boards.state.value.boards.map { it.name })
        assertTrue(states.none { it.error != null || it.staleError != null }, "a move is not an error")
        assertTrue(states.none { it.workspace == "ws-b" && it.boards.any { b -> b.name != "Theirs" } })
    }

    @Test
    fun anotherAccountStartsOverInTheSameWorkspace() = runTest {
        for (partitions in listOf(true, false)) {
            val f = Fixture(this, partitions = partitions)
            val boards = open(f)
            val gate = f.held.hold(Ops.BOARDS)
            f.boards = listOf(board(OTHER_BOARD_ID, "Theirs"))
            if (partitions) f.cache.setWorkspace("other", WorkspaceScope.Of("ws-a"))
            f.signInAs("other")
            assertEquals("other", boards.state.value.viewer)
            assertEquals(emptyList(), boards.state.value.boards, "nothing of the other account while loading")
            assertTrue(boards.state.value.loading)
            gate.complete(Unit)
            f.settle()
            assertEquals(listOf("Theirs"), boards.state.value.boards.map { it.name })
        }
    }

    @Test
    fun aBlankWorkspaceIsNoSelection() = runTest {
        val f = Fixture(this)
        f.workspace = "  "
        assertNull(open(f).state.value.workspace)
    }
}
