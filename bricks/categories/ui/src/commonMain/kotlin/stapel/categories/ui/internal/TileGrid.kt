package stapel.categories.ui.internal

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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

/**
 * `AdaptiveGrid` whose cells are all as tall as the tallest of their row, so tiles with a background end on one line. A cell
 * is at least [minCellWidth] wide and as wide as the least any tile can do with (its longest word), whatever that costs in columns.
 */
@Composable
internal fun <T> TileGrid(items: List<T>, minCellWidth: Dp, spacing: Dp, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    Layout(content = { items.forEach { content(it) } }, modifier = modifier) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val needed = measurables.maxOfOrNull { it.minIntrinsicWidth(Constraints.Infinity) } ?: 0
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else (maxOf(minCellWidth.roundToPx(), needed) + gap) * measurables.size
        fun cell(columns: Int) = ((width - gap * (columns - 1)) / columns).coerceAtLeast(0)
        var columns = adaptiveColumns(width.toDp(), minCellWidth, spacing).coerceIn(1, measurables.size.coerceAtLeast(1))
        while (columns > 1 && cell(columns) < needed) columns--
        val cell = cell(columns)
        val rows = measurables.chunked(columns).map { row ->
            val height = row.maxOf { it.minIntrinsicHeight(cell) }
            row.map { it.measure(Constraints.fixed(cell, height)) }
        }
        val total = rows.sumOf { it.first().height } + gap * (rows.size - 1).coerceAtLeast(0)
        layout(width, total.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var y = 0
            for (row in rows) {
                row.forEachIndexed { column, tile -> tile.placeRelative(column * (cell + gap), y) }
                y += row.first().height + gap
            }
        }
    }
}

/** For a picture that takes the width it is given: its natural size asks for none, so it never widens a cell of [TileGrid]. */
internal fun Modifier.asksForNoWidth(): Modifier = this then AsksForNoWidth

private object AsksForNoWidth : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int = 0
}
