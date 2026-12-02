package stapel.image.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import stapel.image.OrientationMatrix
import stapel.image.edit.DrawOp
import stapel.image.edit.EditColor
import stapel.image.edit.ImageEdit
import stapel.image.edit.PathSegment
import stapel.image.edit.drawOps
import stapel.image.edit.scaleMatrix
import stapel.image.edit.sourceToFrame
import stapel.image.edit.then
import stapel.image.edit.translateMatrix

/** [this] colour as a Compose colour. */
public fun EditColor.toColor(): Color = Color(argb)

/** An affine map as a Compose [Matrix]. */
internal fun OrientationMatrix.toComposeMatrix(): Matrix = Matrix().apply {
    this[0, 0] = a.toFloat()
    this[0, 1] = b.toFloat()
    this[1, 0] = c.toFloat()
    this[1, 1] = d.toFloat()
    this[3, 0] = tx.toFloat()
    this[3, 1] = ty.toFloat()
}

/**
 * The text measurer marks are measured with: density 1 and font scale 1, so a label's size is pixels
 * of the drawing (screen pixels in the preview, output pixels in a test render), never scaled by the
 * reader's font size — a mark points at a spot of the picture, it is not UI text.
 */
@Composable
public fun rememberMarkTextMeasurer(): TextMeasurer {
    val resolver = LocalFontFamilyResolver.current
    return remember(resolver) { TextMeasurer(resolver, Density(1f, 1f), LayoutDirection.Ltr) }
}

/**
 * Executes [ops] (stapel-image's [drawOps], the same list the platform exporters execute): strokes
 * with round caps and joins; each text line outline first, fill over it, the platform's sans-serif in
 * bold, starting at the op's x on its baseline.
 */
public fun DrawScope.drawMarks(ops: List<DrawOp>, textMeasurer: TextMeasurer) {
    for (op in ops) {
        when (op) {
            is DrawOp.Stroke -> drawPath(
                path = op.path.toPath(),
                color = op.color.toColor(),
                style = Stroke(width = op.width, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            is DrawOp.TextLine -> {
                val style = TextStyle(fontSize = op.size.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.SansSerif)
                val layout = textMeasurer.measure(op.text, style, overflow = TextOverflow.Visible, softWrap = false, maxLines = 1)
                val topLeft = Offset(op.x, op.baseline - layout.firstBaseline)
                drawText(layout, color = op.outline.toColor(), topLeft = topLeft, drawStyle = Stroke(width = op.outlineWidth, join = StrokeJoin.Round))
                drawText(layout, color = op.color.toColor(), topLeft = topLeft, drawStyle = Fill)
            }
        }
    }
}

internal fun List<PathSegment>.toPath(): Path = Path().also { p ->
    for (s in this) {
        when (s) {
            is PathSegment.MoveTo -> p.moveTo(s.x, s.y)
            is PathSegment.LineTo -> p.lineTo(s.x, s.y)
            is PathSegment.QuadTo -> p.quadraticTo(s.cx, s.cy, s.x, s.y)
            PathSegment.Close -> p.close()
        }
    }
}

/**
 * Draws the edited picture: [picture] (an upright copy of the source at any resolution) through the
 * edit's turns and mirror, the frame rectangle [region]
 * with its top-left at ([left], [top]), [scale] screen pixels per frame pixel, clipped to it, then the
 * marks of [edit] (plus [extra], a stroke in progress; none when [marks] is false) over it. This is the
 * map and the op list the exporters use, so the preview and the exported file cannot drift.
 */
public fun DrawScope.drawEdited(
    picture: ImageBitmap,
    edit: ImageEdit,
    region: stapel.image.edit.EditRect,
    left: Float,
    top: Float,
    scale: Float,
    textMeasurer: TextMeasurer,
    extra: List<stapel.image.edit.EditShape> = emptyList(),
    marks: Boolean = true,
) {
    val copyToSource = scaleMatrix(edit.source.width.toDouble() / picture.width, edit.source.height.toDouble() / picture.height)
    val toScreen = copyToSource
        .then(edit.sourceToFrame())
        .then(translateMatrix(-region.x.toDouble(), -region.y.toDouble()))
        .then(scaleMatrix(scale.toDouble(), scale.toDouble()))
        .then(translateMatrix(left.toDouble(), top.toDouble()))
    // Only the region shows: the rest of the frame (and any mark reaching into it) is cut, like the export.
    clipRect(left, top, left + region.width * scale, top + region.height * scale) {
        withTransform({ transform(toScreen.toComposeMatrix()) }) {
            drawImage(
                image = picture,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(picture.width, picture.height),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(picture.width, picture.height),
                filterQuality = FilterQuality.Medium,
            )
        }
        if (marks) {
            val ops = drawOps(edit.shapes + extra, region.x, region.y, scale, scale)
            withTransform({ translate(left, top) }) { drawMarks(ops, textMeasurer) }
        }
    }
}
