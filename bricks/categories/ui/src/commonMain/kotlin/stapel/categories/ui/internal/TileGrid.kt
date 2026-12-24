package stapel.categories.ui.internal

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import stapel.ui.adaptiveColumns

/** `AdaptiveGrid` whose cells are all as tall as the tallest of their row, so tiles with a background end on one line. */
@Composable
internal fun <T> TileGrid(items: List<T>, minCellWidth: Dp, spacing: Dp, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    Layout(content = { items.forEach { content(it) } }, modifier = modifier) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else (minCellWidth.roundToPx() + gap) * measurables.size
        val columns = adaptiveColumns(width.toDp(), minCellWidth, spacing).coerceIn(1, measurables.size.coerceAtLeast(1))
        val cell = ((width - gap * (columns - 1)) / columns).coerceAtLeast(0)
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
