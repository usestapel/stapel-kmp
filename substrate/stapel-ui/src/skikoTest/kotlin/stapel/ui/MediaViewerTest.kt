package stapel.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import stapel.image.ImageRequest
import stapel.image.StapelImage
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.skin.FoundationSkin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private object Loaded : StapelImages {
    private val painter = ColorPainter(Color.Red)

    @Composable
    override fun painter(source: String): Painter = painter

    @Composable
    override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(painter)
}

@OptIn(ExperimentalTestApi::class)
class MediaViewerTest {
    private val images = List(3) { StapelImage("cdn", "https://cdn.test/$it.jpg", aspect = 4.0 / 3.0) }

    private class Outcome {
        var dismissed = 0
        val pages = mutableListOf<Int>()
    }

    private fun ComposeUiTest.viewer(rtl: Boolean = false, still: Boolean = true, start: Int = 0): Outcome {
        val outcome = Outcome()
        setStapelContent {
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = still) {
                CompositionLocalProvider(LocalStapelImages provides Loaded, LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Box(Modifier.size(390.dp, 800.dp)) {
                        StapelMediaViewer(
                            images, start, { outcome.dismissed++ },
                            names = listOf("Front", "Side", null),
                            insets = WindowInsets(0, 0, 0, 0),
                            onPageChange = { outcome.pages += it },
                        )
                    }
                }
            }
        }
        waitForIdle()
        return outcome
    }

    private fun ComposeUiTest.imageTop(page: Int = 0): Float =
        onNodeWithTag("$MEDIA_VIEWER_TAG.page.$page.image").getUnclippedBoundsInRoot().top.value

    /** The picture's drawn width: the layer scales about the page centre (x = 195), so twice the centre's distance to the drawn left edge. */
    private fun ComposeUiTest.imageWidth(page: Int = 0): Float =
        2f * (195f - onNodeWithTag("$MEDIA_VIEWER_TAG.page.$page.image").getUnclippedBoundsInRoot().left.value)

    private fun ComposeUiTest.position(): String =
        onNodeWithTag("$MEDIA_VIEWER_TAG.position").fetchSemanticsNode().let { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString { it.text }
        }.also { assertTrue(it.startsWith("\u2066") && it.endsWith("\u2069"), "the default position is isolated left to right") }
            .trim('\u2066', '\u2069')

    private fun ComposeUiTest.dragVertically(dy: Float, millis: Long) {
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput {
            swipe(center, center + Offset(0f, dy), durationMillis = millis)
        }
        waitForIdle()
    }

    @Test
    fun theDismissRuleCountsDistanceEitherWayAndOnlyAFlingInTheDragsDirection() {
        val d = 120f
        val f = 900f
        assertTrue(MediaViewerRules.shouldDismiss(121f, 0f, d, f), "down past 120")
        assertTrue(MediaViewerRules.shouldDismiss(-121f, 0f, d, f), "up past 120")
        assertFalse(MediaViewerRules.shouldDismiss(119f, 899f, d, f), "short and slow springs back")
        assertTrue(MediaViewerRules.shouldDismiss(30f, 900f, d, f), "a fling down")
        assertTrue(MediaViewerRules.shouldDismiss(-30f, -950f, d, f), "a fling up")
        assertFalse(MediaViewerRules.shouldDismiss(30f, -2000f, d, f), "a fling back towards the start springs back")
        assertEquals(1f, MediaViewerRules.backdropAlpha(0f))
        assertEquals(0.15f, MediaViewerRules.backdropAlpha(1f), 1e-6f)
        assertEquals(0.4f, MediaViewerRules.imageAlpha(1f), 1e-6f)
        assertEquals(5f, MediaViewerRules.clampZoom(9f))
        assertEquals(1f, MediaViewerRules.clampZoom(0.3f))
    }

    @Test
    fun aDoubleTapZoomsAtTheTappedPointAndTheNextResets() {
        val size = Size(400f, 800f)
        val (scale, offset) = MediaViewerRules.doubleTap(1f, Offset.Zero, Offset(300f, 200f), size)
        assertEquals(MediaViewerRules.DOUBLE_TAP_ZOOM, scale)
        // The tapped point stays put: c + (t − c)·s + o == t.
        val c = Offset(200f, 400f)
        val mapped = c + (Offset(300f, 200f) - c) * scale + offset
        assertEquals(300f, mapped.x, 0.01f)
        assertEquals(200f, mapped.y, 0.01f)
        assertEquals(1f to Offset.Zero, MediaViewerRules.doubleTap(scale, offset, Offset(10f, 10f), size))
        // A tap at a corner is clamped so the picture never leaves its edges.
        val corner = MediaViewerRules.doubleTap(1f, Offset.Zero, Offset(0f, 0f), size).second
        assertEquals(MediaViewerRules.clampPan(corner, scale, size), corner)
    }

    @Test
    fun swipingSidewaysPagesAndThePositionIsAnnounced() = runComposeUiTest {
        val outcome = viewer()
        assertEquals("1 / 3", position())
        onNodeWithTag(MEDIA_VIEWER_TAG).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "\u20661 / 3\u2069"))
        onNodeWithTag("$MEDIA_VIEWER_TAG.position").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput { swipeLeft() }
        waitForIdle()
        assertEquals("2 / 3", position())
        assertEquals(1, outcome.pages.last())
        onNodeWithTag("$MEDIA_VIEWER_TAG.page.1.image").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Side")))
        assertEquals(0, outcome.dismissed)
    }

    @Test
    fun rightToLeftThePagerMirrors() = runComposeUiTest {
        val outcome = viewer(rtl = true)
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput { swipeLeft() }
        waitForIdle()
        assertEquals("1 / 3", position(), "in RTL a swipe to the left goes back, and there is nothing before the first")
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput { swipeRight() }
        waitForIdle()
        assertEquals("2 / 3", position())
        assertEquals(1, outcome.pages.last())
    }

    @Test
    fun whileZoomedTheFingerPansThePictureAndThePagerDoesNotPage() = runComposeUiTest {
        viewer()
        val base = imageWidth()
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput {
            pinch(center - Offset(20f, 0f), center - Offset(150f, 0f), center + Offset(20f, 0f), center + Offset(150f, 0f))
        }
        waitForIdle()
        val zoomed = imageWidth()
        assertTrue(zoomed > base * 2f, "pinched open: $base → $zoomed")
        assertTrue(zoomed <= base * MediaViewerRules.MAX_ZOOM + 1f, "clamped at 5×")
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput { swipeLeft() }
        waitForIdle()
        assertEquals("1 / 3", position(), "a zoomed picture does not page")
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput { doubleClick() }
        waitForIdle()
        assertEquals(base, imageWidth(), 0.5f, "a double tap resets to 1×")
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput { swipeLeft() }
        waitForIdle()
        assertEquals("2 / 3", position(), "at 1× the pager pages again")
    }

    @Test
    fun aDoubleTapZoomsInAtTheTapAndStopsPaging() = runComposeUiTest {
        viewer()
        val base = imageWidth()
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput { doubleClick(center) }
        waitForIdle()
        assertEquals(base * MediaViewerRules.DOUBLE_TAP_ZOOM, imageWidth(), 1f)
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput { swipeLeft() }
        waitForIdle()
        assertEquals("1 / 3", position())
    }

    @Test
    fun draggingDownOrUpPastTheDistanceDismisses() = runComposeUiTest {
        val outcome = viewer()
        dragVertically(150f, 1500)
        assertEquals(1, outcome.dismissed, "down past 120 dp, slowly")
        dragVertically(-150f, 1500)
        assertEquals(2, outcome.dismissed, "up past 120 dp, slowly")
    }

    @Test
    fun aShortSlowDragSpringsBackAndAFastOneDismisses() = runComposeUiTest {
        val outcome = viewer(still = false)
        val top = imageTop()
        mainClock.autoAdvance = false
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput { swipe(center, center + Offset(0f, 70f), durationMillis = 1500) }
        mainClock.advanceTimeByFrame()
        assertTrue(imageTop() > top + 5f, "released short of the distance: still on its way back")
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(0, outcome.dismissed)
        assertEquals(top, imageTop(), 0.5f, "sprung back")
        dragVertically(-70f, 40)
        assertEquals(1, outcome.dismissed, "a fling up of 70 dp in 40 ms dismisses")
    }

    @Test
    fun underReducedMotionTheSpringBackSnaps() = runComposeUiTest {
        viewer(still = true)
        val top = imageTop()
        mainClock.autoAdvance = false
        onNodeWithTag(MEDIA_VIEWER_TAG).performTouchInput { swipe(center, center + Offset(0f, 70f), durationMillis = 1500) }
        mainClock.advanceTimeByFrame()
        assertEquals(top, imageTop(), 0.5f)
    }

    @Test
    fun theBackButtonAndTheCloseActionDismiss() = runComposeUiTest {
        val outcome = viewer(start = 2)
        assertEquals("3 / 3", position())
        onNodeWithTag("$MEDIA_VIEWER_TAG.back").assertTextEqualsOrDescribed("Close").performClick()
        assertEquals(1, outcome.dismissed)
        val actions = onNodeWithTag(MEDIA_VIEWER_TAG).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Close"), actions.map { it.label })
        actions.single().action()
        assertEquals(2, outcome.dismissed)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertTextEqualsOrDescribed(label: String) =
        assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(label)))
}
