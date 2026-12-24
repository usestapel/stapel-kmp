@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.tasks

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.mvi.record
import stapel.result.StapelResult
import stapel.tasks.api.model.ChecklistItemCreateRequest
import stapel.tasks.api.model.ChecklistItemResponse
import stapel.tasks.api.model.ChecklistItemStateRequest
import stapel.tasks.api.model.CommentCreateRequest
import stapel.tasks.api.model.CommentResponse
import stapel.tasks.api.model.PatchedTaskUpdateRequest
import stapel.tasks.api.model.TaskAssignRequest
import stapel.tasks.board.ChecklistState
import stapel.tasks.error.TasksError
import stapel.tasks.error.TasksErrorReason
import stapel.tasks.presentation.ReadOnlyReason
import stapel.tasks.presentation.TaskEffect
import stapel.tasks.presentation.TaskField
import stapel.tasks.presentation.TaskIntent
import stapel.tasks.presentation.TaskPresenter
import stapel.wire.Maybe
import stapel.wire.getOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class TaskPresenterTest {
    private suspend fun TestScope.open(fixture: Fixture): TaskPresenter {
        fixture.signIn()
        fixture.transport.on(Ops.PATCH_TASK) { call ->
            val change = call.body as PatchedTaskUpdateRequest
            fixture.cards = fixture.cards.map { row ->
                if (row.id != call.pathParams.single()) return@map row
                row.copy(
                    title = change.title.getOrNull() ?: row.title,
                    description = change.description.getOrNull() ?: row.description,
                    priority = if (change.priority is Maybe.Present) change.priority.getOrNull() else row.priority,
                    dueAt = if (change.dueAt is Maybe.Present) change.dueAt.getOrNull() else row.dueAt,
                )
            }
            value(fixture.cards.first { it.id == call.pathParams.single() })
        }
        return TaskPresenter(fixture.tasks, fixture.context, BOARD_ID, "1").also { fixture.settle() }
    }

    private fun Fixture.act(presenter: TaskPresenter, vararg intents: TaskIntent) {
        intents.forEach(presenter::dispatch)
        settle()
    }

    @Test
    fun aFieldIsSavedByItselfAndOnlyWhenItChanged() = runTest {
        val f = Fixture(this)
        val task = open(f)
        f.act(task, TaskIntent.SaveTitle("Card 1"), TaskIntent.SaveTitle("  "), TaskIntent.SaveDescription(""), TaskIntent.SetPriority(null))
        assertEquals(0, f.count(Ops.PATCH_TASK))
        // Leaving the field and closing the card both save: one request.
        f.act(task, TaskIntent.SaveTitle(" New "), TaskIntent.SaveTitle("New"))
        assertEquals(listOf<Any?>(PatchedTaskUpdateRequest(title = Maybe.Present("New"))), f.bodies(Ops.PATCH_TASK))
        assertEquals("New", task.state.value.task?.title)
        assertEquals(emptySet(), task.state.value.saving)
    }

    @Test
    fun aRefusedPriorityGoesBackToWhatTheServerConfirmed() = runTest {
        val f = Fixture(this)
        val task = open(f)
        f.act(task, TaskIntent.SetPriority(2))
        assertEquals(2, task.state.value.task?.priority)
        f.transport.on(Ops.PATCH_TASK) { refusal("error.400.tasks_invalid", 400) }
        val gate = f.held.hold(Ops.PATCH_TASK)
        f.act(task, TaskIntent.SetPriority(4))
        assertEquals(4, task.state.value.task?.priority, "shown at once")
        assertEquals(setOf(TaskField.Priority), task.state.value.saving)
        gate.complete(Unit)
        f.settle()
        assertEquals(2, task.state.value.task?.priority)
        assertEquals(setOf(TaskField.Priority), task.state.value.fieldErrors.keys)
    }

    @Test
    fun savesOfOneCardAreSentInOrder() = runTest {
        val f = Fixture(this)
        val task = open(f)
        val gate = f.held.hold(Ops.PATCH_TASK)
        f.act(task, TaskIntent.SetPriority(1), TaskIntent.SetPriority(3), TaskIntent.SetDue(Instant.fromEpochSeconds(86_400)))
        assertEquals(1, f.count(Ops.PATCH_TASK), "the second waits for the first")
        assertEquals(3, task.state.value.task?.priority)
        gate.complete(Unit)
        f.settle()
        assertEquals(listOf<Any?>(1, 3, null), f.bodies(Ops.PATCH_TASK).map { (it as PatchedTaskUpdateRequest).priority.getOrNull() })
        assertEquals(3, task.state.value.task?.priority)
        assertEquals(86_400, task.state.value.task?.dueAt?.epochSeconds)
    }

    @Test
    fun clearingADateSendsNull() = runTest {
        val f = Fixture(this)
        f.cards = f.cards.map { it.copy(dueAt = Instant.fromEpochSeconds(1)) }
        val task = open(f)
        f.act(task, TaskIntent.SetDue(null))
        assertEquals(listOf<Any?>(PatchedTaskUpdateRequest(dueAt = Maybe.Present(null))), f.bodies(Ops.PATCH_TASK))
        assertNull(task.state.value.task?.dueAt)
    }

    @Test
    fun aSaveOutlivesItsScreen() = runTest {
        val f = Fixture(this)
        f.signIn()
        val screen = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        val task = TaskPresenter(f.tasks, stapel.mvi.PresenterContext(screen), BOARD_ID, "1")
        f.settle()
        f.transport.on(Ops.PATCH_TASK) { value(f.cards.first()) }
        val first = f.held.hold(Ops.PATCH_TASK)
        f.act(task, TaskIntent.SetPriority(1), TaskIntent.SaveTitle("Typed last"))
        screen.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        first.complete(Unit)
        f.settle()
        assertEquals(2, f.count(Ops.PATCH_TASK), "the queued title is sent after the card is closed")
    }

    @Test
    fun aQueuedSaveIsSentAsTheWorkspaceItWasMadeIn() = runTest {
        for (partitions in listOf(true, false)) {
            val f = Fixture(this, partitions = partitions)
            val task = open(f)
            val first = f.held.hold(Ops.PATCH_TASK)
            f.act(task, TaskIntent.SetPriority(1), TaskIntent.SetPriority(2))
            if (partitions) f.moveTo("ws-b") else f.workspace = "ws-b"
            f.settle()
            first.complete(Unit)
            f.settle()
            assertEquals(listOf<Any?>(1, 2), f.bodies(Ops.PATCH_TASK).map { (it as PatchedTaskUpdateRequest).priority.getOrNull() }, "nothing is lost")
            assertEquals(listOf<String?>("ws-a", "ws-a"), f.held.sentAs.filter { it.first == Ops.PATCH_TASK }.map { it.second })
            // What it answered is the old workspace's: it is not kept in the data of the new one.
            if (partitions) assertNull(f.cache.peek(f.taskSpecOf("ws-a", "1")))
        }
    }

    @Test
    fun aQueuedSaveIsNotSentByAnotherAccount() = runTest {
        val f = Fixture(this)
        val task = open(f)
        val first = f.held.hold(Ops.PATCH_TASK)
        f.act(task, TaskIntent.SetPriority(1), TaskIntent.SetPriority(2))
        f.viewer = "other"
        first.complete(Unit)
        f.settle()
        assertEquals(1, f.count(Ops.PATCH_TASK))
    }

    @Test
    fun anotherAccountReadsTheCardAsItself() = runTest {
        val f = Fixture(this)
        val task = open(f)
        f.cards = listOf(card("1", title = "Theirs"))
        f.signInAs("other")
        val s = task.state.value
        assertEquals("other", s.viewer)
        assertNull(s.error)
        assertNull(s.staleError)
        assertEquals("Theirs", s.task?.title)
    }

    @Test
    fun nothingIsWrittenWhileTheAccountIsNotKnown() = runTest {
        val f = Fixture(this)
        val task = open(f)
        // Made before the account is known, waiting for an earlier save when one is: it could be anybody's.
        val mine = f.tasks.boards.board(BOARD_ID)
        f.viewer = null
        val nobodys = f.tasks.boards.board(BOARD_ID)
        val change = PatchedTaskUpdateRequest(title = Maybe.Present("X"))
        val made = assertIs<StapelResult.Err<TasksError>>(f.tasks.boards.updateTask(nobodys, "1", change))
        assertEquals(TasksErrorReason.SignedOut, made.error.reason)
        assertIs<StapelResult.Err<TasksError>>(f.tasks.boards.updateTask(mine, "1", change), "nor one of a known account while nobody is known")
        assertIs<StapelResult.Err<TasksError>>(f.tasks.boards.createBoard("ws-a", "B", "simple"))
        f.viewer = "other"
        assertIs<StapelResult.Err<TasksError>>(f.tasks.boards.updateTask(nobodys, "1", change))
        assertEquals(0, f.count(Ops.PATCH_TASK) + f.count(Ops.CREATE_BOARD))
        f.viewer = "me"
        f.act(task, TaskIntent.SaveTitle("X"))
        assertEquals(1, f.count(Ops.PATCH_TASK))
    }

    /** Runs the newest work first: a pool promises no order. */
    private class LastInFirstOut : CoroutineDispatcher() {
        private val waiting = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            waiting.addLast(block)
        }

        fun drain() {
            while (waiting.isNotEmpty()) waiting.removeLast().run()
        }
    }

    @Test
    fun twoSavesInARowKeepTheirOrderOnAnyDispatcher() = runTest {
        val pool = LastInFirstOut()
        val f = Fixture(this, appScope = CoroutineScope(backgroundScope.coroutineContext + pool))
        val task = open(f)
        repeat(4) { round ->
            f.act(task, TaskIntent.SetPriority(round * 2 + 1), TaskIntent.SetPriority(round * 2 + 2))
            repeat(4) {
                pool.drain()
                f.settle()
            }
        }
        assertEquals((1..8).toList<Int?>(), f.bodies(Ops.PATCH_TASK).map { (it as PatchedTaskUpdateRequest).priority.getOrNull() })
        assertEquals(8, task.state.value.task?.priority)
    }

    @Test
    fun aRefusedPartOfACardLeavesTheCardAndIsNotAskedForInALoop() = runTest {
        for (part in listOf(Ops.COMMENTS, Ops.CHECKLIST)) for (answer in listOf(forbidden, taskGone)) {
            val f = Fixture(this)
            f.transport.on(Ops.COMMENTS) { value(listOf(CommentResponse("c", "1", "me", "Hello", Instant.fromEpochSeconds(1)))) }
            f.transport.on(Ops.CHECKLIST) { value(listOf(ChecklistItemResponse("s", "Step", "pending", 0))) }
            val task = open(f)
            assertEquals(1 to 1, task.state.value.comments.size to task.state.value.checklist.size)
            var refused = 0
            // A loop would never let the test go on, so it is cut off.
            f.transport.on(part) { if (++refused <= 30) answer else value(emptyList<Any>()) }
            f.act(task, TaskIntent.Refresh)
            assertTrue(refused <= 3, "$part was asked for $refused times")
            assertTrue(f.count(Ops.TASK) <= 3, "the card was read ${f.count(Ops.TASK)} times")
            val s = task.state.value
            assertEquals("Card 1", s.task?.title)
            assertNull(s.error)
            assertEquals(if (part == Ops.COMMENTS) 0 to 1 else 1 to 0, s.comments.size to s.checklist.size, "what is refused leaves the screen")
            assertTrue((if (part == Ops.COMMENTS) s.commentsError else s.checklistError)?.isAccessRefusal == true)
        }
    }

    @Test
    fun anArchivedCardIsReadOnlyForEveryone() = runTest {
        val f = Fixture(this)
        f.cards = listOf(card("1", archived = true))
        val task = open(f)
        assertEquals(ReadOnlyReason.Archived, task.state.value.readOnly)
        everyWrite().forEach { f.act(task, it) }
        assertEquals(0, f.writes())
    }

    @Test
    fun aViewerChangesNothing() = runTest {
        val f = Fixture(this, permission = TasksPermission.View)
        val task = open(f)
        assertEquals(ReadOnlyReason.Permission, task.state.value.readOnly)
        everyWrite().forEach { f.act(task, it) }
        assertEquals(0, f.writes())
    }

    private fun everyWrite() = listOf(
        TaskIntent.SaveTitle("x"), TaskIntent.SaveDescription("x"), TaskIntent.SetPriority(1), TaskIntent.SetDue(Instant.fromEpochSeconds(1)),
        TaskIntent.Assign(listOf("u")), TaskIntent.AddStep("x"), TaskIntent.SetStep("s", ChecklistState.Done), TaskIntent.Comment("x"), TaskIntent.Archive,
    )

    private fun Fixture.writes() =
        listOf(Ops.PATCH_TASK, Ops.ASSIGN, Ops.ADD_STEP, Ops.SET_STEP, Ops.ADD_COMMENT, Ops.ARCHIVE_TASK).sumOf { count(it) }

    @Test
    fun stepsCommentsAndAssigneesAreWritten() = runTest {
        val f = Fixture(this)
        val step = ChecklistItemResponse("s", "Step", "pending", 0)
        f.transport.on(Ops.CHECKLIST) { value(listOf(step)) }
        val task = open(f)
        val effects = task.record(backgroundScope)
        f.transport.on(Ops.ADD_STEP) { value(step) }
        f.transport.on(Ops.SET_STEP) { value(step.copy(state = "done")) }
        f.transport.on(Ops.ADD_COMMENT) { value(CommentResponse("c", "1", "me", "Hello", Instant.fromEpochSeconds(1))) }
        f.transport.on(Ops.ASSIGN) { value(f.cards.first().copy(assigneeIds = listOf("u1", "u2"))) }
        f.act(task, TaskIntent.AddStep(" Next "), TaskIntent.AddStep(" "))
        f.act(task, TaskIntent.SetStep("s", ChecklistState.Done))
        f.act(task, TaskIntent.Comment(" Hello "), TaskIntent.Comment(" "))
        f.act(task, TaskIntent.Assign(listOf("u1", "u2")))
        f.act(task, TaskIntent.Archive)
        assertEquals(listOf<Any?>(ChecklistItemCreateRequest("Next")), f.bodies(Ops.ADD_STEP))
        assertEquals(listOf<Any?>(ChecklistItemStateRequest("done")), f.bodies(Ops.SET_STEP))
        assertEquals(listOf<Any?>(CommentCreateRequest("Hello")), f.bodies(Ops.ADD_COMMENT))
        assertEquals(listOf<Any?>(TaskAssignRequest(listOf("u1", "u2"))), f.bodies(Ops.ASSIGN))
        assertEquals(
            listOf(TaskEffect.StepAdded, TaskEffect.StepSet(ChecklistState.Done), TaskEffect.CommentAdded, TaskEffect.Assigned(2), TaskEffect.Archived),
            effects.effects,
        )
    }

    @Test
    fun aRefusedArchiveKeepsTheCard() = runTest {
        val f = Fixture(this)
        val task = open(f)
        val effects = task.record(backgroundScope)
        f.transport.on(Ops.ARCHIVE_TASK) { forbidden }
        f.act(task, TaskIntent.Archive)
        assertNotNull(task.state.value.archiveError)
        assertNotNull(task.state.value.task)
        assertEquals(emptyList(), effects.effects)
    }

    @Test
    fun aRefusedCardLeavesNothingAnyOtherFailureKeepsIt() = runTest {
        val f = Fixture(this)
        val task = open(f)
        for (failure in listOf(offline, signedOut)) {
            f.transport.on(Ops.TASK) { failure }
            f.act(task, TaskIntent.Refresh)
            assertNotNull(task.state.value.staleError)
            assertEquals("Card 1", task.state.value.task?.title)
        }
        f.transport.on(Ops.TASK) { taskGone }
        f.act(task, TaskIntent.Refresh)
        assertTrue(task.state.value.error?.isAccessRefusal == true)
        assertNull(task.state.value.task)
        assertTrue(f.count(Ops.TASK) <= 6, "a refusal does not start a loop of reads")
    }
}
