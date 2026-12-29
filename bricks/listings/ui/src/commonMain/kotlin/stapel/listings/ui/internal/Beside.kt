package stapel.listings.ui.internal

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import stapel.listings.ui.MAIN_SHARE

/**
 * Two columns of a page that scrolls. [side] stays in sight while [main] scrolls by it: it stops under [top], or, when
 * it is taller than the room between [top] and [bottom], once its end has come into sight. It never leaves the columns.
 *
 * @param top where the free part of the window begins, from the window's top.
 * @param bottom where it ends, from the window's top.
 */
@Composable
internal fun Beside(top: Dp, bottom: Dp, gap: Dp, main: @Composable () -> Unit, side: @Composable () -> Unit) {
    Layout(contents = listOf(main, side), modifier = Modifier.fillMaxWidth()) { (mains, sides), constraints ->
        val space = gap.roundToPx()
        val left = ((constraints.maxWidth - space) * MAIN_SHARE).toInt()
        val wider = mains.map { it.measure(Constraints(minWidth = left, maxWidth = left)) }
        val right = constraints.maxWidth - space - left
        val other = sides.map { it.measure(Constraints(minWidth = right, maxWidth = right)) }
        val sideHeight = other.maxOfOrNull { it.height } ?: 0
        val height = maxOf(wider.maxOfOrNull { it.height } ?: 0, sideHeight)
        layout(constraints.maxWidth, height) {
            // Read while placing: the columns are placed again as the page scrolls, without being measured or composed again.
            val y = coordinates?.positionInRoot()?.y?.toInt() ?: 0
            val stop = minOf(top.roundToPx(), bottom.roundToPx() - sideHeight)
            wider.forEach { it.placeRelative(0, 0) }
            other.forEach { it.placeRelative(left + space, stuckAt(y, stop, height - sideHeight)) }
        }
    }
}

/** How far down its columns, at [y] in the window, a side that stops at [stop] stands, with [room] to go. */
internal fun stuckAt(y: Int, stop: Int, room: Int): Int = (stop - y).coerceIn(0, room)
