package stapel.ui.skin

import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import stapel.ui.StapelTheme
import stapel.ui.stapelIconVector

// The parts of a dialog every skin lays out the same way (hero header, actions), so two skins cannot
// drift; a skin passes its own title text and buttons.

/** True when the dialog draws the hero header ([DialogSpec.icon] or a centred header) instead of the plain title row. */
public val DialogSpec.hasHero: Boolean get() = icon != null || headerAlignment == DialogHeaderAlignment.Center

/** Room kept clear for the dismiss affordance beside a hero header's title. */
private val DISMISS_ROOM = 48.dp

/**
 * The hero header of [spec]: the glyph's disc and the title, centred or at the start
 * ([DialogSpec.headerAlignment]), the dismiss affordance ([close], when dismissible) at the top end.
 * [title] draws the title text with the given alignment and modifier (the skin's style; a heading).
 */
@Composable
public fun DialogHeroHeader(
    spec: DialogSpec,
    close: @Composable (Modifier) -> Unit,
    title: @Composable (text: String, align: TextAlign, modifier: Modifier) -> Unit,
) {
    val center = spec.headerAlignment == DialogHeaderAlignment.Center
    Box(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = if (center) Alignment.CenterHorizontally else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3),
        ) {
            spec.icon?.let { DialogIconDisc(it) }
            spec.title?.let { text ->
                val room = if (spec.dismissible) DISMISS_ROOM else 0.dp
                val pad = if (center) Modifier.padding(horizontal = room) else Modifier.padding(end = room)
                title(text, if (center) TextAlign.Center else TextAlign.Start, pad)
            }
        }
        if (spec.dismissible) Box(Modifier.align(Alignment.TopEnd)) { close(Modifier) }
    }
}

/**
 * [gap] above a part of a dialog, or nothing while the part draws nothing: a skin stacks its parts with this
 * in place of a column's own spacing, which would also space an empty scrolling body.
 */
public fun Modifier.dialogGapAbove(gap: Dp): Modifier = layout { measurable, constraints ->
    val px = gap.roundToPx()
    val placeable = measurable.measure(constraints.offset(vertical = -px))
    val top = if (placeable.height > 0) px else 0
    layout(placeable.width, placeable.height + top) { placeable.place(0, top) }
}

/** The hero glyph on its disc (64 dp, glyph 32 dp): decorative, no accessible name. */
@Composable
public fun DialogIconDisc(icon: DialogIcon, modifier: Modifier = Modifier) {
    val colors = StapelTheme.colors
    val tone = icon.tone?.let { colors.status(it) }
    val fill = tone?.bg ?: colors.brandSubtle
    val tint = tone?.base ?: colors.brand
    Box(
        modifier.size(64.dp).background(fill, StapelTheme.shapes.full).optionalTestTag(icon.testTag),
        contentAlignment = Alignment.Center,
    ) {
        Image(rememberVectorPainter(stapelIconVector(icon.icon)), contentDescription = null, modifier = Modifier.size(32.dp), colorFilter = ColorFilter.tint(tint))
    }
}

/**
 * [DialogSpec.actions] laid out by [DialogSpec.actionsLayout] ([drawnActions]): a row at the end or a
 * column of full-width buttons. [button] draws one action through the skin. Draws nothing without actions.
 */
@Composable
public fun DialogActions(spec: DialogSpec, button: @Composable (ButtonSpec, Modifier) -> Unit) {
    if (spec.actions.isEmpty()) return
    when (spec.actionsLayout) {
        DialogActionsLayout.End -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2, Alignment.End)) {
            spec.drawnActions.forEach { button(it, Modifier) }
        }
        DialogActionsLayout.Stacked -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            spec.drawnActions.forEach { button(it, Modifier.fillMaxWidth()) }
        }
    }
}
