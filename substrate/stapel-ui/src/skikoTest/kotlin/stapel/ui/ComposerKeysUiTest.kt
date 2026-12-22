package stapel.ui

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import stapel.ui.skin.FoundationSkin
import kotlin.test.Test
import kotlin.test.assertEquals

// The keymap on a real value-based field: the composition the field holds is read when the key arrives.
@OptIn(ExperimentalTestApi::class)
class ComposerKeysUiTest {
    private var value by mutableStateOf(TextFieldValue())
    private var sends = 0

    private fun ComposeUiTest.field(initial: TextFieldValue, hardware: Boolean? = true) {
        value = initial
        setContent {
            StapelTheme(skin = FoundationSkin) {
                CompositionLocalProvider(LocalStapelKeySource provides StapelKeySource { hardware }) {
                    BasicTextField(
                        value = value,
                        onValueChange = { value = it },
                        modifier = Modifier.composerKeys({ value }, { value = it }, value.text.isNotBlank(), { sends++ }).testTag(FIELD),
                    )
                }
            }
        }
        onNodeWithTag(FIELD).performClick()
        value = initial
        waitForIdle()
    }

    @Test
    fun enterDuringACompositionNeverSends() = runComposeUiTest {
        field(TextFieldValue("ka", TextRange(2), composition = TextRange(0, 2)))
        assertEquals(TextRange(0, 2), value.composition, "the field is composing when Enter arrives")
        onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(0, sends)
    }

    @Test
    fun enterWithoutACompositionSends() = runComposeUiTest {
        field(TextFieldValue("ka", TextRange(2)))
        onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(1, sends)
        assertEquals("ka", value.text)
    }

    private companion object {
        const val FIELD = "field"
    }
}
