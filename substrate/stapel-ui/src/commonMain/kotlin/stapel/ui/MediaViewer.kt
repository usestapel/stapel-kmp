package stapel.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import stapel.i18n.CoreUiStrings
import stapel.image.Fit
import stapel.image.StapelImage
import kotlin.math.abs
import kotlin.math.sign

/** Default test tag of a [StapelMediaViewer]; its parts are suffixed (`.page.<i>`, `.back`, `.position`). */
public const val MEDIA_VIEWER_TAG: String = "stapel.media-viewer"

/**
 * The numbers and the pure rules of [StapelMediaViewer]'s gestures, kept apart from the pointer code
 * so each rule is tested on its own.
 */
internal object MediaViewerRules {
    const val MIN_ZOOM: Float = 1f
    const val MAX_ZOOM: Float = 5f

    /** The zoom a double tap goes to from 1×, centred on the tapped point. */
    const val DOUBLE_TAP_ZOOM: Float = 2.5f

    /** How far a vertical drag (either way) dismisses on release. */
    val DismissDistance: Dp = 120.dp

    /** A vertical fling this fast (dp per second) in the drag's own direction dismisses at any distance. */
    val DismissVelocity: Dp = 900.dp

    /** The backdrop fades to `1 − 0.85·p`, the picture to `1 − 0.6·p`, `p` the dismiss progress. */
    const val BACKDROP_FADE: Float = 0.85f
    const val IMAGE_FADE: Float = 0.6f

    /** Pages composed (and therefore loaded) on each side of the current one. */
    const val PREFETCH: Int = 1

    fun clampZoom(zoom: Float): Float = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

    /** Dismiss progress 0…1 of a drag of [dragPx] against [distancePx]. */
    fun progress(dragPx: Float, distancePx: Float): Float = if (distancePx <= 0f) 0f else (abs(dragPx) / distancePx).coerceIn(0f, 1f)

    fun backdropAlpha(progress: Float): Float = 1f - BACKDROP_FADE * progress

    fun imageAlpha(progress: Float): Float = 1f - IMAGE_FADE * progress

    /**
     * Whether a released vertical drag dismisses: it went [distancePx] either way, or it was flung at
     * [flingPx] per second or faster in the direction it was dragged (a fling back towards the start
     * springs back).
     */
    fun shouldDismiss(dragPx: Float, velocityPx: Float, distancePx: Float, flingPx: Float): Boolean =
        abs(dragPx) >= distancePx || (dragPx != 0f && abs(velocityPx) >= flingPx && sign(velocityPx) == sign(dragPx))

    /** The pan clamped so a picture scaled by [scale] around the centre of [size] never leaves its edges. */
    fun clampPan(offset: Offset, scale: Float, size: Size): Offset {
        val mx = ((scale - 1f) * size.width / 2f).coerceAtLeast(0f)
        val my = ((scale - 1f) * size.height / 2f).coerceAtLeast(0f)
        return Offset(offset.x.coerceIn(-mx, mx), offset.y.coerceIn(-my, my))
    }

    /**
     * The pan that keeps the content under [focus] (a point of the page, [size]) where it is while the
     * scale goes from [scale] / [offset] to [next] (scaling is about the page centre).
     */
    fun panAround(focus: Offset, size: Size, scale: Float, offset: Offset, next: Float): Offset {
        val c = Offset(size.width / 2f, size.height / 2f)
        val q = focus - c
        return clampPan(q - (q - offset) * (next / scale), next, size)
    }

    /** Where a double tap at [tap] goes: back to 1× when zoomed, else [DOUBLE_TAP_ZOOM] around the tap. */
    fun doubleTap(scale: Float, offset: Offset, tap: Offset, size: Size): Pair<Float, Offset> =
        if (scale > MIN_ZOOM) MIN_ZOOM to Offset.Zero else DOUBLE_TAP_ZOOM to panAround(tap, size, scale, offset, DOUBLE_TAP_ZOOM)
}

/** The zoom of one page. */
@Stable
internal class PageZoom {
    var scale by mutableFloatStateOf(MediaViewerRules.MIN_ZOOM)
    var offset by mutableStateOf(Offset.Zero)
    val zoomed: Boolean get() = scale > MediaViewerRules.MIN_ZOOM

    fun reset() {
        scale = MediaViewerRules.MIN_ZOOM
        offset = Offset.Zero
    }
}

