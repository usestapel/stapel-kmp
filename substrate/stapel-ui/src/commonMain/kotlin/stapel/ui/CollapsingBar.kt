package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min

/** What a page's top bar does while its content scrolls. */
public enum class TopBarBehavior {
    /** The bar stays. */
    Pinned,

    /** The content pushes the bar off the screen and brings it back ([CollapsingBarState]). */
    HideOnScroll,
}

/**
 * A top bar that the content pushes off the screen.
 *
 * - **The bar moves with the content, pixel for pixel**: every delta the content actually scrolled —
 *   drag, fling and wheel alike, from the first pixel — moves the bar by the same amount, between shown
 *   and fully hidden.
 * - **Hiding is always 1:1.** Revealing is 1:1 while the bar is partly visible or the content is near
 *   its top. Once the bar is fully hidden, a slow scroll back has to cover [REVEAL_CREDIT] before the bar
 *   returns (reading back up a long list does not wobble it); one step faster than [FAST_STEP] (a real
 *   swipe) brings it back at once.
 * - **Snap** when the scroll goes idle: more than half visible finishes showing, otherwise hiding, at a
 *   constant 1 dp per 6 ms, by scrolling the content so the two never come apart; a touch cancels it.
 *
 * `StapelPage(topBarBehavior = HideOnScroll)` owns one and provides it as [LocalStapelCollapsingBar];
 * a scrolling container joins with [stapelCollapsingBar].
 */
@Stable
public class CollapsingBarState internal constructor(
    private val creditPx: Float,
    private val fastStepPx: Float,
    private val snapSpeedPxPerMs: Float,
    private val scope: CoroutineScope,
) {
    private var height by mutableFloatStateOf(0f)

    /** The bar's height, px: the distance it travels and the inset the content keeps at its top. */
    public var heightPx: Float
        get() = height
        internal set(value) {
            // A bar that grows or shrinks while hidden stays hidden.
            offsetPx = if (height > 0f && offsetPx >= height) value else min(offsetPx, value)
            height = value
        }

    /** How far the bar is pushed up, px (0 shown, [heightPx] hidden): translate the bar by `-offsetPx`. */
    public var offsetPx: Float by mutableFloatStateOf(0f)
        private set

    /** Opacity for the bar's content: gone by 70 % of the travel, while the bar itself keeps sliding. */
    public val contentAlpha: Float
        get() = if (heightPx <= 0f) 1f else 1f - (offsetPx / heightPx / CONTENT_FADE_END).coerceIn(0f, 1f)

    private var credit = creditPx
    private var snapJob: Job? = null
    private var idleJob: Job? = null
    private var snapping = false
    private var fingerDown = false
    private var nearTop: () -> Boolean = { true }
    private var scrollBy: suspend (Float) -> Float = { 0f }

    internal fun bind(nearTop: () -> Boolean, scrollBy: suspend (Float) -> Float) {
        this.nearTop = nearTop
        this.scrollBy = scrollBy
    }

    internal fun unbind() {
        nearTop = { true }
        scrollBy = { 0f }
    }

    /** A delta the content scrolled, Compose sign: negative = content moving up (hiding). */
    internal fun onScroll(consumedY: Float) {
        if (consumedY == 0f || heightPx <= 0f) return
        var dy = -consumedY
        if (dy > 0f) {
            credit = creditPx
        } else {
            if (-dy > fastStepPx) credit = 0f
            if (!nearTop() && credit != 0f) {
                if (offsetPx >= heightPx) {
                    if (-dy > credit) {
                        dy += credit
                        credit = 0f
                    } else {
                        credit += dy
                        dy = 0f
                    }
                } else {
                    credit = 0f
                }
            }
        }
        offsetPx = (offsetPx + dy).coerceIn(0f, heightPx)
    }

    internal fun onFingerDown() {
        fingerDown = true
        idleJob?.cancel()
        if (snapping) {
            snapJob?.cancel()
            snapping = false
        }
    }

    internal fun onFingerUp() {
        fingerDown = false
        settleWhenIdle()
    }

    // A wheel has no fling to end on: settle once nothing has scrolled for a moment and no finger is down.
    private fun settleWhenIdle() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_MS)
            if (!fingerDown) settle()
        }
    }

    internal fun settle() {
        if (snapping || heightPx <= 0f) return
        snapJob?.cancel()
        val hide = heightPx - offsetPx <= heightPx / 2f
        // Read each step: the bar's height can change while it moves (a row joins or leaves it).
        fun target() = if (hide) heightPx else 0f
        if (offsetPx == target()) {
            credit = creditPx
            return
        }
        snapJob = scope.launch {
            snapping = true
            try {
                var last = withFrameNanos { it }
                while (offsetPx != target()) {
                    val now = withFrameNanos { it }
                    val target = target()
                    val step = min((now - last) / NANOS_PER_MS * snapSpeedPxPerMs, abs(target - offsetPx))
                    last = now
                    if (step > 0f) {
                        val signed = if (target > offsetPx) step else -step
                        val expected = offsetPx + signed
                        // Where the content cannot move (an edge), the bar moves alone.
                        scrollBy(signed)
                        offsetPx = expected.coerceIn(0f, heightPx)
                    }
                }
                credit = creditPx
            } finally {
                snapping = false
            }
        }
    }

    /** Brings the bar all the way out without touching the content (a programmatic "go to the top"). */
    public fun reveal() {
        snapJob?.cancel()
        idleJob?.cancel()
        snapping = false
        credit = creditPx
        if (offsetPx == 0f) return
        snapJob = scope.launch {
            var last = withFrameNanos { it }
            while (offsetPx > 0f) {
                val now = withFrameNanos { it }
                offsetPx = (offsetPx - (now - last) / NANOS_PER_MS * snapSpeedPxPerMs).coerceAtLeast(0f)
                last = now
            }
        }
    }

    // The bar follows what the content actually scrolled, never the raw finger delta: an outer
    // pull-to-refresh eats the finger's travel while its gap closes. Nothing is consumed here.
    internal val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            onScroll(consumed.y)
            if (consumed.y != 0f && !snapping && !fingerDown) settleWhenIdle()
            return Offset.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            idleJob?.cancel()
            settle()
            return Velocity.Zero
        }
    }

    /** The constants of the behaviour. */
    public companion object {
        /** Slow upward travel a fully hidden bar absorbs before it starts to return. */
        public val REVEAL_CREDIT: Dp = 1900.dp

        /** One scroll step larger than this is a swipe: the bar returns at once. */
        public val FAST_STEP: Dp = 19.dp
    }
}

