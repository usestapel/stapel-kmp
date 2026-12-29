package stapel.categories.ui.internal

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Wide enough to be seen over a chip, narrow enough to leave the one under it readable. */
private val FadeWidth = 32.dp

/** Scrolls a row sideways; an edge with more behind it fades out, so the row does not look cut off. */
@Composable
internal fun Modifier.scrollsSideways(): Modifier {
    val scroll = rememberScrollState()
    return graphicsLayer { compositingStrategy = if (scroll.canScrollForward || scroll.canScrollBackward) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
        .drawWithContent {
            drawContent()
            val ltr = layoutDirection == LayoutDirection.Ltr
            if (if (ltr) scroll.canScrollBackward else scroll.canScrollForward) fade(left = true)
            if (if (ltr) scroll.canScrollForward else scroll.canScrollBackward) fade(left = false)
        }
        .horizontalScroll(scroll)
}

@Suppress("StapelRawColor") // a mask: only its alpha is used, no colour of it is drawn
private fun ContentDrawScope.fade(left: Boolean) {
    val width = FadeWidth.toPx().coerceAtMost(size.width / 2)
    val from = if (left) 0f else size.width - width
    val colors = listOf(Color.Transparent, Color.Black)
    drawRect(
        Brush.horizontalGradient(if (left) colors else colors.reversed(), startX = from, endX = from + width),
        topLeft = Offset(from, 0f), size = Size(width, size.height), blendMode = BlendMode.DstIn,
    )
}
