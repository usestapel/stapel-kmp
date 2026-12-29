package stapel.listings.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ScrollWheel
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import stapel.listings.presentation.ListingState
import stapel.ui.StapelInput
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The photos under a finger, a mouse and a keyboard, on the page and full size. */
@OptIn(ExperimentalTestApi::class)
class GalleryTest {
    private fun ComposeUiTest.gallery(photos: Int = 4, input: StapelInput = StapelInput.Touch, direction: LayoutDirection = LayoutDirection.Ltr): Stage {
        val stage = Stage(this, input = input)
        stage.direction = direction
        val below = ListingSlots(similar = { Box(Modifier.fillMaxWidth().height(900.dp).testTag("below")) })
        stage.show { ListingScreen(ListingState("7", listing(photos), loading = false), {}, below) }
        waitForIdle()
        return stage
    }

    private fun ComposeUiTest.left(index: Int): Float = onNodeWithTag(ListingsTestTags.photo(index), useUnmergedTree = true).getUnclippedBoundsInRoot().left.value

    private fun ComposeUiTest.stripLeft(): Float = onNodeWithTag(ListingsTestTags.GALLERY).getUnclippedBoundsInRoot().left.value

    private fun Stage.at(photo: Int, of: Int = 4) = assertTrue(shows("$photo of $of"), "photo $photo is on screen")

