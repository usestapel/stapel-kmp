package stapel.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import stapel.ui.skin.LocalStapelTopChromeInset
import stapel.ui.skin.PullToRefreshSpec
import stapel.ui.skin.optionalTestTag
import stapel.ui.skin.refreshAction
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/** The numbers of the pull-to-refresh gesture, shared by every skin. */
public object PullRefreshDefaults {
    /** The trigger threshold, the resting slot while refreshing, and the height of the indicator strip. */
    public val RefreshHeight: Dp = 72.dp

    /** The gap follows the finger 1:1 up to `RefreshHeight × this`; past it, as the square root of the travel. */
    public const val FRICTION_CUTOFF_MULTIPLIER: Float = 1.4f

    /** Stiffness of the one spring every settle uses. */
    public const val SPRING_STIFFNESS: Float = 230.2f

    /** Damping ratio of that spring; it never overshoots (the first crossing of the target stops it). */
    public const val SPRING_DAMPING_RATIO: Float = 0.725f

    /** Mid-stroke radius of the ring. */
    public val RingRadius: Dp = 15.75.dp

    /** Stroke of the ring. */
    public val RingStroke: Dp = 1.5.dp

    /** One turn of the spinning ring. */
    public const val SPIN_PERIOD_MS: Float = 700f

    /** The one-shot 1 → 1.2 → 1 scale when spinning starts. */
    public const val SPIN_POP_MS: Float = 300f
}

/**
 * The pull-to-refresh gesture, one for every skin.
 *
 * - The content is translated down by [offsetPx]; the indicator is a fixed strip at the top, revealed by
 *   the gap (clipped to it, never faded or scaled in).
 * - A drag moves the gap 1:1 up to 1.4 × the threshold, then as the square root of the finger's travel;
 *   dragging back closes it 1:1. A fling never moves it.
 * - The refresh starts the moment the gap reaches the threshold **while the finger is still down**.
 *   Letting go above the threshold parks the content in the slot; letting go below it closes the gap and
 *   stops the spinner (the request already sent keeps going).
 * - Every settle is the same clamped spring, about 230 ms whatever the distance.
 *
 * Only a refresh the user started here ([spinning]) opens the gap: a refresh that began elsewhere
 * (a background revalidation) stays quiet.
 */
@Stable
public class PullRefreshState internal constructor(
    /** The gap at which a refresh starts, px. */
    public val thresholdPx: Float,
    private val scope: CoroutineScope,
) {
    private val cutoffPx = thresholdPx * PullRefreshDefaults.FRICTION_CUTOFF_MULTIPLIER

    /** The open gap, px: translate the content by it. */
    public var offsetPx: Float by mutableFloatStateOf(0f)
        private set

    /** The indicator is spinning: a refresh started by this gesture (or by [start]) is in flight. */
    public var spinning: Boolean by mutableStateOf(false)
        private set

    /** Milliseconds since the spinning began (rotation and the start pop are functions of it). */
    public var spinElapsedMs: Float by mutableFloatStateOf(0f)
        internal set

    // Counts refreshes: watchers key on it, because one refresh can end and the next start within a frame.
    internal var serial: Int by mutableIntStateOf(0)
        private set

    internal var onRefresh: () -> Unit = {}

    private var velocity = 0f
    private var fingerDown = false
    private var touchedGap = false
    private var settleJob: Job? = null

    /** Starts a refresh without a pull (a visible control): spins, parks the content in the slot, calls the refresh. */
    public fun start() {
        if (spinning) return
        trigger()
        if (!fingerDown) settle(thresholdPx)
    }

    internal fun finished() {
        if (!spinning) return
        spinning = false
        if (!fingerDown) settle(0f)
    }

    internal fun onFingerDown() {
        fingerDown = true
        touchedGap = false
    }

    internal fun onFingerUp() {
        fingerDown = false
        val open = offsetPx
        if (open > 0f) {
            when {
                !spinning -> settle(0f)
                touchedGap && open >= thresholdPx -> settle(thresholdPx)
                touchedGap -> {
                    spinning = false
                    settle(0f)
                }
            }
        }
        touchedGap = false
    }

    private fun trigger() {
        spinning = true
        serial++
        spinElapsedMs = 0f
        onRefresh()
    }

    /** Attach to the nearest parent of the scrolling content ([PullRefreshLayout] does). */
    public val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (!fingerDown || source != NestedScrollSource.UserInput || available.y >= 0f) return Offset.Zero
            val open = offsetPx
            if (open <= 0f) return Offset.Zero
            val take = min(-available.y, open)
            touchedGap = true
            snap(open - take)
            return Offset(0f, -take)
        }

        // Programmatic scrolls are reported as user input too; only a finger that is down opens the gap.
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (!fingerDown || source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
            touchedGap = true
            snap(pulled(offsetPx, available.y))
            if (!spinning && offsetPx >= thresholdPx) trigger()
            return Offset(0f, available.y)
        }

        override suspend fun onPreFling(available: Velocity): Velocity = Velocity.Zero
    }

    // 1:1 to the cutoff, then offset = sqrt(cutoff × travel), exact for a step of any size.
    private fun pulled(current: Float, dy: Float): Float {
        var off = current
        var rest = dy
        if (off < cutoffPx) {
            val linear = min(rest, cutoffPx - off)
            off += linear
            rest -= linear
        }
        if (rest > 0f) off = sqrt(off * off + rest * cutoffPx)
        return off
    }

    private fun snap(value: Float) {
        settleJob?.cancel()
        settleJob = null
        velocity = 0f
        offsetPx = value
    }

    // Fixed 1 ms steps, a frame capped at 64 ms; a retarget in flight keeps the velocity.
    private fun settle(target: Float) {
        settleJob?.cancel()
        settleJob = scope.launch {
            var pos = offsetPx
            if (pos == target && velocity == 0f) return@launch
            val k = PullRefreshDefaults.SPRING_STIFFNESS
            val c = 2f * PullRefreshDefaults.SPRING_DAMPING_RATIO * sqrt(k)
            var v = velocity
            val dir = if (target >= pos) 1f else -1f
            var carryMs = 0f
            var last = withFrameNanos { it }
            var done = false
            while (!done) {
                val now = withFrameNanos { it }
                carryMs += min((now - last) / NANOS_PER_MS, MAX_FRAME_MS)
                last = now
                while (carryMs >= 1f && !done) {
                    carryMs -= 1f
                    v += (-k * (pos - target) - c * v) * STEP_S
                    pos += v * STEP_S
                    if ((pos - target) * dir >= 0f || (abs(pos - target) < REST && abs(v) < REST)) {
                        pos = target
                        v = 0f
                        done = true
                    }
                }
                offsetPx = pos
                velocity = v
            }
        }
    }
}

