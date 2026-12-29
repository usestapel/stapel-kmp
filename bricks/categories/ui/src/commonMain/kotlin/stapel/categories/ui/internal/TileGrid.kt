package stapel.categories.ui.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import stapel.ui.adaptiveColumns
import kotlin.math.ceil
import kotlin.math.floor

/** The least size of a grid's captions, as a share of their style's size: 14 sp becomes no less than 12.3 sp. */
internal const val LEAST_CAPTION_SCALE = 0.88f

/** What the longest word of all captions of a [TileGrid] asks for, in pixels at the full size of [style]. */
internal class LongestWord(private val captions: List<String>, private val style: TextStyle, private val measurer: TextMeasurer) {
    /** Derived, so whoever measures by it measures again when a font arrives late. */
    val width: Int by derivedStateOf { captions.maxOfOrNull { ceil(measurer.measure(it, style).multiParagraph.minIntrinsicWidth).toInt() } ?: 0 }
}

/** The [LongestWord] of [captions] in [style]: another one when a caption, the style, the density or the font scale changes. */
@Composable
internal fun rememberLongestWord(captions: List<String>, style: TextStyle): LongestWord {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    return remember(captions, style, measurer) { LongestWord(captions, style, measurer) }
}

/**
 * `AdaptiveGrid` whose cells are all as tall as the tallest of their row, so tiles with a background end on one line.
 * A cell is at least [minCellWidth] wide. When the [longest] word does not fit it, the captions of the whole grid become
 * smaller together, no smaller than [LEAST_CAPTION_SCALE] and not at all for a person who enlarged the system's font;
 * when that is not enough, the grid gives up columns, with the captions at their full size again if it can.
 *
 * @param padding what a tile leaves free on each side of its caption.
 * @param content a tile; its caption is under [captionOf] the same [longest], its picture under [pictureOf].
 */
@Composable
internal fun <T> TileGrid(
    items: List<T>,
    minCellWidth: Dp,
    spacing: Dp,
    padding: Dp,
    longest: LongestWord,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    Layout(content = { items.forEach { content(it) } }, modifier = modifier) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val inset = padding.roundToPx() * 2
        val needed = longest.width + inset
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else (maxOf(minCellWidth.roundToPx(), needed) + gap) * measurables.size
        val most = adaptiveColumns(width.toDp(), minCellWidth, spacing).coerceIn(1, measurables.size.coerceAtLeast(1))
        val fit = fitTiles(width, gap, most, needed, inset, leastCaptionScale())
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

/** An enlarged system font is a person's word: it is not made smaller. */
private fun Density.leastCaptionScale(): Float = if (fontScale > 1f) 1f else LEAST_CAPTION_SCALE

/**
 * The size of a caption that has [available] pixels where the longest word of the grid asks for [word], as a share of its
 * full size; null when it would be less than [least]. A pixel is spared: the caption is measured in whole pixels.
 */
private fun captionScale(available: Int, word: Int, least: Float): Float? =
    if (available >= word) 1f else ((available - 1).toFloat() / word).takeIf { it >= least }

/** How a [TileGrid] shares its width: [columns] cells of [cell] pixels, the captions at [scale]. */
internal data class TileFit(val columns: Int, val cell: Int, val scale: Float)

/**
 * The most columns, up to [most], in which a tile that asks for [needed] pixels, [inset] of them beside its caption, fits a
 * cell with the caption at [least] of its size or more. One column is all there is to give up: a word wider than that is broken.
 */
internal fun fitTiles(width: Int, gap: Int, most: Int, needed: Int, inset: Int, least: Float): TileFit {
    for (columns in most downTo 1) {
        val cell = ((width - gap * (columns - 1)) / columns).coerceAtLeast(0)
        captionScale(cell - inset, needed - inset, least)?.let { return TileFit(columns, cell, it) }
    }
    return TileFit(1, width, 1f)
}

/**
 * For the caption of a tile of [TileGrid]. Its size follows from the [longest] word and the width it is given, both known
 * when it is measured: a tile that itself did not change still has the size of the captions there are now.
 */
internal fun Modifier.captionOf(longest: LongestWord): Modifier = this then CaptionSize(longest)

private data class CaptionSize(private val longest: LongestWord) : LayoutModifier {
    private fun Density.share(available: Int): Float = captionScale(available, longest.width, leastCaptionScale()) ?: 1f

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val share = share(constraints.maxWidth)
        if (share == 1f) return measurable.measure(constraints).let { layout(it.width, it.height) { it.place(0, 0) } }
        fun full(size: Int) = if (size == Constraints.Infinity) size else floor(size / share).toInt()
        val text = measurable.measure(Constraints(full(constraints.minWidth), full(constraints.maxWidth), 0, full(constraints.maxHeight)))
        val width = ceil(text.width * share).toInt().coerceIn(constraints.minWidth, constraints.maxWidth)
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
        val share = share(width)
        return if (share == 1f) measurable.minIntrinsicHeight(width)
        else ceil(measurable.minIntrinsicHeight(floor(width / share).toInt()) * share).toInt()
    }
}

/** For the picture of a tile of [TileGrid]: as wide as the tile, up to [max]. */
internal fun Modifier.pictureOf(max: Dp): Modifier = this then PictureSize(max)

private data class PictureSize(private val max: Dp) : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val width = minOf(constraints.maxWidth, max.roundToPx())
        val picture = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        return layout(picture.width, picture.height) { picture.place(0, 0) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int =
        measurable.minIntrinsicHeight(minOf(width, max.roundToPx()))
}
