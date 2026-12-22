package stapel.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ComposerKeysTest {
    private fun action(
        key: Key = Key.Enter,
        shift: Boolean = false,
        ctrl: Boolean = false,
        meta: Boolean = false,
        alt: Boolean = false,
        composing: Boolean = false,
        hardware: Boolean? = true,
        pointer: Boolean = false,
    ) = composerKeyAction(key, shift, ctrl, meta, alt, composing, hardware, pointer)

    @Test
    fun hardwareEnterAndNumPadEnterSendOnEveryLayout() {
        for (pointer in listOf(true, false)) {
            assertEquals(ComposerKeyAction.Send, action(pointer = pointer))
            assertEquals(ComposerKeyAction.Send, action(key = Key.NumPadEnter, pointer = pointer))
        }
    }

    @Test
    fun shiftCtrlAndMetaEnterBreakTheLine() {
        assertEquals(ComposerKeyAction.NewLine, action(shift = true))
        assertEquals(ComposerKeyAction.NewLine, action(ctrl = true))
        assertEquals(ComposerKeyAction.NewLine, action(meta = true))
        assertEquals(ComposerKeyAction.NewLine, action(key = Key.NumPadEnter, ctrl = true))
    }

    @Test
    fun altEnterCompositionAndOtherKeysAreTheFields() {
        assertEquals(ComposerKeyAction.Native, action(alt = true))
        assertEquals(ComposerKeyAction.Native, action(composing = true))
        assertEquals(ComposerKeyAction.Native, action(composing = true, shift = true))
        assertEquals(ComposerKeyAction.Native, action(key = Key.A))
        assertEquals(ComposerKeyAction.Native, action(key = Key.Spacebar, ctrl = true))
    }

    @Test
    fun anOnScreenKeyboardsEnterIsTheFieldsNewLine() {
        assertEquals(ComposerKeyAction.Native, action(hardware = false, pointer = true))
        assertEquals(ComposerKeyAction.Native, action(hardware = false, shift = true))
    }

    @Test
    fun anUnknownKeyboardFollowsTheLayout() {
        assertEquals(ComposerKeyAction.Send, action(hardware = null, pointer = true))
        assertEquals(ComposerKeyAction.Native, action(hardware = null, pointer = false))
    }

    @Test
    fun theLineBreakReplacesTheSelectionAndLeavesTheCaretAfterIt() {
        assertEquals(TextFieldValue("ab\ncd", TextRange(3)), TextFieldValue("abcd", TextRange(2)).withLineBreak())
        assertEquals(TextFieldValue("a\nd", TextRange(2)), TextFieldValue("abcd", TextRange(1, 3)).withLineBreak())
        assertEquals(TextFieldValue("a\nd", TextRange(2)), TextFieldValue("abcd", TextRange(3, 1)).withLineBreak())
        assertEquals(TextFieldValue("\n", TextRange(1)), TextFieldValue("").withLineBreak())
        val composed = TextFieldValue("ab", TextRange(2), composition = TextRange(0, 2)).withLineBreak()
        assertEquals(null, composed.composition)
    }

    private class Field(var value: TextFieldValue) {
        var sends = 0
        val change: (TextFieldValue) -> Unit = { value = it }
        val send: () -> Unit = { sends++ }
    }

    @Test
    fun theHandlerActsOnKeyDownAndSwallowsTheWholePress() {
        val h = ComposerKeyHandler(takesEnterDown = false)
        val f = Field(TextFieldValue("hi", TextRange(1)))
        assertTrue(h.onKey(ComposerKeyPhase.Down, true, ComposerKeyAction.NewLine, f.value, true, f.change, f.send))
        assertEquals(TextFieldValue("h\ni", TextRange(2)), f.value)
        assertTrue(h.onKey(ComposerKeyPhase.Up, true, ComposerKeyAction.NewLine, f.value, true, f.change, f.send))
        assertTrue(h.onKey(ComposerKeyPhase.Down, true, ComposerKeyAction.Send, f.value, true, f.change, f.send))
        assertTrue(h.onKey(ComposerKeyPhase.Up, true, ComposerKeyAction.Send, f.value, true, f.change, f.send))
        assertEquals(1, f.sends)
        assertFalse(h.onKey(ComposerKeyPhase.Down, false, ComposerKeyAction.Native, f.value, true, f.change, f.send))
    }

    @Test
    fun aDraftThatCannotBeSentIsNotSentAndGetsNoLineBreak() {
        val h = ComposerKeyHandler(takesEnterDown = false)
        val f = Field(TextFieldValue("  ", TextRange(2)))
        assertTrue(h.onKey(ComposerKeyPhase.Down, true, ComposerKeyAction.Send, f.value, false, f.change, f.send))
        assertEquals(0, f.sends)
        assertEquals("  ", f.value.text)
    }

    @Test
    fun aKeyUpWithoutItsKeyDownDoesNothingWhereThePlatformDeliversKeyDowns() {
        val h = ComposerKeyHandler(takesEnterDown = false)
        val f = Field(TextFieldValue("hi", TextRange(2)))
        h.onKey(ComposerKeyPhase.Up, false, ComposerKeyAction.Native, f.value, true, f.change, f.send)
        f.value = TextFieldValue("hi\n", TextRange(3))
        assertTrue(h.onKey(ComposerKeyPhase.Up, true, ComposerKeyAction.Send, f.value, true, f.change, f.send))
        assertEquals(0, f.sends, "a press that began elsewhere never sends")
    }

    @Test
    fun whereThePlatformTakesKeyDownASendTakesBackTheLineBreakItWrote() {
        val h = ComposerKeyHandler(takesEnterDown = true)
        val f = Field(TextFieldValue("hi", TextRange(2)))
        h.onKey(ComposerKeyPhase.Up, false, ComposerKeyAction.Native, f.value, true, f.change, f.send) // the last letter's key-up
        f.value = TextFieldValue("hi\n", TextRange(3)) // the platform's own Enter
        assertTrue(h.onKey(ComposerKeyPhase.Up, true, ComposerKeyAction.Send, f.value, true, f.change, f.send))
        assertEquals(1, f.sends)
        assertEquals("hi", f.value.text)
    }

    @Test
    fun whereThePlatformTakesKeyDownAnUnmatchedPressNeverSends() {
        val h = ComposerKeyHandler(takesEnterDown = true)
        val f = Field(TextFieldValue("hi", TextRange(2)))
        h.onKey(ComposerKeyPhase.Up, false, ComposerKeyAction.Native, f.value, true, f.change, f.send)
        f.value = TextFieldValue("hi\n\n\n", TextRange(5)) // a held key
        h.onKey(ComposerKeyPhase.Up, true, ComposerKeyAction.Send, f.value, true, f.change, f.send)
        assertEquals(0, f.sends)
        assertEquals("hi\n\n\n", f.value.text)
    }

    @Test
    fun whereThePlatformTakesKeyDownAPressWhoseKeyDownWasSeenIsNotActedOnAtKeyUp() {
        val h = ComposerKeyHandler(takesEnterDown = true)
        val f = Field(TextFieldValue("ka", TextRange(2), composition = TextRange(0, 2)))
        h.onKey(ComposerKeyPhase.Up, false, ComposerKeyAction.Native, f.value, true, f.change, f.send)
        // Enter during the composition reaches the field, which commits it with a line break.
        assertFalse(h.onKey(ComposerKeyPhase.Down, true, ComposerKeyAction.Native, f.value, true, f.change, f.send))
        f.value = TextFieldValue("ka\n", TextRange(3))
        h.onKey(ComposerKeyPhase.Up, true, ComposerKeyAction.Send, f.value, true, f.change, f.send)
        assertEquals(0, f.sends)
        assertEquals("ka\n", f.value.text)
    }

    @Test
    fun whereThePlatformTakesKeyDownAMissingLineBreakIsWritten() {
        val h = ComposerKeyHandler(takesEnterDown = true)
        val f = Field(TextFieldValue("hi", TextRange(1)))
        h.onKey(ComposerKeyPhase.Up, false, ComposerKeyAction.Native, f.value, true, f.change, f.send)
        h.onKey(ComposerKeyPhase.Up, true, ComposerKeyAction.NewLine, f.value, true, f.change, f.send) // Cmd+Enter wrote nothing
        assertEquals(TextFieldValue("h\ni", TextRange(2)), f.value)
        h.onKey(ComposerKeyPhase.Up, false, ComposerKeyAction.Native, f.value, true, f.change, f.send)
        f.value = f.value.withLineBreak() // Shift+Enter: the platform wrote it
        h.onKey(ComposerKeyPhase.Up, true, ComposerKeyAction.NewLine, f.value, true, f.change, f.send)
        assertEquals("h\n\ni", f.value.text)
    }
}
