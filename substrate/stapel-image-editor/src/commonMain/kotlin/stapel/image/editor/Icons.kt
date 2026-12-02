package stapel.image.editor

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import stapel.ui.StapelIcon
import stapel.ui.StapelIconSet

/** The icon ids the editor draws ([ImageEditorIcons] draws them unless the theme's set does). */
public object ImageEditorIconIds {
    /** Freehand. */
    public val Pencil: StapelIcon = StapelIcon("pencil")

    /** Arrow tool. */
    public val Arrow: StapelIcon = StapelIcon("arrow-up-right")

    /** Line tool. */
    public val Line: StapelIcon = StapelIcon("line")

    /** Rectangle tool. */
    public val Rect: StapelIcon = StapelIcon("square")

    /** Text tool. */
    public val Text: StapelIcon = StapelIcon("type")

    /** Undo. */
    public val Undo: StapelIcon = StapelIcon("undo", autoMirror = true)

    /** Redo. */
    public val Redo: StapelIcon = StapelIcon("redo", autoMirror = true)

    /** Rotate counter-clockwise. */
    public val RotateLeft: StapelIcon = StapelIcon("rotate-ccw")

    /** Rotate clockwise. */
    public val RotateRight: StapelIcon = StapelIcon("rotate-cw")

    /** Flip left to right. */
    public val FlipHorizontal: StapelIcon = StapelIcon("flip-horizontal")

    /** Flip top to bottom. */
    public val FlipVertical: StapelIcon = StapelIcon("flip-vertical")

    /** Crop. */
    public val Crop: StapelIcon = StapelIcon("crop")

    /** Back to the original. */
    public val Reset: StapelIcon = StapelIcon("rotate-reset")
}

private fun glyph(name: String, block: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.75f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
        .build()

private val GLYPHS: Map<String, ImageVector> by lazy {
    mapOf(
        "pencil" to glyph("pencil") {
            moveTo(4f, 20f); lineTo(8f, 19f); lineTo(19f, 8f); lineTo(16f, 5f); lineTo(5f, 16f); close()
            moveTo(14f, 7f); lineTo(17f, 10f)
        },
        "arrow-up-right" to glyph("arrow-up-right") {
            moveTo(5f, 19f); lineTo(19f, 5f)
            moveTo(10f, 5f); lineTo(19f, 5f); lineTo(19f, 14f)
        },
        "line" to glyph("line") { moveTo(5f, 19f); lineTo(19f, 5f) },
        "square" to glyph("square") { moveTo(4f, 6f); lineTo(20f, 6f); lineTo(20f, 18f); lineTo(4f, 18f); close() },
        "type" to glyph("type") {
            moveTo(5f, 7f); lineTo(5f, 5f); lineTo(19f, 5f); lineTo(19f, 7f)
            moveTo(12f, 5f); lineTo(12f, 19f)
            moveTo(9f, 19f); lineTo(15f, 19f)
        },
        "undo" to glyph("undo") {
            moveTo(9f, 14f); lineTo(4f, 9f); lineTo(9f, 4f)
            moveTo(4f, 9f); lineTo(14.5f, 9f)
            arcTo(5.5f, 5.5f, 0f, false, true, 14.5f, 20f)
            lineTo(11f, 20f)
        },
        "redo" to glyph("redo") {
            moveTo(15f, 14f); lineTo(20f, 9f); lineTo(15f, 4f)
            moveTo(20f, 9f); lineTo(9.5f, 9f)
            arcTo(5.5f, 5.5f, 0f, false, false, 9.5f, 20f)
            lineTo(13f, 20f)
        },
        "rotate-ccw" to glyph("rotate-ccw") {
            moveTo(3f, 4f); lineTo(3f, 10f); lineTo(9f, 10f)
            moveTo(3.5f, 10f)
            arcTo(8.5f, 8.5f, 0f, true, true, 5.5f, 17.5f)
        },
        "rotate-cw" to glyph("rotate-cw") {
            moveTo(21f, 4f); lineTo(21f, 10f); lineTo(15f, 10f)
            moveTo(20.5f, 10f)
            arcTo(8.5f, 8.5f, 0f, true, false, 18.5f, 17.5f)
        },
        "flip-horizontal" to glyph("flip-horizontal") {
            moveTo(12f, 3f); lineTo(12f, 21f)
            moveTo(9f, 7f); lineTo(4f, 17f); lineTo(9f, 17f); close()
            moveTo(15f, 7f); lineTo(20f, 17f); lineTo(15f, 17f); close()
        },
        "flip-vertical" to glyph("flip-vertical") {
            moveTo(3f, 12f); lineTo(21f, 12f)
            moveTo(7f, 9f); lineTo(17f, 4f); lineTo(17f, 9f); close()
            moveTo(7f, 15f); lineTo(17f, 20f); lineTo(17f, 15f); close()
        },
        "crop" to glyph("crop") {
            moveTo(6f, 2f); lineTo(6f, 18f); lineTo(22f, 18f)
            moveTo(2f, 6f); lineTo(18f, 6f); lineTo(18f, 22f)
        },
        "rotate-reset" to glyph("rotate-reset") {
            moveTo(3f, 12f)
            arcTo(9f, 9f, 0f, true, false, 6f, 5.3f)
            moveTo(3f, 3f); lineTo(3f, 8f); lineTo(8f, 8f)
        },
    )
}

/**
 * The editor's glyphs (24 × 24 strokes, 1.75 wide, round caps, like stapel-ui's set). The editor
 * resolves icons through the theme's set first, so a project set that draws these ids wins.
 */
public val ImageEditorIcons: StapelIconSet = object : StapelIconSet {
    @Composable
    override fun resolve(id: String): ImageVector? = GLYPHS[id]
}
