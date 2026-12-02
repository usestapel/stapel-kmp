package stapel.image.editor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EditHistoryTest {
    @Test
    fun undoAndRedoWalkTheSteps() {
        val h = EditHistory(0)
        assertFalse(h.canUndo)
        h.push(1); h.push(2); h.push(3)
        assertEquals(2, h.undo())
        assertEquals(1, h.undo())
        assertTrue(h.canRedo)
        assertEquals(2, h.redo())
        assertEquals(3, h.redo())
        assertFalse(h.canRedo)
        assertEquals(3, h.redo(), "nothing to redo: unchanged")
    }

    @Test
    fun aNewStepClearsRedo() {
        val h = EditHistory("a")
        h.push("b"); h.push("c")
        h.undo()
        h.push("d")
        assertFalse(h.canRedo)
        assertEquals("b", h.undo())
        assertEquals("a", h.undo())
        assertFalse(h.canUndo)
        assertEquals("a", h.undo(), "nothing to undo: unchanged")
    }

    @Test
    fun theHistoryIsBounded() {
        val h = EditHistory(0, limit = 3)
        for (i in 1..10) h.push(i)
        assertEquals(3, h.undoDepth)
        assertEquals(9, h.undo()); assertEquals(8, h.undo()); assertEquals(7, h.undo())
        assertFalse(h.canUndo, "the oldest steps are forgotten")
        assertEquals(7, h.present)
        assertFailsWith<IllegalArgumentException> { EditHistory(0, limit = 0) }
    }

    @Test
    fun anEqualValueIsNotAStep() {
        val h = EditHistory(listOf(1))
        h.push(listOf(1))
        assertFalse(h.canUndo)
    }
}
