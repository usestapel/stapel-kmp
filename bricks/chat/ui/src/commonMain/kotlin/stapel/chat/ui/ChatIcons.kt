package stapel.chat.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.ui.StapelIcon
import stapel.ui.StapelTheme

/**
 * The neutral icon ids the chat draws that the default set does not (`send`, `reply`, `check-double`,
 * …). An app's icon set that draws one of these ids wins; otherwise the chat's own outline glyph
 * (24-unit grid, 2-unit round stroke, the default set's style) is drawn.
 */
public object ChatIconIds {
    /** Send (an arrow up). */
    public val Send: StapelIcon = StapelIcon("send")

    /** Reply (a curved arrow back). */
    public val Reply: StapelIcon = StapelIcon("reply", autoMirror = true)

    /** One tick: sent. */
    public val Check: StapelIcon = StapelIcon("check")

    /** Two ticks: read by everyone. */
    public val CheckDouble: StapelIcon = StapelIcon("check-double")

    /** Down to the latest message. */
    public val ArrowDown: StapelIcon = StapelIcon("chevron-down")

    /** A refused send. */
    public val Alert: StapelIcon = StapelIcon("alert-circle")

    /** Cancel a reply or an edit. */
    public val Close: StapelIcon = StapelIcon("close")

    /** Editing. */
    public val Edit: StapelIcon = StapelIcon("edit")

    /** Attach pictures (a paper clip). */
    public val Attach: StapelIcon = StapelIcon("attach")
}

private fun glyph(name: String, mirrored: Boolean = false, block: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).path(
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = block,
    ).build()

private val SendGlyph: ImageVector = glyph("send") {
    moveTo(12f, 19f); lineTo(12f, 5f)
    moveTo(6f, 11f); lineTo(12f, 5f); lineTo(18f, 11f)
}

private val ReplyGlyph: ImageVector = glyph("reply", mirrored = true) {
    moveTo(9f, 14f); lineTo(4f, 9f); lineTo(9f, 4f)
    moveTo(4f, 9f); lineTo(14.5f, 9f)
    curveTo(17.5f, 9f, 20f, 11.5f, 20f, 14.5f)
    lineTo(20f, 20f)
}

private val CheckDoubleGlyph: ImageVector = glyph("check-double") {
    moveTo(2f, 12.5f); lineTo(7f, 17.5f); lineTo(17f, 7.5f)
    moveTo(12.5f, 16f); lineTo(14f, 17.5f); lineTo(23f, 8.5f)
}

private val EditGlyph: ImageVector = glyph("edit") {
    moveTo(16.5f, 3.5f); lineTo(20.5f, 7.5f); lineTo(8f, 20f); lineTo(4f, 20f); lineTo(4f, 16f); close()
    moveTo(14f, 6f); lineTo(18f, 10f)
}

private val AttachGlyph: ImageVector = glyph("attach") {
    moveTo(21f, 11.5f); lineTo(12.5f, 20f)
    curveTo(10.3f, 22.2f, 6.8f, 22.2f, 4.6f, 20f)
    curveTo(2.4f, 17.8f, 2.4f, 14.3f, 4.6f, 12.1f)
    lineTo(13.1f, 3.6f)
    curveTo(14.6f, 2.1f, 16.9f, 2.1f, 18.4f, 3.6f)
    curveTo(19.9f, 5.1f, 19.9f, 7.4f, 18.4f, 8.9f)
    lineTo(9.9f, 17.4f)
    curveTo(9.2f, 18.1f, 8f, 18.1f, 7.3f, 17.4f)
    curveTo(6.6f, 16.7f, 6.6f, 15.5f, 7.3f, 14.8f)
    lineTo(15.1f, 7f)
}

private val OWN: Map<String, ImageVector> = mapOf(
    "send" to SendGlyph,
    "reply" to ReplyGlyph,
    "check-double" to CheckDoubleGlyph,
    "edit" to EditGlyph,
    "attach" to AttachGlyph,
)

/** The glyph ids the chat draws itself when the theme's set does not (for coverage tests). */
public val ChatIconIdsDrawn: Set<String> get() = OWN.keys

/** The vector for [icon]: the theme's set, else the chat's own glyph, else the default set's (`check`, `close`, …). */
@Composable
internal fun chatIconVector(icon: StapelIcon): ImageVector =
    StapelTheme.icons.resolve(icon.id) ?: OWN[icon.id] ?: stapel.ui.stapelIconVector(icon)

/** A chat glyph tinted [tint]; decorative unless [contentDescription] is given. */
@Composable
internal fun ChatGlyph(icon: StapelIcon, tint: Color, modifier: Modifier = Modifier, size: Dp = 24.dp, contentDescription: String? = null) {
    Image(rememberVectorPainter(chatIconVector(icon)), contentDescription, modifier.size(size), colorFilter = ColorFilter.tint(tint))
}
