package stapel.ui.skin

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Dp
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
 * The column a skin draws a dialog in: [header], [content], [DialogSpec.footer] and [DialogSpec.actions],
 * [gap] apart (a part that draws nothing takes no gap). Everything but the content is measured first, and
 * the content gets the height that is left, so the buttons stay on screen; with [DialogSpec.scrollContent]
 * it scrolls in that room. [button] draws one action through the skin.
 */
@Composable
public fun DialogColumn(
    spec: DialogSpec,
    gap: Dp,
    button: @Composable (ButtonSpec, Modifier) -> Unit,
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val body: @Composable () -> Unit = {
        Column(
            if (spec.scrollContent) Modifier.verticalScroll(rememberScrollState()) else Modifier,
            verticalArrangement = Arrangement.spacedBy(gap),
        ) { content() }
    }
    val footer: @Composable () -> Unit = {
        spec.footer?.let { footer ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2, Alignment.End)) { footer() }
        }
    }
    Layout(listOf(header, body, footer, { DialogActions(spec, button) }), modifier) { (heads, bodies, feet, buttons), constraints ->
        val space = gap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        var taken = 0
        fun measure(parts: List<Measurable>, unbounded: Int = Constraints.Infinity): List<Placeable> = parts.map { part ->
            val room = if (loose.hasBoundedHeight) (loose.maxHeight - taken).coerceAtLeast(0) else unbounded
            part.measure(loose.copy(maxHeight = room)).also { if (it.height > 0) taken += it.height + space }
        }
        val top = measure(heads)
        val bottom = measure(feet) + measure(buttons)
        // A scroll refuses an unbounded height; a measurement of the dialog's natural size asks with one.
        val middle = measure(bodies, if (spec.scrollContent) UNBOUNDED_SCROLL else Constraints.Infinity)
        val placed = top + middle + bottom
        val drawn = placed.filter { it.height > 0 }
        val width = constraints.constrainWidth(placed.maxOfOrNull { it.width } ?: 0)
        val height = constraints.constrainHeight(drawn.sumOf { it.height } + space * (drawn.size - 1).coerceAtLeast(0))
        layout(width, height) {
            var y = 0
            for (part in placed) {
                part.placeRelative(0, y)
                if (part.height > 0) y += part.height + space
            }
        }
    }
}

/** The height a scrolling body is offered when the dialog itself is measured without a bound. */
private const val UNBOUNDED_SCROLL = 1 shl 17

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
 * [DialogSpec.actions] laid out by [DialogSpec.actionsLayout] ([drawnActions]): a row at the end, or a
 * column of full-width buttons. A row the buttons do not fit in at their full label width (a narrow screen, a
 * large font, long words) becomes that column, the main action on top. [button] draws one action through the
 * skin; one that subcomposes (`BoxWithConstraints`) throws in a row, which asks for its intrinsic width. Draws nothing without
 * actions.
 */
@Composable
public fun DialogActions(spec: DialogSpec, button: @Composable (ButtonSpec, Modifier) -> Unit) {
    if (spec.actions.isEmpty()) return
    when (spec.actionsLayout) {
        DialogActionsLayout.End -> RowOrColumn(StapelTheme.spacing.s2) {
            // Each fills the width it is measured with: its label's in the row, the dialog's in the column.
            spec.drawnActions.forEach { button(it.filling(), Modifier) }
        }
        DialogActionsLayout.Stacked -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            spec.drawnActions.forEach { button(it, Modifier.fillMaxWidth()) }
        }
    }
}

/** [content] in one row at the end, each part at its natural width; as a full-width column, last part on top, when the row does not fit. */
@Composable
private fun RowOrColumn(gap: Dp, content: @Composable () -> Unit) {
    Layout(content) { parts, constraints ->
        val space = gap.roundToPx()
        val widths = parts.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val row = widths.sum() + space * (parts.size - 1).coerceAtLeast(0)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.constrainWidth(row)
        val fits = row <= width
        val placed = parts.mapIndexed { i, part ->
            val own = if (fits) widths[i] else width
            part.measure(Constraints(minWidth = own, maxWidth = own, maxHeight = constraints.maxHeight))
        }
        val height = if (fits) placed.maxOfOrNull { it.height } ?: 0 else placed.sumOf { it.height } + space * (placed.size - 1).coerceAtLeast(0)
        layout(width, constraints.constrainHeight(height)) {
            if (fits) {
                var x = width - row
                for (part in placed) {
                    part.placeRelative(x, 0)
                    x += part.width + space
                }
            } else {
                var y = 0
                for (part in placed.asReversed()) {
                    part.placeRelative(0, y)
                    y += part.height + space
                }
            }
        }
    }
}