    /** Drags the strip by [share] of its width, slowly enough not to be a flick. */
    private fun ComposeUiTest.drag(share: Float, release: Boolean = true) {
        onNodeWithTag(ListingsTestTags.GALLERY).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(width * share / 10, 0f), delayMillis = 50) }
            if (release) {
                advanceEventTime(200)
                move()
                up()
            }
        }
        waitForIdle()
    }

    @Test
    fun theStripFollowsTheFingerAndSettlesOnTheNearestPhoto() = runComposeUiTest {
        val stage = gallery()
        stage.at(1)
        val rest = left(0)
        drag(-0.4f, release = false)
        val width = onNodeWithTag(ListingsTestTags.GALLERY).getUnclippedBoundsInRoot().let { (it.right - it.left).value }
        val moved = rest - left(0)
        assertTrue(moved > width * 0.3f && moved < width * 0.41f, "moved $moved of $width before the finger is lifted")
        onNodeWithTag(ListingsTestTags.GALLERY).performTouchInput { advanceEventTime(200); move(); up() }
        waitForIdle()
        assertEquals(rest, left(0), 0.5f, "less than half way goes back")
        stage.at(1)
        drag(-0.7f)
        assertEquals(stripLeft(), left(1), 0.5f)
        stage.at(2)
        assertEquals(listOf(mapOf("index" to "1", "count" to "4", "in" to "page")), stage.recorder.tracked.filter { it.first == "listings.photo.turned" }.map { it.second })
    }

    @Test
    fun theCounterFollowsTheStripUnderTheFinger() = runComposeUiTest {
        val stage = gallery()
        drag(-0.7f, release = false)
        stage.at(2)
    }

    @Test
    fun aFlickMovesOnePhotoHoweverHard() = runComposeUiTest {
        val stage = gallery()
        fun flick(from: Float, to: Float) {
            onNodeWithTag(ListingsTestTags.GALLERY).performTouchInput { swipe(Offset(width * from, centerY), Offset(width * to, centerY), durationMillis = 40) }
            waitForIdle()
        }
        flick(0.95f, 0.05f)
        stage.at(2)
        flick(0.6f, 0.4f)
        stage.at(3)
        flick(0.05f, 0.95f)
        stage.at(2)
    }

    @Test
    fun aVerticalGestureScrollsThePageAndLeavesThePhoto() = runComposeUiTest {
        val stage = gallery()
        val before = onNodeWithTag(ListingsTestTags.GALLERY).getUnclippedBoundsInRoot().top
        onNodeWithTag(ListingsTestTags.GALLERY).performTouchInput { swipe(Offset(centerX, bottom - 5), Offset(centerX - width * 0.2f, top - 200f), durationMillis = 300) }
        waitForIdle()
        assertTrue(onNodeWithTag(ListingsTestTags.GALLERY).getUnclippedBoundsInRoot().top < before - 50.dp, "the page scrolled")
        assertEquals(stripLeft(), left(0), 0.5f)
        stage.at(1)
        assertFalse(stage.exists(ListingsTestTags.VIEWER), "a scroll is not a tap")
    }

    @Test
    fun aTapOpensThePhotoFullSizeAndClosingLeavesTheStripOnTheLastOneSeen() = runComposeUiTest {
        val stage = gallery()
        drag(-0.7f)
        stage.tap(ListingsTestTags.GALLERY)
        assertTrue(stage.viewerShows(2), "it opens at the photo on screen")
        val viewer = onNodeWithTag(ListingsTestTags.VIEWER)
        viewer.performTouchInput { swipe(Offset(width * 0.95f, centerY), Offset(width * 0.05f, centerY), durationMillis = 40) }
        waitForIdle()
        assertTrue(stage.viewerShows(3), "the same flick, one photo")
        stage.tap("${ListingsTestTags.VIEWER}.back")
        assertFalse(stage.exists(ListingsTestTags.VIEWER))
        stage.at(3)
        assertEquals(listOf(mapOf("index" to "1")), stage.recorder.tracked.filter { it.first == "listings.photos.opened" }.map { it.second })
    }

    @Test
    fun theArrowKeysTurnThePhotosOnThePage() = runComposeUiTest {
        val stage = gallery()
        onNodeWithTag(ListingsTestTags.GALLERY).requestFocus()
        fun press(key: Key) {
            onNodeWithTag(ListingsTestTags.GALLERY).performKeyInput { pressKey(key) }
            waitForIdle()
        }
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        stage.at(3)
        press(Key.DirectionLeft)
        stage.at(2)
        press(Key.DirectionLeft)
        press(Key.DirectionLeft)
        stage.at(1)
        press(Key.Enter)
        assertTrue(stage.exists(ListingsTestTags.VIEWER))
    }

    @Test
    fun theArrowKeysFollowTheDirectionOfReading() = runComposeUiTest {
        val stage = gallery(direction = LayoutDirection.Rtl)
        onNodeWithTag(ListingsTestTags.GALLERY).requestFocus()
        onNodeWithTag(ListingsTestTags.GALLERY).performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        stage.at(2)
    }

    @Test
    fun theArrowKeysTurnThePhotosFullSizeWithoutAPressFirst() = runComposeUiTest {
        val stage = gallery()
        stage.tap(ListingsTestTags.GALLERY)
        fun press(key: Key) {
            onNode(isFocused()).performKeyInput { pressKey(key) }
            waitForIdle()
        }
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        assertTrue(stage.viewerShows(3))
        press(Key.DirectionLeft)
        assertTrue(stage.viewerShows(2))
        repeat(5) { press(Key.DirectionRight) }
        assertTrue(stage.viewerShows(4), "the last photo is the end")
        stage.tap("${ListingsTestTags.VIEWER}.back")
        stage.at(4)
        val turns = stage.recorder.tracked.filter { it.first == "listings.photo.turned" }
        assertEquals(listOf("1", "2", "1", "2", "3"), turns.map { it.second["index"] })
        assertEquals(setOf("viewer"), turns.map { it.second["in"] }.toSet())
    }

    @Test
    fun aMouseGetsButtonsAndAFingerDoesNot() = runComposeUiTest {
        val stage = gallery(input = StapelInput.Pointer)
        assertFalse(stage.exists(ListingsTestTags.PREVIOUS), "nothing before the first")
        stage.tap(ListingsTestTags.NEXT)
        stage.at(2)
        stage.tap(ListingsTestTags.PREVIOUS)
        stage.at(1)
        repeat(3) { stage.tap(ListingsTestTags.NEXT) }
        stage.at(4)
        assertFalse(stage.exists(ListingsTestTags.NEXT), "nothing after the last")
    }

    @Test
    fun aFingerGetsNoButtonsAndOnePhotoNoCounter() = runComposeUiTest {
        val stage = gallery(photos = 1)
        assertFalse(stage.shows("1 of 1"))
        assertFalse(stage.exists(ListingsTestTags.NEXT))
    }

    @Test
    fun theButtonsTurnThePhotosFullSizeToo() = runComposeUiTest {
        val stage = gallery(input = StapelInput.Pointer)
        stage.tap(ListingsTestTags.GALLERY)
        val inViewer = onAllNodes(hasTestTag(ListingsTestTags.NEXT))
        inViewer[inViewer.fetchSemanticsNodes().size - 1].performClick()
        waitForIdle()
        assertTrue(stage.viewerShows(2))
    }

    @Test
    fun aSidewaysWheelMovesTheStripAndItComesToRestOnAPhoto() = runComposeUiTest {
        // The strip waits in real time for the wheel to stop, so the test waits without blocking the browser's only thread.
        val stage = gallery(input = StapelInput.Pointer)
        onNodeWithTag(ListingsTestTags.GALLERY).performMouseInput {
            moveTo(center)
            // Lines on a desktop, pixels in a browser: more than half a photo either way.
            scroll(200f, ScrollWheel.Horizontal)
        }
        awaitIdle()
        assertFalse(stage.shows("1 of 4"))
        // Back a little, away from where the strip ends by itself.
        onNodeWithTag(ListingsTestTags.GALLERY).performMouseInput { moveTo(center); scroll(-7f, ScrollWheel.Horizontal) }
        awaitIdle()
        // A photo far from the strip is not composed.
        val drawn = (0..3).filter { onAllNodesWithTag(ListingsTestTags.photo(it), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(drawn.any { abs(left(it) - stripLeft()) < 0.5f }, "at rest between two photos")
    }

    @Test
    fun anUprightWheelScrollsThePageAndTurnsOnePhotoARollFullSize() = runComposeUiTest {
        val stage = gallery(input = StapelInput.Pointer)
        onNodeWithTag(ListingsTestTags.GALLERY).performMouseInput { moveTo(center); scroll(1f) }
        awaitIdle()
        stage.at(1)
        stage.tap(ListingsTestTags.GALLERY)
        val viewer = onNodeWithTag(ListingsTestTags.VIEWER)
        viewer.performMouseInput {
            moveTo(center)
            repeat(5) { scroll(1f); advanceEventTime(16) }
        }
        waitForIdle()
        assertTrue(stage.viewerShows(2), "one roll, one photo")
        onNodeWithTag(ListingsTestTags.VIEWER).performMouseInput { moveTo(center); advanceEventTime(1_000); scroll(-1f) }
        waitForIdle()
        assertTrue(stage.viewerShows(1))
    }
}
