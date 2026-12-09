package stapel.chat.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.channels.Channel
import stapel.chat.presentation.ThreadIntent
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The composer's text is presenter state, which answers a keystroke a little later (an intent reduced in
 * the presenter's scope). Keys typed before the answer arrives keep their order and the cursor stays at
 * the end; a change the presenter makes itself (a send clears the field) still reaches the field.
 */
@OptIn(ExperimentalTestApi::class)
class ComposerInputTest {
    @Test
    fun keysTypedFasterThanThePresenterAnswersKeepTheirOrder() = runComposeUiTest {
        var composer by mutableStateOf("")
        val clear = Channel<Unit>(Channel.CONFLATED)
        harness {
            val intents = remember { Channel<ThreadIntent>(Channel.UNLIMITED) }
            LaunchedEffect(Unit) {
                for (intent in intents) {
                    repeat(2) { withFrameNanos {} } // the answer lands after the field has redrawn
                    if (intent is ThreadIntent.ComposerChanged) composer = intent.text
                }
            }
            LaunchedEffect(Unit) { for (unit in clear) composer = "" }
            ThreadScreen(thread().copy(composer = composer), { intents.trySend(it) }, {})
        }
        waitForIdle()
        mainClock.autoAdvance = false
        val field = onNodeWithTag(ChatTestTags.COMPOSER)
        for (key in listOf("1", "2", "3", "4", "5")) {
            field.performTextInput(key)
            mainClock.advanceTimeByFrame() // a frame passes before the next key, the presenter still behind
        }
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals("12345", composer, "the presenter holds the keys in the order typed")
        assertEquals("12345", fieldText())

        clear.trySend(Unit) // the presenter empties the composer (a send)
        waitForIdle()
        assertEquals("", fieldText(), "a change made by the presenter reaches the field")
    }

    private fun androidx.compose.ui.test.ComposeUiTest.fieldText(): String =
        onNodeWithTag(ChatTestTags.COMPOSER).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
}
