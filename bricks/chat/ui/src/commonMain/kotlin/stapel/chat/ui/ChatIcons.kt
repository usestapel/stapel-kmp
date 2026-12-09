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

    /** Record a voice message (a microphone). */
    public val Mic: StapelIcon = StapelIcon("mic")

    /** Play a voice message (a filled triangle, pointing to the end). */
    public val Play: StapelIcon = StapelIcon("play", autoMirror = true)

    /** Pause a voice message (two filled bars). */
    public val Pause: StapelIcon = StapelIcon("pause")

    /** Delete a voice draft (a bin). */
    public val Trash: StapelIcon = StapelIcon("trash")
}

/** The ink every glyph path is built with; the glyph is always drawn through a theme-role tint, so only its opacity matters. */
@Suppress("StapelRawColor") // a vector path needs some paint outside composition; the draw replaces it with a theme role
private val GlyphInk: SolidColor = SolidColor(Color.Black)

private fun glyph(name: String, mirrored: Boolean = false, block: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).path(
        fill = null,
        stroke = GlyphInk,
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

private fun solid(name: String, mirrored: Boolean = false, block: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).path(fill = GlyphInk, pathBuilder = block).build()

private val MicGlyph: ImageVector = glyph("mic") {
    moveTo(12f, 3f)
    curveTo(10.3f, 3f, 9f, 4.3f, 9f, 6f); lineTo(9f, 12f)
    curveTo(9f, 13.7f, 10.3f, 15f, 12f, 15f)
    curveTo(13.7f, 15f, 15f, 13.7f, 15f, 12f); lineTo(15f, 6f)
    curveTo(15f, 4.3f, 13.7f, 3f, 12f, 3f); close()
    moveTo(5.5f, 11f)
    curveTo(5.5f, 14.6f, 8.4f, 17.5f, 12f, 17.5f)
    curveTo(15.6f, 17.5f, 18.5f, 14.6f, 18.5f, 11f)
    moveTo(12f, 17.5f); lineTo(12f, 21f)
}

private val PlayGlyph: ImageVector = solid("play", mirrored = true) {
    moveTo(8f, 5.2f); lineTo(8f, 18.8f)
    curveTo(8f, 19.6f, 8.9f, 20.1f, 9.6f, 19.6f)
    lineTo(19.4f, 12.8f)
    curveTo(20f, 12.4f, 20f, 11.6f, 19.4f, 11.2f)
    lineTo(9.6f, 4.4f)
    curveTo(8.9f, 3.9f, 8f, 4.4f, 8f, 5.2f); close()
}

private val PauseGlyph: ImageVector = solid("pause") {
    moveTo(7f, 5f); lineTo(10f, 5f); lineTo(10f, 19f); lineTo(7f, 19f); close()
    moveTo(14f, 5f); lineTo(17f, 5f); lineTo(17f, 19f); lineTo(14f, 19f); close()
}

private val TrashGlyph: ImageVector = glyph("trash") {
    moveTo(4f, 7f); lineTo(20f, 7f)
    moveTo(9f, 7f); lineTo(9f, 4f); lineTo(15f, 4f); lineTo(15f, 7f)
    moveTo(6f, 7f); lineTo(7f, 20f); lineTo(17f, 20f); lineTo(18f, 7f)
    moveTo(10f, 11f); lineTo(10f, 16f)
    moveTo(14f, 11f); lineTo(14f, 16f)
}

private val OWN: Map<String, ImageVector> = mapOf(
    "mic" to MicGlyph,
    "play" to PlayGlyph,
    "pause" to PauseGlyph,
    "trash" to TrashGlyph,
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
