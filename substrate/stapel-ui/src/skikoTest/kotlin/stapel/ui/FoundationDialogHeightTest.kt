package stapel.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.runtime.Untracked
import stapel.tokens.ThemeMode
import stapel.ui.StapelDialog
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.skin.ButtonSpec
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class FoundationDialogHeightTest {
    @Test
    fun contentTallerThanTheWindowNeverSqueezesTheActionsOut() = runComposeUiTest {
        setContent {
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light) {
                StapelDialog(
                    {}, title = "Pick one",
                    actions = listOf(
                        ButtonSpec("Cancel", {}, testTag = "cancel", event = Untracked("test")),
                        ButtonSpec("Save", {}, testTag = "save", event = Untracked("test")),
                    ),
                ) { repeat(40) { Box(Modifier.fillMaxWidth().height(48.dp)) } }
            }
        }
        for (tag in listOf("cancel", "save")) {
            onNodeWithTag(tag).assertIsDisplayed()
            val bounds = onNodeWithTag(tag).getBoundsInRoot()
            assertTrue(bounds.bottom - bounds.top >= 32.dp, "$tag is squeezed to ${bounds.bottom - bounds.top}")
        }
    }
}