/** A [CollapsingBarState] for a bar whose height the owner reports (`StapelPage` does). */
@Composable
public fun rememberCollapsingBarState(): CollapsingBarState {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    return remember(density, scope) {
        with(density) {
            CollapsingBarState(CollapsingBarState.REVEAL_CREDIT.toPx(), CollapsingBarState.FAST_STEP.toPx(), 1.dp.toPx() / SNAP_MS_PER_DP, scope)
        }
    }
}

/** Where a hiding page bar takes one more row from its content (the pointer refresh control), the last one shown; null = no such page. */
internal val LocalPageBarRow: ProvidableCompositionLocal<SnapshotStateList<@Composable () -> Unit>?> = staticCompositionLocalOf { null }

/** The hiding bar of the page this content is in, or null when the page's bar is pinned. */
public val LocalStapelCollapsingBar: ProvidableCompositionLocal<CollapsingBarState?> = staticCompositionLocalOf { null }

/** The room a hiding page bar covers at the top of the content: a container that scrolls itself pads its content by it. */
@Composable
public fun stapelPageBarInset(): Dp {
    val bar = LocalStapelCollapsingBar.current ?: return 0.dp
    return with(LocalDensity.current) { bar.heightPx.toDp() }
}

/**
 * Joins a scrolling container to the page's hiding bar (a no-op under a pinned bar): put it on the
 * container itself. [nearTop] says the content is within its first screen or so (the bar then returns
 * 1:1); [scrollBy] scrolls the content by px and returns what it moved (the snap drives it).
 */
@Composable
public fun Modifier.stapelCollapsingBar(nearTop: () -> Boolean, scrollBy: suspend (Float) -> Float): Modifier {
    val bar = LocalStapelCollapsingBar.current ?: return this
    val nearTopNow by rememberUpdatedState(nearTop)
    val scrollByNow by rememberUpdatedState(scrollBy)
    DisposableEffect(bar) {
        bar.bind({ nearTopNow() }, { scrollByNow(it) })
        onDispose { bar.unbind() }
    }
    return trackFinger(bar, bar::onFingerDown, bar::onFingerUp).nestedScroll(bar.nestedScrollConnection)
}

private const val CONTENT_FADE_END = 0.7f
private const val SNAP_MS_PER_DP = 6f
private const val IDLE_MS = 120L
private const val NANOS_PER_MS = 1_000_000f
