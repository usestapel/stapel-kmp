package stapel.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val LocalProbe = staticCompositionLocalOf { "outside" }

/** Window-level overlays: drawn above the whole host, back first, gone with their owner, in place without a host. */
@OptIn(ExperimentalTestApi::class)
class OverlayTest {
    private var input: DirectNavigationEventInput? = null

    private fun ComposeUiTest.window(withHost: Boolean, content: @Composable () -> Unit) {
        setStapelContent {
            val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
            if (input == null) input = DirectNavigationEventInput().also { dispatcher.addInput(it) }
            Box(Modifier.size(800.dp, 600.dp).testTag("window")) {
                if (withHost) StapelOverlayHost(Modifier.fillMaxSize()) { content() } else content()
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.back() {
        runOnIdle {
            input!!.backStarted(NavigationEvent())
            input!!.backCompleted()
        }
        waitForIdle()
    }

    /** Two "panes"; the right one owns an overlay while [open]. */
    @Composable
    private fun Panes(open: Boolean, onOverlayBack: () -> Unit, onScreenBack: () -> Unit) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.size(300.dp, 600.dp).testTag("list"))
            Box(Modifier.size(500.dp, 600.dp).testTag("detail")) {
                val state = rememberNavigationEventState(NavigationEventInfo.None)
                NavigationBackHandler(state = state, isBackEnabled = true, onBackCompleted = onScreenBack)
                CompositionLocalProvider(LocalProbe provides "screen") {
                    if (open) {
                        StapelOverlay(onBack = onOverlayBack) {
                            Box(Modifier.fillMaxSize().testTag("overlay")) { Box(Modifier.testTag("probe-${LocalProbe.current}")) }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun underAHostTheOverlayCoversTheWholeWindowWithTheCallersLocals() = runComposeUiTest {
        window(withHost = true) { Panes(open = true, onOverlayBack = {}, onScreenBack = {}) }
        val overlay = onNodeWithTag("overlay").getUnclippedBoundsInRoot()
        val list = onNodeWithTag("list").getUnclippedBoundsInRoot()
        assertEquals(0.dp, overlay.left, "covers the list pane too")
        assertEquals(800.dp, overlay.right)
        assertTrue(overlay.left <= list.left && overlay.right >= list.right)
        onNodeWithTag("probe-screen").assertExists("the overlay sees the composition locals of the screen that opened it")
    }

    @Test
    fun withoutAHostItIsDrawnInPlaceNeverNothing() = runComposeUiTest {
        window(withHost = false) { Panes(open = true, onOverlayBack = {}, onScreenBack = {}) }
        val overlay = onNodeWithTag("overlay").getUnclippedBoundsInRoot()
        assertEquals(300.dp, overlay.left, "in place: the detail pane only")
        assertEquals(800.dp, overlay.right)
    }

    @Test
    fun platformBackReachesTheOverlayBeforeTheScreen() = runComposeUiTest {
        var overlayBacks = 0
        var screenBacks = 0
        var open by mutableStateOf(true)
        window(withHost = true) { Panes(open, { overlayBacks++; open = false }, { screenBacks++ }) }
        back()
        assertEquals(1, overlayBacks, "the overlay takes the first back")
        assertEquals(0, screenBacks, "the screen's own handler, registered later, does not see it")
        assertTrue(onAllNodesWithTag("overlay").fetchSemanticsNodes().isEmpty())
        back()
        assertEquals(1, screenBacks, "with the overlay gone back reaches the screen")
    }

    @Test
    fun withoutAHostBackStillClosesTheOverlayFirst() = runComposeUiTest {
        var overlayBacks = 0
        var screenBacks = 0
        window(withHost = false) { Panes(true, { overlayBacks++ }, { screenBacks++ }) }
        back()
        assertEquals(1 to 0, overlayBacks to screenBacks)
    }

    @Test
    fun theOverlayLeavesWithItsOwner() = runComposeUiTest {
        val state = StapelOverlayHostState()
        var owner by mutableStateOf(true)
        setStapelContent {
            StapelOverlayHost(Modifier.size(400.dp), state) {
                if (owner) StapelOverlay(onBack = null) { Box(Modifier.fillMaxSize().testTag("overlay")) }
            }
        }
        waitForIdle()
        assertTrue(state.active)
        onNodeWithTag("overlay").assertExists()
        owner = false
        waitForIdle()
        assertFalse(state.active, "removed when the owning screen leaves the composition")
        assertTrue(onAllNodesWithTag("overlay").fetchSemanticsNodes().isEmpty())
    }
}