/**
 * The state of a pull-to-refresh: [refreshing] is the caller's own "a load is running" flag, [onRefresh]
 * starts one. A spinner never outlives its load: it closes when [refreshing] drops, when no load was seen
 * within 1.5 s of the pull, and in any case after a minute.
 */
@Composable
public fun rememberPullRefreshState(refreshing: Boolean, onRefresh: () -> Unit): PullRefreshState {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val thresholdPx = with(density) { PullRefreshDefaults.RefreshHeight.toPx() }
    val state = remember(thresholdPx, scope) { PullRefreshState(thresholdPx, scope) }
    val onRefreshNow by rememberUpdatedState(onRefresh)
    state.onRefresh = { onRefreshNow() }
    val refreshingNow by rememberUpdatedState(refreshing)
    LaunchedEffect(state, state.serial) {
        if (!state.spinning) return@LaunchedEffect
        // Until a load is seen the spinner waits for one (the grace); once seen, its end closes at once.
        var elapsed = 0L
        var seen = refreshingNow
        while (state.spinning && elapsed < MAX_REFRESH_MS && (if (seen) refreshingNow else elapsed < NO_LOAD_GRACE_MS)) {
            delay(WATCHDOG_TICK_MS)
            elapsed += WATCHDOG_TICK_MS
            seen = seen || refreshingNow
        }
        state.finished()
    }
    val still = LocalStapelReduceMotion.current
    LaunchedEffect(state, state.serial, state.spinning, still) {
        if (!state.spinning || still) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) state.spinElapsedMs = (withFrameNanos { it } - start) / NANOS_PER_MS
    }
    return state
}

/**
 * Lays [content] out under the gesture of [state]: the content slides down by the gap and [indicator]
 * (a [PullRefreshDefaults.RefreshHeight] strip) sits at the top, below a hiding page bar or floating top
 * chrome when there is one.
 */
@Composable
public fun PullRefreshLayout(
    state: PullRefreshState,
    modifier: Modifier = Modifier,
    indicator: @Composable () -> Unit = { PullRefreshRing(state) },
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .trackFinger(state, state::onFingerDown, state::onFingerUp)
            .nestedScroll(state.nestedScrollConnection)
            // The sliding content must not spill below; sideways it keeps what it drew outside before.
            .drawWithContent { clipRect(left = -size.width, right = size.width * 2f) { this@drawWithContent.drawContent() } },
    ) {
        Box(Modifier.graphicsLayer { translationY = state.offsetPx }) { content() }
        Box(Modifier.padding(top = stapelPageBarInset() + LocalStapelTopChromeInset.current).fillMaxWidth().height(PullRefreshDefaults.RefreshHeight)) { indicator() }
    }
}

/**
 * The indicator: while pulling, a ring with an arc growing from 12 o'clock to a full turn at the
 * threshold; while spinning, a gradient ring turning once per 700 ms (still under reduce motion).
 */
