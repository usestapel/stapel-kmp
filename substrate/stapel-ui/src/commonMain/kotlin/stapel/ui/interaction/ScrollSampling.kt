package stapel.ui.interaction

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import stapel.runtime.InteractionKind
import stapel.runtime.Tracking
import stapel.runtime.track
import stapel.ui.LocalStapelAnalytics
import stapel.ui.stapelTag
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.math.abs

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
 * Only the person's scrolling counts: a settle is recorded only when, since the previous settle, the
 * person dragged the container (a pointer moved past the touch slop with a button or finger down, or the
 * state's `DragInteraction.Start`), turned a mouse wheel or trackpad over it (`PointerEventType.Scroll`), or
 * pressed a scrolling key inside it (page up / down, arrows, home / end, space) — the same signals on
 * Android, iOS, desktop and the browser. A move without one (the app's `animateScrollTo` or
 * `scrollToItem`, a chat jumping to its newest message, content shrinking under a fixed offset, a
 * screen reader's scroll action) moves the baseline instead: the depth it reaches is never recorded.
 * Only input along the container's axis counts: a sideways drag over a vertical list (a carousel row in
 * it, a swipe-to-reply), a sideways wheel or a left / right arrow is not a scroll of it, so the next depth
 * change it did not cause is a baseline, not the person's.
 * Keys are seen in the preview pass, before any element inside handles them: a roving-focus list whose
 * focused item takes the arrow and scrolls by code still counts. The cost: an arrow a text field inside the
 * container takes (moving its cursor) also marks the container, so its next depth change counts as the
 * person's — the field bringing its cursor into view, or a later move the app makes before any other
 * settle. The cursor move alone records nothing. (Seeing keys after the handlers instead would lose the
 * roving-focus case: measured, its test fails.)
 * Put the modifier on the container itself (or an ancestor that receives its pointer and key events).
 *
 * @param event what a deeper scroll records and who the container is.
 * @param state the container's state ([ScrollState], [LazyListState], [LazyGridState],
 *   [LazyStaggeredGridState]; any other state reports only `reached_end`).
 * @param orientation the container's axis; null: a lazy state's own (`layoutInfo.orientation`), else
 *   vertical. A `horizontalScroll` container passes [Orientation.Horizontal].
 */
@Composable
public fun Modifier.interactionScroll(event: Tracking, state: ScrollableState, orientation: Orientation? = null): Modifier {
    val analytics = LocalStapelAnalytics.current
    val what by rememberUpdatedState(event)
    val input = remember(state) { UserScrollInput(state) }
    // Read at event time (never in composition: a lazy state's layout info changes on every scroll frame).
    input.orientation = orientation
    LaunchedEffect(state, analytics) {
        interactionSourceOf(state)?.let { source ->
            launch { source.interactions.collect { if (it is DragInteraction.Start) input.moved = true } }
        }
        val sampler = ScrollSampler()
        var appeared = false
        snapshotFlow { scrollDepthOf(state) }.collectLatest { depth ->
            if (!appeared) {
                appeared = true
                sampler.appear(depth)
                return@collectLatest
            }
            if (!input.moved) {
                sampler.rebase(depth)
                return@collectLatest
            }
            sampler.observe(depth)
            snapshotFlow { state.isScrollInProgress }.first { !it }
            delay(SCROLL_SETTLE)
            input.moved = false
            sampler.settle()?.let { props -> analytics.track(what, props, InteractionKind.Scroll) }
        }
    }
    return observeUserScroll(input).stapelTag(event.id)
}

/** Whether the person moved the container since its last recorded settle, and along which axis it scrolls. */
internal class UserScrollInput(private val state: ScrollableState) {
    var moved: Boolean = false
    var orientation: Orientation? = null
    val axis: Orientation get() = orientation ?: orientationOf(state) ?: Orientation.Vertical
}

/** A lazy state's own axis; null for a [ScrollState] (it does not know its axis) and any other state. */
private fun orientationOf(state: ScrollableState): Orientation? = when (state) {
    is LazyListState -> state.layoutInfo.orientation
    is LazyGridState -> state.layoutInfo.orientation
    is LazyStaggeredGridState -> state.layoutInfo.orientation
    else -> null
}

