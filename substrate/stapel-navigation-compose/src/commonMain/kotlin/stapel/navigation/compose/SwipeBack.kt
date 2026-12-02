package stapel.navigation.compose

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import stapel.navigation.Presentation
import stapel.navigation.WidthClass
import kotlin.math.abs

/** Horizontal travel, in dp, in the "back" direction that makes a swipe go back. */
internal const val SWIPE_BACK_TRIGGER_DP: Float = 96f

/** The swipe is horizontal only when |dx| exceeds this many times |dy|. */
internal const val SWIPE_BACK_DOMINANCE: Float = 1.5f

internal enum class SwipeVerdict { Continue, Back, Abandon }

/**
 * Recognises a swipe back from the pointer's travel since it went down (pure: no Compose). The
 * back direction is start → end: left to right, right to left in RTL. A movement a child consumed
 * (a horizontal scroller, a swipe-to-reply, a vertical list) abandons the gesture for good: the
 * child wins. Fires at most once per gesture.
 */
internal class SwipeBackTracker(private val triggerPx: Float, private val rtl: Boolean) {
    private var finished = false

    fun onMove(dx: Float, dy: Float, consumedByChild: Boolean): SwipeVerdict {
        if (finished) return SwipeVerdict.Abandon
        if (consumedByChild) {
            finished = true
            return SwipeVerdict.Abandon
        }
        val travel = if (rtl) -dx else dx
        if (travel >= triggerPx && abs(dx) > SWIPE_BACK_DOMINANCE * abs(dy)) {
            finished = true
            return SwipeVerdict.Back
        }
        return SwipeVerdict.Continue
    }
}

/**
 * Whether a swipe may go back now: phone layout only (two panes have the list beside the detail),
 * the host allows it, the screen on top did not opt out, it is a screen or cover (a dialog or sheet
 * handles back itself) and there is a screen below it to return to.
 */
internal fun swipeBackArmed(width: WidthClass, hostEnabled: Boolean, topOptedOut: Boolean, top: Presentation?, canGoBack: Boolean): Boolean =
    width == WidthClass.Phone && hostEnabled && !topOptedOut && canGoBack &&
        (top == Presentation.Screen || top == Presentation.Cover)

/** Entries whose screen opted out of the swipe ([DisableSwipeBack]), by uid, with a use count. */
internal class SwipeBackOptOuts {
    private val counts = mutableStateMapOf<String, Int>()

    fun contains(uid: String): Boolean = (counts[uid] ?: 0) > 0

    fun add(uid: String) {
        counts[uid] = (counts[uid] ?: 0) + 1
    }

    fun remove(uid: String) {
        val n = (counts[uid] ?: 0) - 1
        if (n > 0) counts[uid] = n else counts.remove(uid)
    }
}

internal val LocalSwipeBackOptOuts = staticCompositionLocalOf<SwipeBackOptOuts?> { null }

/**
 * While composed (and [disabled]), the phone swipe back does not start on this screen — for a
 * screen whose whole surface is a horizontal gesture (a canvas, a map, a pager without its own
 * drag consumption). Platform back (Android back, the iOS edge swipe, Esc) is unaffected; use
 * [NavBackInterceptor] to take that over. The host turns the swipe off for every screen with
 * `StapelNavHost(swipeBack = false)`.
 */
@Composable
public fun ScreenScope.DisableSwipeBack(disabled: Boolean = true) {
    val optOuts = LocalSwipeBackOptOuts.current ?: return
    val uid = entry.uid
    DisposableEffect(optOuts, uid, disabled) {
        if (disabled) optOuts.add(uid)
        onDispose { if (disabled) optOuts.remove(uid) }
    }
}

/**
 * Observes horizontal drags on the hosted screens without consuming them and calls [onBack] once
 * per gesture when [SwipeBackTracker] recognises a swipe back while [armed]. Runs in the final pass,
 * after the screens: whatever a child consumed is the child's.
 */
internal fun Modifier.swipeBack(rtl: Boolean, armed: () -> Boolean, onBack: () -> Unit): Modifier =
    pointerInput(rtl) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
            if (!armed()) return@awaitEachGesture
            val tracker = SwipeBackTracker(SWIPE_BACK_TRIGGER_DP.dp.toPx(), rtl)
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                if (event.changes.count { it.pressed } > 1) break
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                val d = change.position - down.position
                when (tracker.onMove(d.x, d.y, change.isConsumed)) {
                    SwipeVerdict.Back -> {
                        onBack()
                        break
                    }
                    SwipeVerdict.Abandon -> break
                    SwipeVerdict.Continue -> Unit
                }
            }
        }
    }