/**
 * A full-screen viewer of [images]: a horizontal pager (mirrored right to left) starting at
 * [initialIndex]. Every picture goes through [StapelAsyncImage] at the screen's size, contained: its
 * inline preview stands until the ladder variant fitting the screen loads (upgrade-only; the original
 * only when the ladder has nothing that size). Pages next to the current one are composed, so they load
 * before they are swiped to.
 *
 * Gestures: a swipe sideways changes the picture; pinch zooms 1×–5× with pan while zoomed (the pager
 * does not page while the picture is zoomed); a double tap zooms in at the tapped point and back to 1×;
 * at 1×, a vertical drag up or down dismisses past 120 dp, or on a fling of 900 dp/s in the drag's
 * direction, fading the backdrop to `1 − 0.85·p` and the picture to `1 − 0.6·p` on the way; otherwise
 * it springs back. Reduced motion snaps instead of animating.
 *
 * Chrome: a round back button through the skin's IconButton at the top start (inside [insets]) and the
 * position ("2 / 5") at the top end when there is more than one picture. The platform back closes it
 * (before any other handler while it is up).
 * Accessibility: the position is announced as it changes, the viewer has a close action, each picture
 * carries its name from [names] when given.
 *
 * The backdrop is the darker of `text` / `surface` (dark in both modes, so the window's bar icons turn
 * light while it is up, [StapelSystemBars]); the chrome sits on
 * `surface-raised` at 80 %. The default position is "2 / 3", kept left to right in a right-to-left locale.
 * It is a [StapelOverlay]: under a window's [StapelOverlayHost] (the app shell) it covers the whole
 * window — both panes and the app's bars — wherever it is called from; without a host it fills its
 * parent in place (draw it over what it covers, a `Box` at the screen's root).
 *
 * @param names accessible names by index; null or missing = decorative.
 * @param closeLabel the back button's name and the close action's label.
 * @param position the position text for index (0-based) and count.
 * @param onPageChange told the settled page.
 */
@Composable
public fun StapelMediaViewer(
    images: List<StapelImage>,
    initialIndex: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    names: List<String?> = emptyList(),
    closeLabel: String = stapelString(CoreUiStrings.Close),
    position: (index: Int, count: Int) -> String = { i, n -> "\u2066${i + 1} / $n\u2069" },
    insets: WindowInsets = WindowInsets.safeDrawing,
    onPageChange: ((Int) -> Unit)? = null,
    testTag: String = MEDIA_VIEWER_TAG,
) {
    if (images.isEmpty()) return
    val count = images.size
    val pager = remember(count) { PagerState(currentPage = initialIndex.coerceIn(0, count - 1)) { count } }
    val zooms = remember(count) { List(count) { PageZoom() } }
    var drag by remember { mutableFloatStateOf(0f) }
    val dismiss by rememberUpdatedState(onDismiss)
    val pageChange by rememberUpdatedState(onPageChange)
    val density = LocalDensity.current
    val distancePx = with(density) { MediaViewerRules.DismissDistance.toPx() }
    val p = MediaViewerRules.progress(drag, distancePx)
    val colors = StapelTheme.colors
    val backdrop = if (colors.text.luminance() < colors.surface.luminance()) colors.text else colors.surface

    val track = rememberTrack()
    LaunchedEffect(pager) {
        var shown = pager.settledPage
        snapshotFlow { pager.settledPage }.collect { page ->
            zooms.forEachIndexed { i, z -> if (i != page) z.reset() }
            drag = 0f
            if (page != shown) track(StapelUiEvents.MediaPaged.with("index" to page.toString(), "count" to count.toString()))
            shown = page
            pageChange?.invoke(page)
        }
    }
    val current = pager.currentPage
    val positionText = position(current, count)
    StapelOverlay(onBack = { track(StapelUiEvents.MediaDismissed.with("via" to "back")); dismiss() }) {
    // The backdrop is dark in both modes: the bar icons go light while the viewer is up.
    StapelSystemBars(darkBackground = backdrop.luminance() < 0.5f)
    Box(
        modifier
            .fillMaxSize()
            .background(backdrop.copy(alpha = backdrop.alpha * MediaViewerRules.backdropAlpha(p)))
            .semantics {
                customActions = listOf(CustomAccessibilityAction(closeLabel) { dismiss(); true })
                stateDescription = positionText
            }
            .testTag(testTag),
    ) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = MediaViewerRules.PREFETCH,
            userScrollEnabled = !zooms[current].zoomed && drag == 0f,
            key = { it },
        ) { page ->
            ViewerPage(
                image = images[page],
                name = names.getOrNull(page),
                zoom = zooms[page],
                drag = if (page == current) drag else 0f,
                onDrag = { if (page == pager.currentPage) drag = it },
                onDismiss = { dismiss() },
                track = track,
                testTag = "$testTag.page.$page",
            )
        }
        val chrome = Modifier.windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(12.dp)
        Box(
            chrome.align(Alignment.TopStart).size(44.dp).clip(CircleShape).background(colors.surfaceRaised.copy(alpha = 0.8f)),
            contentAlignment = Alignment.Center,
        ) {
            StapelIconButton(
                StapelIconIds.ArrowBack, closeLabel, { dismiss() }, testTag = "$testTag.back",
                event = StapelUiEvents.MediaDismissed.with("via" to "button"),
            )
        }
        if (count > 1) {
            Box(
                chrome.align(Alignment.TopEnd)
                    .clip(CircleShape)
                    .background(colors.surfaceRaised.copy(alpha = 0.8f))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    .testTag("$testTag.position"),
            ) {
                StapelText(positionText, style = StapelTheme.type.label, color = colors.text)
            }
        }
    }
    }
}

