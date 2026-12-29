package stapel.categories.ui.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import stapel.ui.adaptiveColumns
import kotlin.math.ceil
import kotlin.math.floor

/** The least size of a grid's captions, as a share of their style's size: 14 sp becomes no less than 12.3 sp. */
internal const val LEAST_CAPTION_SCALE = 0.88f

/** The one size all captions of a [TileGrid] are drawn at, as a share of their style's size; the grid sets it, [captionOf] reads it. */
internal class CaptionScale {
    var value: Float by mutableFloatStateOf(1f)
}

/**
 * `AdaptiveGrid` whose cells are all as tall as the tallest of their row, so tiles with a background end on one line. A cell
 * is at least [minCellWidth] wide. When the longest word of the captions does not fit it, the captions of the whole grid
 * become smaller together, no smaller than [LEAST_CAPTION_SCALE] and not at all for a person who enlarged the system's
 * font; when that is not enough, the grid gives up columns, at their full size again if it can.
 *
 * @param inset what a tile takes of its width beside the caption, both sides together.
 * @param content a tile; its caption is under [captionOf] the scale it is given, its picture under [pictureOf].
 */
@Composable
internal fun <T> TileGrid(
    items: List<T>,
    minCellWidth: Dp,
    spacing: Dp,
    inset: Dp,
    modifier: Modifier = Modifier,
    content: @Composable (T, CaptionScale) -> Unit,
) {
    val scale = remember { CaptionScale() }
    Layout(content = { items.forEach { content(it, scale) } }, modifier = modifier) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val needed = measurables.maxOfOrNull { it.minIntrinsicWidth(Constraints.Infinity) } ?: 0
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else (maxOf(minCellWidth.roundToPx(), needed) + gap) * measurables.size
        val most = adaptiveColumns(width.toDp(), minCellWidth, spacing).coerceIn(1, measurables.size.coerceAtLeast(1))
        val fit = fitTiles(width, gap, most, needed, inset.roundToPx(), if (fontScale > 1f) 1f else LEAST_CAPTION_SCALE)
        scale.value = fit.scale
        val rows = measurables.chunked(fit.columns).map { row ->
            val height = row.maxOf { it.minIntrinsicHeight(fit.cell) }
            row.map { it.measure(Constraints.fixed(fit.cell, height)) }
        }
        val total = rows.sumOf { it.first().height } + gap * (rows.size - 1).coerceAtLeast(0)
        layout(width, total.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var y = 0
            for (row in rows) {
                row.forEachIndexed { column, tile -> tile.placeRelative(column * (fit.cell + gap), y) }
                y += row.first().height + gap
            }
        }
    }
}

/** How a [TileGrid] shares its width: [columns] cells of [cell] pixels, the captions at [scale]. */
internal data class TileFit(val columns: Int, val cell: Int, val scale: Float)

/**
 * The most columns, up to [most], in which a tile that asks for [needed] pixels, [inset] of them beside its caption, fits a
 * cell with the caption at [least] of its size or more. One column is all there is to give up: a word wider than that is broken.
 */
internal fun fitTiles(width: Int, gap: Int, most: Int, needed: Int, inset: Int, least: Float): TileFit {
    for (columns in most downTo 1) {
        val cell = ((width - gap * (columns - 1)) / columns).coerceAtLeast(0)
        if (cell >= needed) return TileFit(columns, cell, 1f)
        // A pixel to spare: the caption is measured in whole pixels at its full size.
        val scale = (cell - inset - 1).toFloat() / (needed - inset).coerceAtLeast(1)
        if (scale >= least) return TileFit(columns, cell, scale.coerceAtMost(1f))
    }
    return TileFit(1, width, 1f)
}

/** For the caption of a tile of [TileGrid]: drawn at [scale], asking for the width of its full size. */
internal fun Modifier.captionOf(scale: CaptionScale): Modifier = this then CaptionSize(scale)

private data class CaptionSize(private val scale: CaptionScale) : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val share = scale.value
        if (share == 1f) return measurable.measure(constraints).let { layout(it.width, it.height) { it.place(0, 0) } }
        fun full(size: Int) = if (size == Constraints.Infinity) size else floor(size / share).toInt()
        val text = measurable.measure(Constraints(full(constraints.minWidth), full(constraints.maxWidth), 0, full(constraints.maxHeight)))
        val width = constraints.constrainWidthOf(ceil(text.width * share).toInt())
        val height = ceil(text.height * share).toInt().coerceIn(constraints.minHeight, constraints.maxHeight)
        return layout(width, height) {
            text.placeWithLayer(0, 0) {
                scaleX = share
                scaleY = share
                transformOrigin = TransformOrigin(0f, 0f)
            }
        }
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int {
        val share = scale.value
        return if (width == Constraints.Infinity) ceil(measurable.minIntrinsicHeight(width) * share).toInt()
        else ceil(measurable.minIntrinsicHeight(floor(width / share).toInt()) * share).toInt()
    }

    // The width at full size is what the grid derives the scale from: it must not depend on it.
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int =
        measurable.minIntrinsicWidth(Constraints.Infinity)

    private fun Constraints.constrainWidthOf(width: Int): Int = width.coerceIn(minWidth, maxWidth)
}

/**
 * For the picture of a tile of [TileGrid]: as wide as the tile, up to [max]. It asks for no width of its own, so its
 * natural size never widens a cell.
 */
internal fun Modifier.pictureOf(max: Dp): Modifier = this then PictureSize(max)

private data class PictureSize(private val max: Dp) : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val width = minOf(constraints.maxWidth, max.roundToPx())
        val picture = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        return layout(picture.width, picture.height) { picture.place(0, 0) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int = 0

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int =
        measurable.minIntrinsicHeight(minOf(width, max.roundToPx()))
}
