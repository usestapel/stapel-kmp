@file:Suppress("DEPRECATION") // unmarked Untracked/FlowStep and event-less text fields stay until this code declares marks (UI canon adoption)

package stapel.ui

import androidx.compose.foundation.layout.Box
import stapel.runtime.Untracked
import stapel.runtime.Tracking
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.skin.FoundationSkin
import stapel.ui.skin.PullToRefreshSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ScrollGesturesTest {
    private fun ComposeUiTest.themed(content: @androidx.compose.runtime.Composable () -> Unit) {
        setStapelContent {
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = true) {
                Box(Modifier.size(390.dp, 800.dp)) { content() }
            }
        }
    }

    private fun ComposeUiTest.pullable(refreshing: () -> Boolean, onRefresh: () -> Unit) = themed {
        FoundationSkin.PullToRefresh(PullToRefreshSpec(refreshing(), onRefresh, "Refresh", testTag = "ptr", event = TestEvent), Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().height(600.dp).verticalScroll(rememberScrollState()).testTag("body")) { StapelText("Row") }
        }
    }

    private fun ComposeUiTest.bodyTop() = onNodeWithTag("body").fetchSemanticsNode().positionInRoot.y

    private fun ComposeUiTest.progressNodes() =
        onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun theRefreshStartsUnderTheFingerAtTheThreshold() = runComposeUiTest {
        var refreshed = 0
        pullable({ false }) { refreshed++ }
        onNodeWithTag("body").performTouchInput {
            down(Offset(centerX, 10f))
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1f))
            moveBy(Offset(0f, 60f))
        }
        waitForIdle()
        assertEquals(0, refreshed, "below the 72 dp threshold nothing starts")
        onNodeWithTag("body").performTouchInput { moveBy(Offset(0f, 20f)) }
        waitForIdle()
        assertEquals(1, refreshed, "crossing the threshold starts the refresh while the finger is still down")
        onNodeWithTag("body").performTouchInput { moveBy(Offset(0f, 40f)) }
        waitForIdle()
        assertEquals(1, refreshed, "pulling further does not start another")
        onNodeWithTag("body").performTouchInput { up() }
    }

    @Test
    fun theContentFollowsTheFingerThenParksInTheSlotWhileTheLoadRuns() = runComposeUiTest {
        var loading by mutableStateOf(false)
        pullable({ loading }) { loading = true }
        onNodeWithTag("body").performTouchInput {
            down(Offset(centerX, 10f))
            moveBy(Offset(0f, viewConfiguration.touchSlop))
            moveBy(Offset(0f, 90f))
        }
        waitForIdle()
        assertEquals(90f, bodyTop(), 0.5f, "1:1 below the friction cutoff")
        onNodeWithTag("body").performTouchInput { moveBy(Offset(0f, 200f)) }
        waitForIdle()
        val stretched = bodyTop()
        assertEquals(kotlin.math.sqrt(100.8f * (100.8f + 189.2f)), stretched, 0.5f, "past 1.4 × 72 dp the gap is the square root of the travel")
        onNodeWithTag("body").performTouchInput { up() }
        mainClock.advanceTimeBy(600)
        assertEquals(72f, bodyTop(), 0.5f, "released past the threshold: parked in the 72 dp slot")
        assertEquals(1, progressNodes(), "a named progress node while the refresh runs")
        loading = false
        mainClock.advanceTimeBy(900)
        waitForIdle()
        assertEquals(0f, bodyTop(), 0.5f, "the load ended: the gap is closed")
    }

    @Test
    fun aSpinnerWithNoLoadBehindItCloses() = runComposeUiTest {
        pullable({ false }) {}
        onNodeWithTag("body").performTouchInput {
            down(Offset(centerX, 10f))
            moveBy(Offset(0f, viewConfiguration.touchSlop))
            moveBy(Offset(0f, 120f))
            up()
        }
        mainClock.advanceTimeBy(3000)
        waitForIdle()
        assertEquals(0f, bodyTop(), 0.5f)
        assertEquals(0, progressNodes())
    }

    @Test
    fun aRefreshStartedElsewhereStaysQuietButNamed() = runComposeUiTest {
        pullable({ true }) {}
        waitForIdle()
        assertEquals(0f, bodyTop(), 0.5f, "no gap for a refresh the user did not pull")
        assertEquals(1, progressNodes())
    }

    private fun bar(nearTop: Boolean = false, height: Float = 100f): CollapsingBarState =
        CollapsingBarState(creditPx = 500f, fastStepPx = 50f, snapSpeedPxPerMs = 1f, scope = kotlinx.coroutines.MainScope()).also {
            it.heightPx = height
            it.bind({ nearTop }, { 0f })
        }

    @Test
    fun theBarHidesOneToOneAndFadesItsContentEarly() {
        val b = bar()
        b.onScroll(-30f)
        assertEquals(30f, b.offsetPx)
        b.onScroll(-40f)
        assertEquals(70f, b.offsetPx)
        assertEquals(0f, b.contentAlpha, "the content is gone by 70 % of the travel")
        b.onScroll(-500f)
        assertEquals(100f, b.offsetPx, "clamped at fully hidden")
    }

    @Test
    fun aHiddenBarAbsorbsSlowScrollBackButReturnsOnASwipe() {
        val b = bar()
        b.onScroll(-100f)
        repeat(10) { b.onScroll(40f) }
        assertEquals(100f, b.offsetPx, "400 px of slow travel is inside the 500 px credit")
        repeat(3) { b.onScroll(40f) }
        assertEquals(80f, b.offsetPx, "the credit is spent: the rest reveals 1:1")
        b.onScroll(-100f)
        assertEquals(100f, b.offsetPx)
        b.onScroll(60f)
        assertEquals(40f, b.offsetPx, "a step faster than the swipe threshold reveals at once")
    }

    @Test
    fun nearTheTopTheBarReturnsOneToOne() {
        val b = bar(nearTop = true)
        b.onScroll(-100f)
        b.onScroll(25f)
        assertEquals(75f, b.offsetPx)
    }

    @Test
    fun aPageBarIsPushedOffByItsContentAndSnapsBack() = runComposeUiTest {
        themed {
            StapelPage(title = "Feed", topBarBehavior = TopBarBehavior.HideOnScroll, insets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0)) {
                repeat(60) { StapelText("Row $it", Modifier.testTag("row$it")) }
            }
        }
        waitForIdle()
        val barHeight = onNodeWithTag(STAPEL_PAGE_TOP_BAR_TAG).getUnclippedBoundsInRoot().bottom
        assertEquals(barHeight, onNodeWithTag("row0").getUnclippedBoundsInRoot().top, "the content starts under the bar")
        onNodeWithTag(STAPEL_PAGE_CONTENT_TAG).performTouchInput {
            down(Offset(centerX, 500f))
            moveBy(Offset(0f, -viewConfiguration.touchSlop))
            moveBy(Offset(0f, -20f))
        }
        waitForIdle()
        assertEquals(-20f, onNodeWithTag(STAPEL_PAGE_TOP_BAR_TAG).fetchSemanticsNode().positionInRoot.y, 0.5f, "pushed 1:1 while dragging")
        onNodeWithTag(STAPEL_PAGE_CONTENT_TAG).performTouchInput {
            repeat(5) { moveBy(Offset.Zero, delayMillis = 100) }
            up()
        }
        mainClock.advanceTimeBy(1500)
        waitForIdle()
        assertEquals(0f, onNodeWithTag(STAPEL_PAGE_TOP_BAR_TAG).fetchSemanticsNode().positionInRoot.y, 0.5f, "less than half hidden: snaps back out")
        onNodeWithTag(STAPEL_PAGE_CONTENT_TAG).performTouchInput {
            down(Offset(centerX, 500f))
            moveBy(Offset(0f, -viewConfiguration.touchSlop))
            moveBy(Offset(0f, -300f))
            up()
        }
        mainClock.advanceTimeBy(1500)
        waitForIdle()
        assertTrue(onNodeWithTag(STAPEL_PAGE_TOP_BAR_TAG).getUnclippedBoundsInRoot().bottom <= 0.dp, "scrolled away with the content")
    }

    @Test
    fun aHidingPageBarFadesItsContentThroughTheSpec() = runComposeUiTest {
        var seen = 1f
        val recording = object : stapel.ui.skin.StapelSkin by FoundationSkin {
            @androidx.compose.runtime.Composable
            override fun TopBar(spec: stapel.ui.skin.TopBarSpec, modifier: Modifier) {
                seen = spec.contentAlpha
                FoundationSkin.TopBar(spec, modifier)
            }
        }
        setStapelContent {
            StapelTheme(skin = recording, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = true) {
                Box(Modifier.size(390.dp, 800.dp)) {
                    StapelPage(title = "Feed", topBarBehavior = TopBarBehavior.HideOnScroll, insets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0)) {
                        repeat(60) { StapelText("Row $it", Modifier.testTag("row$it")) }
                    }
                }
            }
        }
        waitForIdle()
        assertEquals(1f, seen, "a shown bar draws its content opaque")
        val height = onNodeWithTag(STAPEL_PAGE_TOP_BAR_TAG).fetchSemanticsNode().size.height.toFloat()
        val push = height * 0.35f
        onNodeWithTag(STAPEL_PAGE_CONTENT_TAG).performTouchInput {
            down(Offset(centerX, 500f))
            moveBy(Offset(0f, -viewConfiguration.touchSlop))
            moveBy(Offset(0f, -push))
        }
        waitForIdle()
        assertEquals(0.5f, seen, 0.02f, "35 % of the travel: half faded (gone by 70 %)")
        onNodeWithTag(STAPEL_PAGE_CONTENT_TAG).performTouchInput { moveBy(Offset(0f, -push)) }
        waitForIdle()
        assertEquals(0f, seen, 0.02f, "70 % of the travel: the content is gone while the bar still slides")
    }
}

private val TestEvent: Tracking = Untracked("test")
