package stapel.ui.interaction

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import stapel.runtime.InteractionKind
import stapel.runtime.Tracking
import stapel.runtime.track
import stapel.ui.LocalStapelAnalytics
import stapel.ui.stapelTag
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** How long a container must be still before its depth is sampled. */
internal val SCROLL_SETTLE: Duration = 150.milliseconds

/** Depth buckets of a measured extent, in percent of the scrollable range. */
internal val EXTENT_BUCKETS: List<Int> = listOf(25, 50, 75, 100)

/** Depth buckets of a lazy container: the index of the first visible item. */
internal val ITEM_BUCKETS: List<Int> = listOf(10, 25, 50, 100, 250)

/** Records per container per appearance, at most. */
internal const val SCROLL_RECORDS_PER_APPEARANCE: Int = 5

/**
 * Samples how deep the person scrolled [state] and records [event] with `kind` `scroll`: when the position
 * has been still for 150 ms **and** a deeper bucket was reached since this modifier appeared (the deepest
 * reached while moving counts, even if the container settled higher) — 25 / 50 / 75 / 100 % of a
 * [ScrollState]'s range; first-visible-item 10 / 25 / 50 / 100 / 250 or the end for a lazy list or grid.
 * Props: `depth` (the bucket: `25`… of an extent, `10`… items) and `reached_end`. At most five records per
 * appearance; never per delta. The rules are the web's (`sampling-vectors.json`, `scroll`). The
 * container's own scroll modifier stays the caller's (`verticalScroll`, a lazy list); this only observes
 * and tags.
 *
 * @param event what a deeper scroll records and who the container is.
 * @param state the container's state ([ScrollState], [LazyListState], [LazyGridState],
 *   [LazyStaggeredGridState]; any other state reports only `reached_end`).
 */
@Composable
public fun Modifier.interactionScroll(event: Tracking, state: ScrollableState): Modifier {
    val analytics = LocalStapelAnalytics.current
    val what by rememberUpdatedState(event)
    LaunchedEffect(state, analytics) {
        val sampler = ScrollSampler()
        var appeared = false
        snapshotFlow { scrollDepthOf(state) }.collectLatest { depth ->
            if (!appeared) {
                appeared = true
                sampler.appear(depth)
                return@collectLatest
            }
            sampler.observe(depth)
            snapshotFlow { state.isScrollInProgress }.first { !it }
            delay(SCROLL_SETTLE)
            sampler.settle()?.let { props -> analytics.track(what, props, InteractionKind.Scroll) }
        }
    }
    return stapelTag(event.id)
}

/** Where a container stands: the deepest bucket its position reaches, and whether it is at the end. */
internal data class ScrollDepth(
    /** The bucket reached (0: none yet). */
    val bucket: Int,
    /** Nothing more to scroll forward. */
    val reachedEnd: Boolean,
)

/** The depth of [state] now. */
internal fun scrollDepthOf(state: ScrollableState): ScrollDepth = when (state) {
    is ScrollState -> extentBucket(state.value, state.maxValue).let { ScrollDepth(it, reachedEnd = it == 100) }
    is LazyListState -> ScrollDepth(itemBucket(state.firstVisibleItemIndex), reachedEnd = !state.canScrollForward && state.canScrollBackward)
    is LazyGridState -> ScrollDepth(itemBucket(state.firstVisibleItemIndex), reachedEnd = !state.canScrollForward && state.canScrollBackward)
    is LazyStaggeredGridState -> ScrollDepth(itemBucket(state.firstVisibleItemIndex), reachedEnd = !state.canScrollForward && state.canScrollBackward)
    else -> ScrollDepth(0, reachedEnd = !state.canScrollForward && state.canScrollBackward)
}

/** The deepest of [EXTENT_BUCKETS] that [value] of [max] reaches; 0 when none or nothing scrolls. */
internal fun extentBucket(value: Int, max: Int): Int {
    if (max <= 0) return 0
    return EXTENT_BUCKETS.lastOrNull { value.toLong() * 100 >= it.toLong() * max } ?: 0
}

/** The deepest of [ITEM_BUCKETS] that the first visible [index] reaches; 0 when none. */
internal fun itemBucket(index: Int): Int = ITEM_BUCKETS.lastOrNull { index >= it } ?: 0

/**
 * Decides which settled depths are recorded (the web's `createScrollSampler`): [appear] sets where the
 * container appeared; [observe] keeps the deepest bucket (and the end) reached while moving; [settle]
 * records it when it is deeper than the last record, at most [limit] times.
 */
internal class ScrollSampler(private val limit: Int = SCROLL_RECORDS_PER_APPEARANCE) {
    private var reached = 0
    private var reachedEnd = false
    private var pending = 0
    private var pendingEnd = false
    private var recorded = 0

    /** The position the container appeared at: not a scroll, never recorded. */
    fun appear(depth: ScrollDepth) {
        reached = depth.bucket
        pending = depth.bucket
        reachedEnd = depth.reachedEnd
        pendingEnd = depth.reachedEnd
    }

    /** A position while (or after) moving. */
    fun observe(depth: ScrollDepth) {
        pending = maxOf(pending, depth.bucket)
        pendingEnd = pendingEnd || depth.reachedEnd
    }

    /** The props to record now that the position settled, or null when nothing deeper was reached. */
    fun settle(): Map<String, String>? {
        if (recorded >= limit || (pending <= reached && (!pendingEnd || reachedEnd))) return null
        reached = pending
        reachedEnd = pendingEnd
        recorded++
        return mapOf("depth" to "$reached", "reached_end" to "$reachedEnd")
    }
}
