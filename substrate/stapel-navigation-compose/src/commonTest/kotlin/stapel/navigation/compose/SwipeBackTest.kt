package stapel.navigation.compose

import stapel.navigation.Presentation
import stapel.navigation.WidthClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SwipeBackTest {
    // One px per dp keeps the numbers readable; the host converts SWIPE_BACK_TRIGGER_DP with the density.
    private fun tracker(rtl: Boolean = false) = SwipeBackTracker(SWIPE_BACK_TRIGGER_DP, rtl)

    @Test
    fun theTriggerIs96DpOfTravelInTheBackDirection() {
        assertEquals(96f, SWIPE_BACK_TRIGGER_DP)
        assertEquals(SwipeVerdict.Continue, tracker().onMove(95.9f, 0f, consumedByChild = false))
        assertEquals(SwipeVerdict.Back, tracker().onMove(96f, 0f, consumedByChild = false))
        assertEquals(SwipeVerdict.Continue, tracker().onMove(-200f, 0f, consumedByChild = false), "end -> start is not back in LTR")
    }

    @Test
    fun onlyAClearlyHorizontalMovementCounts() {
        assertEquals(1.5f, SWIPE_BACK_DOMINANCE)
        assertEquals(SwipeVerdict.Continue, tracker().onMove(150f, 100f, consumedByChild = false), "|dx| = 1.5 |dy| is not enough")
        assertEquals(SwipeVerdict.Back, tracker().onMove(150f, 99f, consumedByChild = false))
        assertEquals(SwipeVerdict.Back, tracker().onMove(150f, -99f, consumedByChild = false), "upwards counts the same")
    }

    @Test
    fun rtlMirrorsTheDirection() {
        assertEquals(SwipeVerdict.Continue, tracker(rtl = true).onMove(200f, 0f, consumedByChild = false))
        assertEquals(SwipeVerdict.Back, tracker(rtl = true).onMove(-96f, 0f, consumedByChild = false))
    }

    @Test
    fun aChildThatConsumedTheDragWinsForTheRestOfTheGesture() {
        val t = tracker()
        assertEquals(SwipeVerdict.Continue, t.onMove(10f, 0f, consumedByChild = false))
        assertEquals(SwipeVerdict.Abandon, t.onMove(20f, 0f, consumedByChild = true))
        assertEquals(SwipeVerdict.Abandon, t.onMove(300f, 0f, consumedByChild = false), "no later takeover")
    }

    @Test
    fun aGestureGoesBackAtMostOnce() {
        val t = tracker()
        assertEquals(SwipeVerdict.Back, t.onMove(100f, 0f, consumedByChild = false))
        assertEquals(SwipeVerdict.Abandon, t.onMove(300f, 0f, consumedByChild = false))
    }

    @Test
    fun armedOnAPhoneOnlyOverAScreenWithSomewhereToGo() {
        fun armed(
            width: WidthClass = WidthClass.Phone,
            host: Boolean = true,
            optedOut: Boolean = false,
            top: Presentation? = Presentation.Screen,
            canGoBack: Boolean = true,
        ) = swipeBackArmed(width, host, optedOut, top, canGoBack)
        assertTrue(armed())
        assertTrue(armed(top = Presentation.Cover))
        assertFalse(armed(width = WidthClass.Tablet), "two panes: the list is beside the detail")
        assertFalse(armed(width = WidthClass.Desktop))
        assertFalse(armed(host = false), "off on the host")
        assertFalse(armed(optedOut = true), "the screen opted out")
        assertFalse(armed(top = Presentation.Sheet), "a sheet handles back itself")
        assertFalse(armed(top = Presentation.Dialog))
        assertFalse(armed(canGoBack = false), "the root of a tab")
    }
}
