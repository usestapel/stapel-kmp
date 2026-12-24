package stapel.tasks

import stapel.tasks.api.model.BoardCardsResponse
import stapel.tasks.api.model.ChecklistItemResponse
import stapel.tasks.board.ChecklistProgress
import stapel.tasks.board.CardOrder
import stapel.tasks.board.applyMove
import stapel.tasks.board.assembleBoard
import stapel.tasks.board.checklistProgress
import stapel.tasks.board.columnKey
import stapel.tasks.board.columnOf
import stapel.tasks.board.comparePositions
import stapel.tasks.board.filterByText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

class BoardRulesTest {
    private val answer = BoardCardsResponse(
        BOARD_ID, columns.reversed(),
        mapOf("todo" to listOf(card("b", position = "2"), card("a", position = "1")), "gone" to listOf(card("x", column = "gone"))),
    )

    @Test
    fun positionsBeyondDoublePrecisionStayApart() {
        val a = "1.000000000000000000001"
        val b = "1.000000000000000000002"
        assertEquals(a.toDouble(), b.toDouble())
        assertTrue(comparePositions(a, b) < 0)
        assertTrue(comparePositions("10", "9.5") > 0)
        assertTrue(comparePositions("-2", "-1") < 0)
        assertTrue(comparePositions("-1", "0.5") < 0)
        assertEquals(0, comparePositions("1.50", "01.5"))
        assertEquals(0, comparePositions("-0", "0.0"))
        assertEquals(0, comparePositions("not a number", "0"))
    }

    @Test
    fun cardsOfOnePlaceAreOrderedByAgeThenId() {
        val old = card("z").copy(createdAt = Instant.fromEpochSeconds(1))
        val new = card("a").copy(createdAt = Instant.fromEpochSeconds(2))
        assertEquals(listOf("z", "a"), listOf(new, old).sortedWith(CardOrder).map { it.id })
        assertEquals(listOf("a", "b"), listOf(card("b"), card("a")).sortedWith(CardOrder).map { it.id })
    }

    @Test
    fun everyColumnHasAGroupInOrderAndCardsOfAnUnknownColumnAreLeftOut() {
        val board = assembleBoard(answer)
        assertEquals(listOf("todo", "doing", "done"), board.keys.toList())
        assertEquals(listOf("a", "b"), board.getValue("todo").map { it.id })
        assertEquals(emptyList(), board.getValue("doing"))
        assertNull(board.columnOf("x"))
    }

    @Test
    fun aMovePutsTheCardAtAPlaceCountedWithoutIt() {
        val board = assembleBoard(answer)
        assertEquals(listOf("b", "a"), applyMove(board, "a", "todo", 1, null).getValue("todo").map { it.id })
        assertEquals(listOf("b", "a"), applyMove(board, "a", "todo", null, null).getValue("todo").map { it.id })
        val moved = applyMove(board, "a", "done", 7, "done")
        assertEquals("done", moved.getValue("done").single().column)
        assertEquals("done", moved.getValue("done").single().category)
        assertEquals("done", moved.columnOf("a"))
        assertSame(board, applyMove(board, "a", "nowhere", 0, null))
        assertSame(board, applyMove(board, "nobody", "done", 0, null))
    }

    @Test
    fun theTextFilterIgnoresCaseAndKeepsColumns() {
        val board = assembleBoard(answer)
        assertEquals(listOf("b"), filterByText(board, " CARD B ").getValue("todo").map { it.id })
        assertEquals(board.keys, filterByText(board, "zzz").keys)
        assertSame(board, filterByText(board, "  "))
    }

    @Test
    fun progressIsAbsentWithoutSteps() {
        assertNull(checklistProgress(card("a")))
        val steps = listOf("done", "failed", "pending").mapIndexed { i, s -> ChecklistItemResponse("$i", "Step", s, i) }
        assertEquals(ChecklistProgress(1, 3), checklistProgress(card("a").copy(checklist = steps)))
    }

    @Test
    fun everyNameHasAKeyAndDifferentNamesHaveDifferentOnes() {
        assertEquals("in_review", columnKey(" In review! "))
        assertEquals("", columnKey(" !? "))
        val ready = columnKey("Готово 2")
        assertTrue(Regex("[a-z0-9_]{1,64}").matches(ready), ready)
        assertEquals(ready, columnKey("готово 2"))
        assertNotEquals(ready, columnKey("В работе 2"))
        assertTrue(columnKey("слово".repeat(40) + "a".repeat(200)).length <= 64)
    }
}