/** The interaction source a scroll state's own `scrollable` reports drags to, where it has one. */
private fun interactionSourceOf(state: ScrollableState): InteractionSource? = when (state) {
    is ScrollState -> state.interactionSource
    is LazyListState -> state.interactionSource
    is LazyGridState -> state.interactionSource
    is LazyStaggeredGridState -> state.interactionSource
    else -> null
}

/** Keys that scroll a focused vertical container (desktop and browser keyboards; a hardware keyboard on a phone). */
private val VERTICAL_SCROLL_KEYS: Set<Key> = setOf(
    Key.PageUp, Key.PageDown, Key.DirectionUp, Key.DirectionDown, Key.MoveHome, Key.MoveEnd, Key.Spacebar,
)

/** Keys that scroll a focused horizontal container. */
private val HORIZONTAL_SCROLL_KEYS: Set<Key> = setOf(
    Key.PageUp, Key.PageDown, Key.DirectionLeft, Key.DirectionRight, Key.MoveHome, Key.MoveEnd,
)

/** The component of [delta] along [axis]. */
private fun along(axis: Orientation, delta: Offset): Float = if (axis == Orientation.Vertical) delta.y else delta.x

/** The component of [delta] across [axis]. */
private fun across(axis: Orientation, delta: Offset): Float = if (axis == Orientation.Vertical) delta.x else delta.y

/**
 * Marks [input] when the person scrolls inside this element along its axis: a drag whose first move past
 * the touch slop is along the axis (the axis is decided once per gesture, as a scrollable decides it), a
 * wheel or trackpad scroll with a component along the axis, a key that scrolls that axis. Observes only
 * (never consumes), in the initial pass.
 */
private fun Modifier.observeUserScroll(input: UserScrollInput): Modifier =
    pointerInput(input) {
        awaitPointerEventScope {
            var down: Offset? = null
            // The gesture's axis, decided once past the touch slop: true along this container, false across it.
            var alongAxis: Boolean? = null
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                val change = e.changes.firstOrNull() ?: continue
                when (e.type) {
                    PointerEventType.Scroll -> {
                        val wheel = change.scrollDelta
                        if (along(input.axis, wheel) != 0f || (input.axis == Orientation.Horizontal && wheel.y != 0f && wheel.x == 0f)) input.moved = true
                    }
                    PointerEventType.Press -> {
                        down = change.position
                        alongAxis = null
                    }
                    PointerEventType.Release -> {
                        down = null
                        alongAxis = null
                    }
                    PointerEventType.Move -> {
                        val from = down
                        if (change.pressed && from != null) {
                            if (alongAxis == null) {
                                val delta = change.position - from
                                val slop = viewConfiguration.touchSlop
                                alongAxis = when {
                                    abs(along(input.axis, delta)) > slop -> true
                                    // A sideways gesture (a carousel in the list, a swipe-to-reply): not this container's scroll.
                                    abs(across(input.axis, delta)) > slop -> false
                                    else -> null
                                }
                            }
                            // Every move of a gesture along the axis counts (a settle may clear the mark mid-gesture).
                            if (alongAxis == true) input.moved = true
                        }
                    }
                }
            }
        }
    }.onPreviewKeyEvent { key ->
        val keys = if (input.axis == Orientation.Vertical) VERTICAL_SCROLL_KEYS else HORIZONTAL_SCROLL_KEYS
        if (key.type == KeyEventType.KeyDown && key.key in keys) input.moved = true
        false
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

    /**
     * A position the person did not scroll to (a programmatic scroll, content changing under a fixed
     * offset): it becomes the baseline, never a record.
     */
    fun rebase(depth: ScrollDepth) {
        reached = maxOf(reached, depth.bucket)
        reachedEnd = reachedEnd || depth.reachedEnd
        pending = maxOf(pending, reached)
        pendingEnd = pendingEnd || reachedEnd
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
