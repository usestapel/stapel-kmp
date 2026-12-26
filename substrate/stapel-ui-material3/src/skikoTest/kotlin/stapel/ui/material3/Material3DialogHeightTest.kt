package stapel.ui.material3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import stapel.runtime.Untracked
import stapel.tokens.ThemeMode
import stapel.ui.skin.ButtonSpec
import stapel.ui.StapelDialog
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class Material3DialogHeightTest {
    private fun onAShortScreen(scrollContent: Boolean, content: @androidx.compose.runtime.Composable () -> Unit, check: ComposeUiTest.() -> Unit) =
        runSkikoComposeUiTest(size = Size(375f, 667f), density = Density(1f)) {
            setContent {
                StapelMaterialTheme(mode = ThemeMode.Light, skin = Material3Skin) {
                    StapelDialog(
                        {}, title = "Pick one", scrollContent = scrollContent,
                        actions = listOf(
                            ButtonSpec("Cancel", {}, testTag = "cancel", event = Untracked("test")),
                            ButtonSpec("Save", {}, testTag = "save", event = Untracked("test")),
                        ),
                        content = content,
                    )
                }
            }
            check()
        }

    private fun ComposeUiTest.actionsAreOnScreen() {
        for (tag in listOf("cancel", "save")) {
            onNodeWithTag(tag).assertIsDisplayed()
            val bounds = onNodeWithTag(tag).getBoundsInRoot()
            assertTrue(bounds.bottom - bounds.top >= 32.dp, "$tag is squeezed to ${bounds.bottom - bounds.top}")
        }
    }

    @Test
    fun aLazyListOfTheContentsOwnNeedsNoBoundAndLeavesTheActions() = onAShortScreen(
        scrollContent = false,
        content = { LazyColumn { items(200) { Box(Modifier.fillMaxWidth().height(48.dp)) } } },
    ) { actionsAreOnScreen() }

    @Test
    fun plainContentTallerThanTheScreenNeverSqueezesTheActionsOut() = onAShortScreen(
        scrollContent = false,
        content = { repeat(40) { Box(Modifier.fillMaxWidth().height(48.dp)) } },
    ) { actionsAreOnScreen() }

    @Test
    fun scrollContentReachesWhatDoesNotFit() = onAShortScreen(
        scrollContent = true,
        content = {
            repeat(9) { Box(Modifier.fillMaxWidth().height(64.dp)) }
            Box(Modifier.fillMaxWidth().height(56.dp).testTag("field"))
        },
    ) {
        actionsAreOnScreen()
        onNodeWithTag("field").assertIsNotDisplayed()
        onNodeWithTag("field").performScrollTo().assertIsDisplayed()
        actionsAreOnScreen()
    }
}