@Composable
public fun PullRefreshRing(
    state: PullRefreshState,
    modifier: Modifier = Modifier,
    background: Color = StapelTheme.colors.borderSubtle,
    track: Color = StapelTheme.colors.textSubtle,
) {
    Canvas(modifier.fillMaxSize()) {
        val gap = state.offsetPx
        if (gap <= 0f) return@Canvas
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = PullRefreshDefaults.RingRadius.toPx()
        val stroke = Stroke(width = PullRefreshDefaults.RingStroke.toPx(), cap = StrokeCap.Butt)
        clipRect(0f, 0f, size.width, gap + 1f) {
            if (state.spinning) {
                val t = state.spinElapsedMs
                val angle = -90f + 360f * ((t % PullRefreshDefaults.SPIN_PERIOD_MS) / PullRefreshDefaults.SPIN_PERIOD_MS)
                val pop = spinPop(t)
                scale(pop, pop, pivot = center) {
                    rotate(angle, pivot = center) {
                        drawCircle(Brush.sweepGradient(0f to background, 1f to track, center = center), radius, center, style = stroke)
                    }
                }
            } else {
                drawCircle(background, radius, center, style = stroke)
                drawArc(
                    color = track,
                    startAngle = -90f,
                    sweepAngle = 360f * (gap / state.thresholdPx).coerceIn(0f, 1f),
                    useCenter = false,
                    topLeft = Offset(center.x - radius, center.y - radius),
                    size = Size(radius * 2f, radius * 2f),
                    style = stroke,
                )
            }
        }
    }
}

/**
 * The whole `PullToRefresh` slot over the shared gesture, so skins differ only in what they draw:
 * [ring] is the indicator, [pointerControl] the visible refresh control under a pointer (it gets the
 * action to run). The slot's duties are met here: the refresh as an accessibility action, a named
 * progress node while a refresh runs, the visible control for pointer input. Under a floating top bar
 * the control sits below it and [content] sees a zero [LocalStapelTopChromeInset] while it is shown.
 * Under a `StapelPage`'s hiding bar the control is drawn as the bar's last row, and hides and returns with it.
 */
@Composable
public fun PullRefreshSlot(
    spec: PullToRefreshSpec,
    modifier: Modifier,
    pointerControl: @Composable (onClick: () -> Unit) -> Unit,
    ring: @Composable (PullRefreshState) -> Unit = { PullRefreshRing(it) },
    content: @Composable () -> Unit,
) {
    val state = rememberPullRefreshState(spec.refreshing, spec.onRefresh)
    val busy = spec.refreshing || state.spinning
    PullRefreshLayout(
        state = state,
        modifier = modifier.refreshAction(spec).optionalTestTag(spec.testTag),
        indicator = {
            val progress = if (busy) {
                Modifier.semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                    contentDescription = spec.label
                }
            } else {
                Modifier
            }
            Box(Modifier.fillMaxSize().then(progress)) { ring(state) }
        },
    ) {
        // The control is a row above the content, so it takes the room floating top chrome covers; the
        // content below it has none left to keep clear. The provider stays in the tree either way.
        val control = !busy && StapelTheme.layout.input == StapelInput.Pointer
        val covered = LocalStapelTopChromeInset.current
        // A page with a hiding bar lies over the content: it draws the control under its bar instead.
        val barRow = LocalPageBarRow.current
        val latest by rememberUpdatedState(pointerControl)
        val row: @Composable () -> Unit = remember(state) { { latest(state::start) } }
        DisposableEffect(barRow, control, row) {
            if (control) barRow?.value = row
            onDispose { if (barRow?.value === row) barRow.value = null }
        }
        val inline = control && barRow == null
        Column {
            if (inline) Column(Modifier.padding(top = covered)) { pointerControl(state::start) }
            CompositionLocalProvider(LocalStapelTopChromeInset provides if (inline) 0.dp else covered) { content() }
        }
    }
}

/** Reports a finger going down and coming up (or the gesture being taken away) without consuming anything. */
internal fun Modifier.trackFinger(key: Any, onDown: () -> Unit, onUp: () -> Unit): Modifier = pointerInput(key) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        onDown()
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
            } while (event.changes.any { it.pressed })
        } finally {
            onUp()
        }
    }
}

private fun spinPop(elapsedMs: Float): Float {
    if (elapsedMs >= PullRefreshDefaults.SPIN_POP_MS) return 1f
    val x = elapsedMs / PullRefreshDefaults.SPIN_POP_MS
    val p = cos((x + 1f) * PI.toFloat()) / 2f + 0.5f
    return 1.2f - abs(-0.2f + 0.4f * p)
}

private const val NANOS_PER_MS = 1_000_000f
private const val MAX_FRAME_MS = 64f
private const val STEP_S = 0.001f
private const val REST = 0.005f
private const val WATCHDOG_TICK_MS = 100L
private const val NO_LOAD_GRACE_MS = 1_500L
private const val MAX_REFRESH_MS = 60_000L
