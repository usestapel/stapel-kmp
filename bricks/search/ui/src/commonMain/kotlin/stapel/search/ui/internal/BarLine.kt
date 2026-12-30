package stapel.search.ui.internal

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import stapel.search.ui.FieldHeight
import stapel.ui.StapelTheme
import stapel.ui.skin.LocalStapelTopChromeInset

/** What a bar floating over the page keeps free under its line. */
private val LineMargin = 6.dp

/** The line is as tall as the bar's buttons. */
@Composable
private fun lineHeight(): Dp = maxOf(StapelTheme.layout.minTouchTarget, FieldHeight)

/** Where the page's first line starts: under the floating bar, or in its line when the page shares it. */
@Composable
internal fun barLineTop(shared: Boolean): Dp {
    val inset = LocalStapelTopChromeInset.current
    return if (shared) (inset - lineHeight() - LineMargin).coerceAtLeast(0.dp) else inset
}

/** The room of a [BarLine] drawn elsewhere. */
@Composable
internal fun BarLineRoom() {
    Spacer(Modifier.height(lineHeight()))
}

/** A field in the line of the bar over the page, [start] away from its edge: the room of the bar's back button. */
@Composable
internal fun BarLine(start: Dp, field: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().height(lineHeight()).padding(start = start), contentAlignment = Alignment.Center) { field() }
}