@Composable
private fun ViewerPage(
    image: StapelImage,
    name: String?,
    zoom: PageZoom,
    drag: Float,
    onDrag: (Float) -> Unit,
    onDismiss: () -> Unit,
    track: Track,
    testTag: String,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val still = LocalStapelReduceMotion.current
    val slop = LocalViewConfiguration.current.touchSlop
    val distancePx = with(density) { MediaViewerRules.DismissDistance.toPx() }
    val flingPx = with(density) { MediaViewerRules.DismissVelocity.toPx() }
    val latestDrag by rememberUpdatedState(onDrag)
    val latestDismiss by rememberUpdatedState(onDismiss)
    var size by remember { mutableStateOf(IntSize.Zero) }
    val spring = remember { Animatable(0f) }
    val p = MediaViewerRules.progress(drag, distancePx)

    fun settleBack(from: Float) {
        if (still) {
            latestDrag(0f)
            return
        }
        scope.launch {
            spring.snapTo(from)
            spring.animateTo(0f, spring()) { latestDrag(value) }
        }
    }

    fun zoomTo(target: Float, offset: Offset) {
        if (still) {
            zoom.scale = target
            zoom.offset = offset
            return
        }
        scope.launch {
            val fromScale = zoom.scale
            val fromOffset = zoom.offset
            val t = Animatable(0f)
            t.animateTo(1f, spring()) {
                zoom.scale = fromScale + (target - fromScale) * value
                zoom.offset = fromOffset + (offset - fromOffset) * value
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .testTag(testTag)
            .pointerInput(zoom) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var travelled = Offset.Zero
                    var vertical: Boolean? = null
                    var multi = false
                    var dragged = 0f
                    val box = Size(size.width.toFloat(), size.height.toFloat())
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed > 1) {
                            multi = true
                            val next = MediaViewerRules.clampZoom(zoom.scale * event.calculateZoom())
                            val centroid = event.calculateCentroid(useCurrent = true)
                            val panned = zoom.offset + event.calculatePan()
                            zoom.offset = if (next > MediaViewerRules.MIN_ZOOM) MediaViewerRules.panAround(centroid, box, zoom.scale, panned, next) else Offset.Zero
                            zoom.scale = next
                            if (dragged != 0f) {
                                dragged = 0f
                                latestDrag(0f)
                            }
                            event.changes.forEach { it.consume() }
                        } else if (zoom.zoomed) {
                            zoom.offset = MediaViewerRules.clampPan(zoom.offset + event.calculatePan(), zoom.scale, box)
                            event.changes.forEach { it.consume() }
                        } else if (!multi && vertical != false) {
                            val change = event.changes.first()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            travelled += event.calculatePan()
                            if (vertical == null && travelled.getDistance() > slop) vertical = abs(travelled.y) > abs(travelled.x)
                            if (vertical == true) {
                                dragged = travelled.y
                                latestDrag(dragged)
                                event.changes.forEach { it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (multi) {
                        track(StapelUiEvents.MediaZoomed.with("via" to "pinch", "zoom" to if (zoom.zoomed) "in" else "out"))
                    }
                    if (vertical == true && !multi && !zoom.zoomed) {
                        val vy = tracker.calculateVelocity().y
                        if (MediaViewerRules.shouldDismiss(dragged, vy, distancePx, flingPx)) {
                            track(StapelUiEvents.MediaDismissed.with("via" to "swipe"))
                            latestDismiss()
                        } else {
                            settleBack(dragged)
                        }
                    } else if (dragged != 0f) {
                        latestDrag(0f)
                    }
                }
            }
            .pointerInput(zoom) {
                detectTapGestures(onDoubleTap = { tap ->
                    val (scale, offset) = MediaViewerRules.doubleTap(zoom.scale, zoom.offset, tap, Size(size.width.toFloat(), size.height.toFloat()))
                    track(StapelUiEvents.MediaZoomed.with("via" to "double_tap", "zoom" to if (scale > MediaViewerRules.MIN_ZOOM) "in" else "out"))
                    zoomTo(scale, offset)
                })
            }
            .graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offset.x
                translationY = zoom.offset.y + drag
                alpha = MediaViewerRules.imageAlpha(p)
            },
        contentAlignment = Alignment.Center,
    ) {
        val aspect = image.reservedAspect?.toFloat()?.takeIf { it > 0f }
        StapelAsyncImage(
            image,
            name,
            if (aspect == null) Modifier.fillMaxSize() else Modifier,
            fit = Fit.Contain,
            testTag = "$testTag.image",
        )
    }
}

private fun androidx.compose.ui.graphics.Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
