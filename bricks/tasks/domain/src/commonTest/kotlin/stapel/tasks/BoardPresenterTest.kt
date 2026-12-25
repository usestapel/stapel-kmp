@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.tasks

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.launch
import stapel.tasks.presentation.BoardState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import stapel.mvi.record
import stapel.result.TransportFailure
import stapel.result.ErrorEnvelope
import stapel.tasks.api.model.MoveResponse
import stapel.tasks.api.model.TaskMoveRequest
import stapel.tasks.board.ColumnDraft
import stapel.tasks.board.columnOf
import stapel.tasks.error.TasksErrorReason
import stapel.tasks.presentation.BoardEffect
import stapel.tasks.presentation.BoardFilter
import stapel.tasks.presentation.BoardIntent
import stapel.tasks.presentation.BoardPresenter
import stapel.tasks.presentation.MoveOutcome
import stapel.tasks.repo.CardsFilter
import stapel.testing.FakeAnswer
import stapel.wire.KeyPattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class BoardPresenterTest {
    private suspend fun TestScope.open(fixture: Fixture): BoardPresenter {
        fixture.signIn()
        return BoardPresenter(fixture.tasks, fixture.context, BOARD_ID).also {
            it.dispatch(BoardIntent.Visible(true))
            fixture.settle()
            assertTrue(it.state.value.loaded, "the board is read: ${it.state.value}")
        }
    }

    private fun Fixture.act(presenter: BoardPresenter, vararg intents: BoardIntent) {
        intents.forEach(presenter::dispatch)
        settle()
    }

    // ---- moving

    @Test
    fun aMoveShowsAtOnceAndStaysWhenApplied() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val effects = board.record(backgroundScope)
        val gate = f.held.hold(Ops.MOVE)
        f.act(board, BoardIntent.Move("1", "done"))
        assertEquals("done", board.state.value.cards.columnOf("1"), "before the server answered")
        assertTrue(board.state.value.move!!.inFlight)
        gate.complete(Unit)
        f.settle()
        assertEquals("done", board.state.value.cards.columnOf("1"))
        assertEquals(MoveOutcome.Applied, board.state.value.move?.outcome)
        assertEquals("9", board.state.value.cards.getValue("done").single().position, "the server's own place was read")
        assertEquals(listOf<Any?>(TaskMoveRequest("done", null)), f.bodies(Ops.MOVE))
        assertEquals(listOf<BoardEffect>(BoardEffect.Moved(MoveOutcome.Applied)), effects.effects)
        f.act(board, BoardIntent.DismissMove)
        assertNull(board.state.value.move)
    }

    @Test
    fun aMoveThatWasNotSavedGoesBack() = runTest {
        val f = Fixture(this)
        val board = open(f)
        f.transport.on(Ops.MOVE) { offline }
        val gate = f.held.hold(Ops.MOVE)
        f.act(board, BoardIntent.Move("1", "done"))
        assertEquals("done", board.state.value.cards.columnOf("1"))
        gate.complete(Unit)
        f.settle()
        assertEquals("todo", board.state.value.cards.columnOf("1"))
        assertEquals(listOf("1", "2"), board.state.value.cards.getValue("todo").map { it.id })
        assertEquals(MoveOutcome.Failed, board.state.value.move?.outcome)
        assertEquals(TasksErrorReason.Network, board.state.value.move?.error?.reason)
    }

    @Test
    fun aDeniedMoveGoesBackWithItsReason() = runTest {
        val f = Fixture(this)
        val board = open(f)
        f.transport.on(Ops.MOVE) { value(MoveResponse("denied", "tasks.reason.locked")) }
        f.act(board, BoardIntent.Move("1", "done"))
        assertEquals("todo", board.state.value.cards.columnOf("1"))
        assertEquals("tasks.reason.locked", board.state.value.move?.reasonKey)

        // How the pipeline reports the server's 409, whose body is no error envelope.
        f.transport.on(Ops.MOVE) { FakeAnswer.Failure(TransportFailure.HttpStatus(ErrorEnvelope.synthesized(409))) }
        f.act(board, BoardIntent.Move("1", "done"))
        assertEquals(MoveOutcome.Denied, board.state.value.move?.outcome)
        assertNull(board.state.value.move?.reasonKey)

        f.transport.on(Ops.MOVE) { value(MoveResponse("something new")) }
        f.act(board, BoardIntent.Move("1", "done"))
        assertEquals(MoveOutcome.Denied, board.state.value.move?.outcome, "an unknown answer must not keep the card there")
        assertEquals("todo", board.state.value.cards.columnOf("1"))
    }

    @Test
    fun aDeferredMoveStaysAndIsMarkedAlsoAfterTheSameAnswerIsReadAgain() = runTest {
        val f = Fixture(this)
        val board = open(f)
        f.transport.on(Ops.MOVE) { value(MoveResponse("deferred")) }
        f.act(board, BoardIntent.Move("1", "done"))
        f.pass(16.seconds)
        assertEquals("done", board.state.value.cards.columnOf("1"))
        assertEquals(setOf("1"), board.state.value.deferred)
        f.act(board, BoardIntent.Refresh)
        assertEquals(emptySet(), board.state.value.deferred)
    }

    @Test
    fun oneMoveAtATime() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val gate = f.held.hold(Ops.MOVE)
        f.act(board, BoardIntent.Move("1", "done"), BoardIntent.Move("2", "done"))
        gate.complete(Unit)
        f.settle()
        assertEquals(1, f.count(Ops.MOVE))
        assertEquals("todo", board.state.value.cards.columnOf("2"))
    }

    @Test
    fun aCardIsPutBetweenOthersOnlyWhenNothingIsHidden() = runTest {
        val f = Fixture(this)
        val board = open(f)
        assertTrue(board.state.value.canReorderCards)
        f.act(board, BoardIntent.Move("2", "todo", 0))
        assertEquals(listOf<Any?>(TaskMoveRequest("todo", 0)), f.bodies(Ops.MOVE))
        f.act(board, BoardIntent.Filter(BoardFilter(text = "card")))
        assertFalse(board.state.value.canReorderCards)
        assertTrue(board.state.value.canMoveCards)
    }

    // ---- reading again

    @Test
    fun cardsAreReadAgainOnATimerOnlyWhileVisible() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val first = f.count(Ops.CARDS)
        f.pass(16.seconds)
        assertEquals(first + 1, f.count(Ops.CARDS))
        assertEquals(1, f.count(Ops.BOARD), "the timer reads the cards only")
        f.cards += card("4")
        f.pass(15.seconds)
        assertEquals("todo", board.state.value.cards.columnOf("4"))
        f.act(board, BoardIntent.Visible(false))
        val left = f.count(Ops.CARDS)
        f.pass(60.seconds)
        assertEquals(left, f.count(Ops.CARDS))
        f.act(board, BoardIntent.Visible(true))
        assertEquals(left + 1, f.count(Ops.CARDS), "back in front: read at once")
        f.pollPaused = true
        f.pass(60.seconds)
        assertEquals(left + 1, f.count(Ops.CARDS))
    }

    @Test
    fun noTimerWithoutAnInterval() = runTest {
        val f = Fixture(this, pollEvery = null)
        open(f)
        val first = f.count(Ops.CARDS)
        f.pass(300.seconds)
        assertEquals(first, f.count(Ops.CARDS))
    }

    @Test
    fun anAnswerOlderThanTheMoveIsReadAgain() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val slow = f.held.hold(Ops.CARDS)
        // Another change makes the slow answer differ from what is shown.
        f.cards += card("4")
        f.act(board, BoardIntent.Refresh)
        val moving = f.held.hold(Ops.MOVE)
        f.act(board, BoardIntent.Move("1", "done"))
        val shown = board.record(backgroundScope)
        slow.complete(Unit)
        f.settle()
        moving.complete(Unit)
        f.settle()
        assertEquals(MoveOutcome.Applied, board.state.value.move?.outcome)
        assertEquals(setOf<String?>("done"), (shown.states + board.state.value).map { it.cards.columnOf("1") }.toSet(), "the card never jumps back")
    }

    @Test
    fun theTimerPausesWhileAMoveIsUnderWay() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val gate = f.held.hold(Ops.MOVE)
        f.act(board, BoardIntent.Move("1", "done"))
        val before = f.count(Ops.CARDS)
        f.pass(60.seconds)
        assertEquals(before, f.count(Ops.CARDS), "no read while moving")
        assertEquals("done", board.state.value.cards.columnOf("1"))
        gate.complete(Unit)
        f.settle()
        assertEquals(before + 1, f.count(Ops.CARDS), "one read after the move")
        f.pass(15.seconds)
        assertEquals(before + 2, f.count(Ops.CARDS), "the timer goes on")
    }

    @Test
    fun aReadThatStartedBeforeAMoveNeverPutsTheCardBack() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val slowCards = f.held.hold(Ops.CARDS)
        f.pass(15.seconds)
        val move = f.held.hold(Ops.MOVE)
        f.act(board, BoardIntent.Move("1", "done"))
        slowCards.complete(Unit)
        f.settle()
        assertEquals("done", board.state.value.cards.columnOf("1"), "the old answer arrived during the move")
        move.complete(Unit)
        f.settle()
        assertEquals("done", board.state.value.cards.columnOf("1"))
        assertEquals("9", board.state.value.cards.getValue("done").single().position)
    }

    @Test
    fun a401OrAFailedConnectionKeepsTheCardsAndSaysTheyAreOld() = runTest {
        for (failure in listOf(offline, signedOut, refusal("error.503.unavailable", 503), refusal("error.429.throttled", 429))) {
            val f = Fixture(this)
            val board = open(f)
            f.transport.on(Ops.CARDS) { failure }
            f.pass(16.seconds)
            val s = board.state.value
            assertNotNull(s.staleError, "$failure")
            assertNull(s.error)
            assertEquals("todo", s.cards.columnOf("1"))
            f.answerCards()
            f.act(board, BoardIntent.Refresh)
            assertNull(board.state.value.staleError)
            f.act(board, BoardIntent.Visible(false))
        }
    }

    @Test
    fun aBoardThatFailsAloneIsStaleToo() = runTest {
        val f = Fixture(this)
        val board = open(f)
        f.transport.on(Ops.BOARD) { offline }
        f.act(board, BoardIntent.Refresh)
        assertEquals(TasksErrorReason.Network, board.state.value.staleError?.reason)
        assertEquals("Board", board.state.value.board?.name)
        assertEquals("todo", board.state.value.cards.columnOf("1"))
    }

    @Test
    fun aFirstReadThatFailsIsAnErrorWithARetry() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.CARDS) { offline }
        f.signIn()
        val board = BoardPresenter(f.tasks, f.context, BOARD_ID)
        f.settle()
        assertEquals(TasksErrorReason.Network, board.state.value.error?.reason)
        assertFalse(board.state.value.loaded)
        f.answerCards()
        f.act(board, BoardIntent.Refresh)
        assertNull(board.state.value.error)
        assertTrue(board.state.value.loaded)
    }

    // ---- refusals

    @Test
    fun aRefusalEmptiesTheBoardAndItsCache() = runTest {
        for (answer in listOf(forbidden, boardGone)) for (op in listOf(Ops.CARDS, Ops.BOARD)) {
            val f = Fixture(this)
            val board = open(f)
            f.act(board, BoardIntent.OpenTask("1"))
            f.transport.on(op) { answer }
            f.act(board, BoardIntent.Refresh)
            val s = board.state.value
            assertTrue(s.error?.isAccessRefusal == true, "$op: $s")
            assertEquals(emptyMap(), s.cards)
            assertEquals(emptyList(), s.columns)
            assertNull(s.board)
            assertNull(s.staleError)
            // A second screen of the same board has nothing to show either, and asks nothing.
            val reads = f.transport.calls.size
            val second = BoardPresenter(f.tasks, f.context, BOARD_ID)
            f.settle()
            assertTrue(second.state.value.error?.isAccessRefusal == true)
            f.pass(60.seconds)
            assertEquals(reads, f.transport.calls.size, "a refused board is not read on a timer")
            assertNull(f.cache.peek(f.boardsSpecOf())?.data?.firstOrNull { it.id == BOARD_ID })
            f.act(board, BoardIntent.Visible(false))
        }
    }

    @Test
    fun aRefusedBoardComesBackOnlyWhenBothReadsAnswerAndForEveryScreen() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val second = BoardPresenter(f.tasks, f.context, BOARD_ID)
        f.transport.on(Ops.CARDS) { forbidden }
        f.transport.on(Ops.BOARD) { forbidden }
        f.act(board, BoardIntent.Refresh)
        f.answerCards()
        f.act(board, BoardIntent.Refresh)
        assertTrue(board.state.value.error?.isAccessRefusal == true, "the cards alone answer")
        assertEquals(emptyMap(), board.state.value.cards)
        f.transport.on(Ops.BOARD) { value(board()) }
        f.act(board, BoardIntent.Refresh)
        for (screen in listOf(board, second)) {
            assertNull(screen.state.value.error)
            assertEquals("todo", screen.state.value.cards.columnOf("1"))
        }
    }

    @Test
    fun aLateAnswerDoesNotRefillARefusedBoard() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val slow = f.held.hold(Ops.CARDS)
        f.transport.on(Ops.BOARD) { forbidden }
        f.act(board, BoardIntent.Refresh)
        assertTrue(board.state.value.error?.isAccessRefusal == true)
        slow.complete(Unit)
        f.settle()
        assertEquals(emptyMap(), board.state.value.cards)
        assertEquals(0, f.cache.remove(KeyPattern.of("tasks", "ws=ws-a", "b=$BOARD_ID")), "nothing is held")
    }

    @Test
    fun aRefusalOfOneAccountIsNotAnothers() = runTest {
        val f = Fixture(this)
        val board = open(f)
        f.transport.on(Ops.CARDS) { forbidden }
        f.act(board, BoardIntent.Refresh, BoardIntent.Visible(false))
        f.answerCards()
        f.viewer = "other"
        f.cache.setAccount("other")
        val theirs = BoardPresenter(f.tasks, f.context, BOARD_ID)
        f.settle()
        assertTrue(theirs.state.value.loaded, "${theirs.state.value}")
    }

    @Test
    fun aReadStillAskedForByOneAccountIsNotMadeAsTheNext() = runTest {
        val f = Fixture(this)
        f.signIn()
        val mine = f.tasks.boards.board(BOARD_ID)
        backgroundScope.launch { f.tasks.boards.cards(mine).collect {} }
        f.settle()
        val before = f.count(Ops.CARDS)
        f.transport.on(Ops.CARDS) { forbidden }
        f.signInAs("other")
        assertEquals(before, f.count(Ops.CARDS))
        assertNull(f.tasks.boards.refusal(mine).first(), "what the next account may not see is not refused to this one")
    }

    // ---- the open card

    @Test
    fun aRefusedOpenCardIsClosedAndReportedOnce() = runTest {
        for (answer in listOf(forbidden, taskGone)) {
            val f = Fixture(this)
            val board = open(f)
            val effects = board.record(backgroundScope)
            f.transport.on(Ops.TASK) { answer }
            f.act(board, BoardIntent.OpenTask("1"))
            f.pass(5.seconds)
            assertNull(board.state.value.openTaskId)
            assertEquals(
                listOf("open 1", "open null", "refused"),
                effects.effects.map { e ->
                    when (e) {
                        is BoardEffect.OpenTaskChanged -> "open ${e.taskId}"
                        is BoardEffect.OpenTaskRefused -> "refused"
                        else -> "$e"
                    }
                },
            )
            assertTrue(board.state.value.loaded, "the board itself stays")
            f.act(board, BoardIntent.Visible(false))
        }
    }

    @Test
    fun aRefusedBoardClosesItsOpenCardAndReportsIt() = runTest {
        val f = Fixture(this)
        val board = open(f)
        f.act(board, BoardIntent.OpenTask("1"))
        val effects = board.record(backgroundScope)
        f.transport.on(Ops.CARDS) { forbidden }
        f.act(board, BoardIntent.Refresh)
        assertNull(board.state.value.openTaskId)
        assertEquals(1, effects.effects.count { it is BoardEffect.OpenTaskRefused })
        assertEquals(1, effects.effects.count { it == BoardEffect.OpenTaskChanged(null) })
    }

    @Test
    fun aRefusedBoardReportsItsOpenCardEvenWhileTheCardIsStillRead() = runTest {
        val f = Fixture(this)
        val board = open(f)
        f.held.hold(Ops.TASK)
        f.act(board, BoardIntent.OpenTask("1"))
        val effects = board.record(backgroundScope)
        f.transport.on(Ops.CARDS) { forbidden }
        f.act(board, BoardIntent.Refresh)
        assertNull(board.state.value.openTaskId)
        assertEquals(1, effects.effects.count { it is BoardEffect.OpenTaskRefused })
    }

    @Test
    fun aFailedConnectionLeavesTheCardOpen() = runTest {
        for (failure in listOf(offline, signedOut)) {
            val f = Fixture(this)
            val board = open(f)
            f.transport.on(Ops.TASK) { failure }
            f.act(board, BoardIntent.OpenTask("1"))
            assertEquals("1", board.state.value.openTaskId)
            f.act(board, BoardIntent.Visible(false))
        }
    }

    @Test
    fun aCardOfAnotherBoardIsClosedWithoutARefusal() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val effects = board.record(backgroundScope)
        f.transport.on(Ops.TASK) { value(card("7", boardId = OTHER_BOARD_ID)) }
        f.act(board, BoardIntent.OpenTask("7"))
        assertEquals(listOf<BoardEffect>(BoardEffect.OpenTaskChanged("7"), BoardEffect.OpenTaskChanged(null)), effects.effects)
    }

    // ---- the workspace

    @Test
    fun anotherWorkspaceStartsOverAndReadsItsOwn() = runTest {
        val f = Fixture(this, pollEvery = null, partitions = true)
        val board = open(f)
        val effects = board.record(backgroundScope)
        f.act(board, BoardIntent.OpenTask("1"), BoardIntent.Filter(BoardFilter(text = "x")))
        val gate = f.held.hold(Ops.CARDS)
        f.cards = listOf(card("b1"))
        val states = mutableListOf<BoardState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { board.state.collect { states += it } }
        f.moveTo("ws-b")
        f.settle()
        assertTrue(states.none { it.error != null || it.staleError != null }, "a move is not an error")
        val s = board.state.value
        assertEquals("ws-b", s.workspace)
        assertEquals(emptyMap(), s.cards, "nothing of the other workspace while loading")
        assertFalse(s.loaded)
        assertNull(s.board?.takeIf { !s.loaded && s.cards.isNotEmpty() })
        assertEquals(BoardFilter(), s.filter)
        assertNull(s.openTaskId)
        assertTrue(BoardEffect.OpenTaskChanged(null) in effects.effects)
        gate.complete(Unit)
        f.settle()
        assertEquals(listOf("b1"), board.state.value.cards.getValue("todo").map { it.id })
    }

    @Test
    fun aRefusedBoardNoticesAMoveToo() = runTest {
        val f = Fixture(this, pollEvery = null, partitions = true)
        val board = open(f)
        f.transport.on(Ops.CARDS) { forbidden }
        f.act(board, BoardIntent.Refresh)
        assertNotNull(board.state.value.error)
        f.answerCards()
        f.moveTo("ws-b")
        f.settle()
        assertEquals("ws-b", board.state.value.workspace)
        assertNull(board.state.value.error)
        assertTrue(board.state.value.loaded)
    }

    @Test
    fun anotherAccountStartsOverAndReadsAsItself() = runTest {
        val f = Fixture(this, pollEvery = null)
        val board = open(f)
        f.act(board, BoardIntent.OpenTask("1"), BoardIntent.Filter(BoardFilter(text = "x")))
        f.cards = listOf(card("theirs"))
        f.signInAs("other")
        val s = board.state.value
        assertEquals("ws-a" to "other", s.workspace to s.viewer)
        assertNull(s.error)
        assertNull(s.staleError)
        assertNull(s.openTaskId)
        assertEquals(BoardFilter(), s.filter)
        assertEquals(listOf("theirs"), s.cards.getValue("todo").map { it.id })
        f.act(board, BoardIntent.Move("theirs", "done"))
        assertEquals(MoveOutcome.Applied, board.state.value.move?.outcome, "it writes as the account that is signed in")
    }

    @Test
    fun theNextAccountIsNotShownWhatIsHeldBeforeItsOwnDataOpens() = runTest {
        val f = Fixture(this, pollEvery = null)
        val board = open(f)
        val gate = f.held.hold(Ops.CARDS)
        // A sign-in over a live session: the account is named, the cache has not followed yet.
        f.viewer = "other"
        f.act(board, BoardIntent.Refresh)
        assertEquals("other", board.state.value.viewer)
        assertEquals(emptyMap(), board.state.value.cards)
        gate.complete(Unit)
    }

    @Test
    fun aWriteOfTheAccountBeforeDoesNotHoldBackTheNextOne() = runTest {
        val f = Fixture(this, pollEvery = null)
        val board = open(f)
        val gate = f.held.hold(Ops.MOVE)
        f.act(board, BoardIntent.Move("1", "done"))
        // Reads of the account before wait for its move; the next account's must not join them.
        f.signInAs("other")
        assertEquals("other", board.state.value.viewer)
        assertTrue(board.state.value.loaded, "${board.state.value}")
        gate.complete(Unit)
        f.settle()
        assertNull(board.state.value.error)
        assertNull(board.state.value.staleError)
    }

    @Test
    fun aCardOpenedBeforeTheAccountIsKnownStaysOpen() = runTest {
        val f = Fixture(this, pollEvery = null)
        f.viewer = null
        val board = BoardPresenter(f.tasks, f.context, BOARD_ID)
        val effects = board.record(backgroundScope)
        f.act(board, BoardIntent.OpenTask("1"))
        f.signInAs("me")
        assertEquals("me", board.state.value.viewer)
        assertTrue(board.state.value.loaded)
        assertEquals("1", board.state.value.openTaskId)
        assertEquals(listOf<BoardEffect>(BoardEffect.OpenTaskChanged("1")), effects.effects)
        f.transport.on(Ops.TASK) { taskGone }
        f.act(board, BoardIntent.Refresh)
        assertNull(board.state.value.openTaskId, "and is still watched")
    }

    @Test
    fun aSwitchNobodyReportedIsSeenAtTheNextTickAndIntent() = runTest {
        val f = Fixture(this)
        val board = open(f)
        f.workspace = "ws-b"
        f.pass(16.seconds)
        assertEquals("ws-b", board.state.value.workspace)
        f.workspace = "ws-c"
        f.act(board, BoardIntent.Move("1", "done"))
        assertEquals("ws-c", board.state.value.workspace)
        assertEquals(0, f.count(Ops.MOVE), "the move was meant for the other workspace")
    }

    @Test
    fun anAnswerThatArrivesAfterASwitchIsDropped() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val slow = f.held.hold(Ops.CARDS)
        f.cards = listOf(card("secret"))
        f.act(board, BoardIntent.Refresh)
        f.workspace = "ws-b"
        slow.complete(Unit)
        f.settle()
        f.workspace = "ws-a"
        assertNull(f.cache.peek(f.cardsSpecOf("ws-a"))?.data?.cards?.values?.flatten()?.firstOrNull { it.id == "secret" })
    }

    // ---- what the person may do

    @Test
    fun aViewerChangesNothing() = runTest {
        val f = Fixture(this, permission = TasksPermission.View)
        val board = open(f)
        f.act(
            board, BoardIntent.Move("1", "done"), BoardIntent.CreateTask("todo", "New"),
            BoardIntent.ReorderColumns(listOf("done", "todo")), BoardIntent.AddColumn(ColumnDraft("Review")),
        )
        assertEquals("todo", board.state.value.cards.columnOf("1"))
        assertEquals(0, f.count(Ops.MOVE) + f.count(Ops.CREATE_TASK) + f.count(Ops.REORDER) + f.count(Ops.ADD_COLUMN))
    }

    @Test
    fun anEditorWorksWithCardsButNotColumns() = runTest {
        val f = Fixture(this, permission = TasksPermission.Edit)
        val board = open(f)
        val effects = board.record(backgroundScope)
        f.transport.on(Ops.CREATE_TASK) { value(card("new").also { f.cards += it }) }
        f.act(
            board, BoardIntent.Move("1", "done"), BoardIntent.ReorderColumns(listOf("done", "todo")),
            BoardIntent.AddColumn(ColumnDraft("Review")), BoardIntent.CreateTask("todo", " "), BoardIntent.CreateTask("todo", " New "),
        )
        assertEquals(1, f.count(Ops.MOVE))
        assertEquals(1, f.count(Ops.CREATE_TASK), "a blank title is not sent")
        assertEquals(0, f.count(Ops.REORDER) + f.count(Ops.ADD_COLUMN))
        assertTrue(BoardEffect.TaskCreated("todo", "new") in effects.effects)
        assertEquals("todo", board.state.value.cards.columnOf("new"))
        f.permission.value = TasksPermission.View
        f.act(board, BoardIntent.Move("2", "done"))
        assertEquals(1, f.count(Ops.MOVE), "a permission taken away applies at once")
    }

    @Test
    fun aManagerAddsAndReordersColumns() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val effects = board.record(backgroundScope)
        f.transport.on(Ops.ADD_COLUMN) { refusal("error.409.tasks_column_exists", 409) }
        f.act(board, BoardIntent.AddColumn(ColumnDraft("Done")))
        assertEquals(TasksErrorReason.ColumnExists, board.state.value.addColumnError?.reason)
        f.transport.on(Ops.REORDER) { value(columns) }
        f.transport.on(Ops.ADD_COLUMN) { value(column("review", 3)) }
        f.act(board, BoardIntent.AddColumn(ColumnDraft("Review", "review", 3)), BoardIntent.ReorderColumns(listOf("done", "doing", "todo")))
        assertEquals(listOf<BoardEffect>(BoardEffect.ColumnAdded, BoardEffect.ColumnsReordered), effects.effects)
        assertNull(board.state.value.addColumnError)
    }

    @Test
    fun aCardThatWasNotCreatedSaysWhyInItsColumn() = runTest {
        val f = Fixture(this)
        val board = open(f)
        f.transport.on(Ops.CREATE_TASK) { forbidden }
        f.act(board, BoardIntent.CreateTask("doing", "New"))
        assertEquals(setOf("doing"), board.state.value.createErrors.keys)
        assertTrue(board.state.value.loaded, "a refused write is not a refused board")
    }

    @Test
    fun theServerPartOfTheFilterIsAskedForTheTextIsNot() = runTest {
        val f = Fixture(this)
        val board = open(f)
        val before = f.count(Ops.CARDS)
        f.act(board, BoardIntent.Filter(BoardFilter(text = "card 2")))
        assertEquals(before, f.count(Ops.CARDS))
        assertEquals(listOf("2"), board.state.value.visibleCards.values.flatten().map { it.id })
        f.act(board, BoardIntent.Filter(BoardFilter(server = CardsFilter(category = "done", assigneeId = "u1"))))
        val query = f.transport.calls.last { it.first == Ops.CARDS }.second.query.filter { it.second != null }.toMap()
        assertEquals(mapOf<String, String?>("assignee_id" to "u1", "category" to "done"), query)
    }
}
