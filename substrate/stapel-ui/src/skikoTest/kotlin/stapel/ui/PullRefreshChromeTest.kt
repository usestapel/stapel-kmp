package stapel.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.runtime.Untracked
import stapel.runtime.Tracking
import stapel.ui.skin.FoundationSkin
import stapel.ui.skin.PullToRefreshSpec
import stapel.ui.skin.SkinChrome
import stapel.ui.skin.SkinChromeKey
import stapel.ui.skin.SkinExtensionKey
import stapel.ui.skin.StapelSkin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private object FloatingTopChrome : SkinChrome {
    override val floatingNavigation: Boolean get() = false
    override val floatingTopBar: Boolean get() = true

    @Composable
    override fun Host(content: @Composable (contentArea: Modifier) -> Unit) {
        content(Modifier)
    }
}

private object FloatingTopSkin : StapelSkin by FoundationSkin {
    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> extension(key: SkinExtensionKey<T>): T = if (key == SkinChromeKey) FloatingTopChrome as T else key.default
}

@OptIn(ExperimentalTestApi::class)
class PullRefreshChromeTest {
    @Test
    fun thePointerControlSitsBelowAFloatingBarAndTheContentKeepsNoSecondGap() = runComposeUiTest {
        var refreshing by mutableStateOf(false)
        var created = 0
        setContent {
            StapelTheme(skin = FloatingTopSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Pointer, 0.dp), reduceMotion = true) {
                Box(Modifier.size(390.dp, 800.dp)) {
                    StapelPage(title = "Feed", refresh = PullToRefreshSpec(refreshing, {}, "Refresh feed", event = TestEvent)) {
                        remember { ++created }
                        Box(Modifier.fillMaxWidth().testTag("first")) { StapelText("Row") }
                    }
                }
            }
        }
        waitForIdle()
        val bar = onNodeWithTag(STAPEL_PAGE_TOP_BAR_TAG).getUnclippedBoundsInRoot()
        val control = onNodeWithText("Refresh feed").getUnclippedBoundsInRoot()
        assertTrue(control.top >= bar.bottom - 0.5.dp, "the control ($control) is under the floating bar ($bar)")
        val first = onNodeWithTag("first").getUnclippedBoundsInRoot()
        assertTrue(first.top >= control.bottom - 0.5.dp, "the content ($first) overlaps the control ($control)")
        assertTrue(first.top - control.bottom < bar.bottom - bar.top, "the content kept the bar's room a second time: $first after $control")
        // While the refresh runs the control is gone: the content keeps the bar's room itself again.
        refreshing = true
        waitForIdle()
        assertEquals(bar.bottom.value, onNodeWithTag("first").getUnclippedBoundsInRoot().top.value, 0.5f)
        assertEquals(1, created, "the content lost its state when the control left")
    }
}

private val TestEvent: Tracking = Untracked("test")
