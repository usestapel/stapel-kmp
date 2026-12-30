package stapel.search.ui.internal

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import stapel.ui.StapelTheme

/**
 * How far a lazy grid is scrolled, in pixels. The grid itself does not know: it is added up from how far the items that
 * stay in sight moved, whoever moved them, and is exact again whenever the first item is in sight.
 */
@Stable
internal class GridTravel(private var px: Int = 0) {
    private var seen: Map<Any, Int> = emptyMap()
    private var firstSeen = 0

    /** The height of what stands beside the grid. */
    var beside: Int by mutableIntStateOf(0)

    /** The travel at [info]; asking twice about one layout changes nothing. */
    fun at(info: LazyGridLayoutInfo): Int {
        val items = info.visibleItemsInfo
        if (items.isEmpty()) return px
        val first = items.first()
        val moved = items.firstNotNullOfOrNull { item -> seen[item.key]?.let { it - item.offset.y } }
        px = when {
            first.index == 0 -> -first.offset.y
            moved != null -> (px + moved).coerceAtLeast(0)
            // Nothing stayed in sight: far enough down for what stands beside to be gone, and it returns with the first item.
            seen.isNotEmpty() && first.index > firstSeen -> maxOf(px, beside)
            else -> px
        }
        firstSeen = first.index
        seen = items.associate { it.key to it.offset.y }
        return px
    }

    companion object {
        val Saver = Saver<GridTravel, Int>({ it.px }, { GridTravel(it) })
    }
}

@Composable
internal fun rememberGridTravel(): GridTravel = rememberSaveable(saver = GridTravel.Saver) { GridTravel() }

/** The key of the last row, which makes a short grid as long as what stands beside it. */
internal const val RAIL_END = "stapel.search.rail.end"

/** Over this much the rail fades out under the bar. */
private val Fade = 12.dp

/** Cuts above and below only: the ring of a focused field reaches over the sides. */
private val Below = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val side = with(density) { RailGap.toPx() }
        return Outline.Rectangle(Rect(-side, 0f, size.width + side, size.height))
    }
}

/** A column at the start of [grid] that scrolls with it: it has no scroll of its own, and a wheel or a finger on it turns the page. */
@Composable
internal fun GridRail(grid: LazyGridState, travel: GridTravel, start: Dp, width: Dp, top: Dp, content: @Composable () -> Unit) {
    val page = StapelTheme.colors.surface
    Box(
        Modifier
            // The grid is as wide as the page and would take the presses.
            .zIndex(1f)
            // It ends under the bar: what is scrolled past is neither seen nor pressed around the bar's button.
            .padding(top = top)
            .clip(Below)
            .drawWithContent {
                drawContent()
                val fade = minOf(travel.at(grid.layoutInfo).toFloat(), Fade.toPx())
                if (fade > 0f) drawRect(Brush.verticalGradient(listOf(page, page.copy(alpha = 0f)), endY = fade), size = Size(size.width, fade))
            }
            .scrollable(grid, Orientation.Vertical, reverseDirection = true)
            .layout { measurable, constraints ->
                val rail = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity))
                layout(rail.width + start.roundToPx(), constraints.maxHeight) { rail.place(start.roundToPx(), -travel.at(grid.layoutInfo)) }
            }
            .width(width)
            .onSizeChanged { travel.beside = it.height }
            // Read before the results it narrows.
            .semantics { isTraversalGroup = true; traversalIndex = -1f },
    ) { content() }
}

/** The first row of [grid], drawn over the room it keeps there and scrolled with it. */
@Composable
internal fun GridFirst(grid: LazyGridState, travel: GridTravel, padding: PaddingValues, content: @Composable () -> Unit) {
    Box(
        Modifier
            .zIndex(1f)
            .layout { measurable, constraints ->
                val start = padding.calculateStartPadding(layoutDirection).roundToPx()
                val end = padding.calculateEndPadding(layoutDirection).roundToPx()
                val row = measurable.measure(Constraints.fixedWidth((constraints.maxWidth - start - end).coerceAtLeast(0)))
                layout(row.width, row.height) { row.placeRelative(start, padding.calculateTopPadding().roundToPx() - travel.at(grid.layoutInfo)) }
            }
            .scrollable(grid, Orientation.Vertical, reverseDirection = true)
            .semantics { isTraversalGroup = true; traversalIndex = -2f },
    ) { content() }
}

/** The height the last row needs so the page ends no sooner than the rail does. */
@Composable
internal fun railFiller(grid: LazyGridState, travel: GridTravel): Int {
    var height by remember { mutableIntStateOf(0) }
    val info = grid.layoutInfo
    val end = info.visibleItemsInfo.lastOrNull { it.key == RAIL_END }
    if (end != null) height = (travel.beside - travel.at(info) - end.offset.y).coerceAtLeast(0)
    return height
}

/** How wide the rail is. */
internal val RailWidth = 280.dp

/** Between the rail and the results. */
internal val RailGap = 24.dp
