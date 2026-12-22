package stapel.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import stapel.chat.presentation.ThreadIntent
import stapel.ui.LocalStapelKeySource
import stapel.ui.StapelInput
import stapel.ui.StapelKeySource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The composer keyboard canon (stapel-ui `ComposerKeyAction`): with a hardware keyboard Enter and
 * NumPadEnter send on every layout, Shift, Ctrl and Cmd+Enter break the line at the caret; an on-screen
 * keyboard's Enter never sends; a blank draft is never sent.
 */
@OptIn(ExperimentalTestApi::class)
class ComposerKeysTest {
    private fun ComposeUiTest.fieldText(): String =
        onNodeWithTag(ChatTestTags.COMPOSER).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun ComposeUiTest.press(keys: KeyInjectionScope.() -> Unit) {
        val field = onNodeWithTag(ChatTestTags.COMPOSER)
        field.performClick()
        field.performKeyInput(keys)
        waitForIdle()
    }

    @Test
    fun hardwareEnterAndNumPadEnterSendOnPointerAndTouchLayouts() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        // A known hardware keyboard: the web cannot classify its keys, so the test states it.
        val h = harness {
            CompositionLocalProvider(LocalStapelKeySource provides StapelKeySource { true }) {
                ThreadScreen(thread().copy(composer = "hi"), intents.sink, {})
            }
        }
        for (input in listOf(StapelInput.Pointer, StapelInput.Touch)) {
            h.input = input
            waitForIdle()
            intents.all.clear()
            press { pressKey(Key.Enter) }
            assertEquals(1, intents.all.count { it == ThreadIntent.Send }, "$input: Enter sends")
            press { pressKey(Key.NumPadEnter) }
            assertEquals(2, intents.all.count { it == ThreadIntent.Send }, "$input: NumPadEnter sends")
        }
    }

    @Test
    fun aWhitespaceOnlyDraftIsNotSentAndKeepsItsText() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val h = harness { ThreadScreen(thread().copy(composer = "   "), intents.sink, {}) }
        h.input = StapelInput.Pointer
        waitForIdle()
        press { pressKey(Key.Enter) }
        assertFalse(ThreadIntent.Send in intents.all)
        assertEquals("   ", fieldText())
    }

    @Test
    fun shiftCtrlAndCmdEnterBreakTheLineAtTheCaret() = runComposeUiTest {
        var text by mutableStateOf("")
        var sends = 0
        val h = harness { ChatComposer(text, { text = it }, { sends++ }) }
        h.input = StapelInput.Pointer
        for (modifier in listOf(Key.ShiftLeft, Key.CtrlLeft, Key.MetaLeft)) {
            text = "abcd"
            waitForIdle()
            val field = onNodeWithTag(ChatTestTags.COMPOSER)
            field.performClick()
            field.performTextInputSelection(TextRange(2))
            field.performKeyInput { withKeyDown(modifier) { pressKey(Key.Enter) } }
            waitForIdle()
            assertEquals("ab\ncd", fieldText(), "$modifier+Enter breaks the line at the caret")
            assertEquals("ab\ncd", text, "$modifier+Enter: the draft holds the break")
            assertEquals(0, sends, "$modifier+Enter does not send")
            field.performTextInput("a")
            waitForIdle()
            assertEquals("ab\nacd", text, "$modifier+Enter: the caret is right after the break")
        }
    }

    @Test
    fun aLineBreakReplacesTheSelection() = runComposeUiTest {
        var text by mutableStateOf("")
        val h = harness { ChatComposer(text, { text = it }, {}) }
        h.input = StapelInput.Pointer
        text = "abcd"
        waitForIdle()
        val field = onNodeWithTag(ChatTestTags.COMPOSER)
        field.performClick()
        field.performTextInputSelection(TextRange(1, 3))
        field.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals("a\nd", text)
    }

    @Test
    fun anOnScreenKeyboardsEnterNeverSends() = runComposeUiTest {
        var text by mutableStateOf("")
        var sends = 0
        val h = harness {
            CompositionLocalProvider(LocalStapelKeySource provides StapelKeySource { false }) {
                ChatComposer(text, { text = it }, { sends++ })
            }
        }
        for (input in listOf(StapelInput.Touch, StapelInput.Pointer)) {
            h.input = input
            text = "hi"
            waitForIdle()
            press { pressKey(Key.Enter) }
            assertEquals(0, sends, "$input: an on-screen Enter is the field's new line")
            assertTrue(text.startsWith("hi"), "$input: the draft stays")
        }
    }

    @Test
    fun anUnknownKeyboardFollowsTheLayout() = runComposeUiTest {
        var sends = 0
        val h = harness {
            CompositionLocalProvider(LocalStapelKeySource provides StapelKeySource { null }) {
                ChatComposer("hi", {}, { sends++ })
            }
        }
        h.input = StapelInput.Touch
        waitForIdle()
        press { pressKey(Key.Enter) }
        assertEquals(0, sends, "a coarse pointer without a known keyboard: Enter is a new line")
        h.input = StapelInput.Pointer
        waitForIdle()
        press { pressKey(Key.Enter) }
        assertEquals(1, sends, "a fine pointer without a known keyboard: Enter sends")
    }
}
