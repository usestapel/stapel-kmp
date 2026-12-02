package stapel.image.edit

import stapel.image.OrientationMatrix
import stapel.image.PixelSize

/** The identity map. */
public val IdentityMatrix: OrientationMatrix = OrientationMatrix(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

/** This map followed by [next]: `next(this(p))`. */
public fun OrientationMatrix.then(next: OrientationMatrix): OrientationMatrix = OrientationMatrix(
    a = next.a * a + next.c * b,
    b = next.b * a + next.d * b,
    c = next.a * c + next.c * d,
    d = next.b * c + next.d * d,
    tx = next.a * tx + next.c * ty + next.tx,
    ty = next.b * tx + next.d * ty + next.ty,
)

/** A scale by ([sx], [sy]). */
public fun scaleMatrix(sx: Double, sy: Double): OrientationMatrix = OrientationMatrix(sx, 0.0, 0.0, sy, 0.0, 0.0)

/** A translation by ([dx], [dy]). */
public fun translateMatrix(dx: Double, dy: Double): OrientationMatrix = OrientationMatrix(1.0, 0.0, 0.0, 1.0, dx, dy)

/** A quarter turn clockwise of a picture [height] pixels high: `(x, y) → (height − y, x)`. */
public fun quarterTurnMatrix(height: Int): OrientationMatrix = OrientationMatrix(0.0, 1.0, -1.0, 0.0, height.toDouble(), 0.0)

/** A left-to-right mirror of a picture [width] pixels wide: `(x, y) → (width − x, y)`. */
public fun mirrorMatrix(width: Int): OrientationMatrix = OrientationMatrix(-1.0, 0.0, 0.0, 1.0, width.toDouble(), 0.0)

/** The map from upright source pixels (full resolution) onto the frame: the turns, then the mirror. */
public fun ImageEdit.sourceToFrame(): OrientationMatrix {
    var m = IdentityMatrix
    var size = source
    repeat(quarterTurns) {
        m = m.then(quarterTurnMatrix(size.height))
        size = size.swapped()
    }
    if (mirrored) m = m.then(mirrorMatrix(size.width))
    return m
}

private fun EditPoint.map(m: OrientationMatrix): EditPoint {
    val (x2, y2) = m.apply(x.toDouble(), y.toDouble())
    return EditPoint(x2.toFloat(), y2.toFloat())
}

private fun EditRect.map(m: OrientationMatrix): EditRect {
    val a = EditPoint(x, y).map(m)
    val b = EditPoint(right, bottom).map(m)
    return rectBetween(a, b)
}

/**
 * This shape with every coordinate moved by [m] (an axis-aligned map: turns, mirrors, translations).
 * Sizes, widths and text stay as they are: a label stays horizontal and readable, only its anchor —
 * the top-left of its box — follows the picture.
 */
public fun EditShape.mapped(m: OrientationMatrix): EditShape = when (this) {
    is EditShape.Pencil -> copy(points = points.map { it.map(m) })
    is EditShape.Line -> copy(from = from.map(m), to = to.map(m))
    is EditShape.Arrow -> copy(from = from.map(m), to = to.map(m))
    is EditShape.Rect -> copy(rect = rect.map(m))
    is EditShape.Text -> copy(at = at.map(m))
    is EditShape.Unknown -> this
}

/**
 * The edit after turning the picture a quarter clockwise: shapes and crop follow the frame. On a
 * mirrored edit the stored turn count goes the other way (a turn over a mirror equals the mirror over
 * the opposite turn).
 */
public fun ImageEdit.rotatedClockwise(): ImageEdit {
    val m = quarterTurnMatrix(frame.height)
    return copy(
        shapes = shapes.map { it.mapped(m) },
        crop = crop?.map(m),
        quarterTurns = (quarterTurns + if (mirrored) 3 else 1) % 4,
    )
}

/** The edit after turning the picture a quarter counter-clockwise (three clockwise turns). */
public fun ImageEdit.rotatedCounterClockwise(): ImageEdit = rotatedClockwise().rotatedClockwise().rotatedClockwise()

/** The edit after flipping the picture left to right. Labels are not mirrored (mirrored text cannot be read). */
public fun ImageEdit.mirroredHorizontally(): ImageEdit {
    val m = mirrorMatrix(frame.width)
    return copy(shapes = shapes.map { it.mapped(m) }, crop = crop?.map(m), mirrored = !mirrored)
}

/** The edit after flipping the picture top to bottom: a left-to-right flip and half a turn. */
public fun ImageEdit.mirroredVertically(): ImageEdit = mirroredHorizontally().rotatedClockwise().rotatedClockwise()

/** One step of a stroke's outline. */
public sealed interface PathSegment {
    /**
     * Start a subpath.
     *
     * @property x target x.
     * @property y target y.
     */
    public data class MoveTo(val x: Float, val y: Float) : PathSegment

    /**
     * A straight segment.
     *
     * @property x target x.
     * @property y target y.
     */
    public data class LineTo(val x: Float, val y: Float) : PathSegment

    /**
     * A quadratic Bézier segment.
     *
     * @property cx control x.
     * @property cy control y.
     * @property x target x.
     * @property y target y.
     */
    public data class QuadTo(val cx: Float, val cy: Float, val x: Float, val y: Float) : PathSegment

    /** Close the subpath. */
    public data object Close : PathSegment
}

/** One drawing instruction, in output pixels; every implementation executes the same list. */
public sealed interface DrawOp {
    /**
     * Stroke [path] [width] wide in [color] with round caps and round joins, anti-aliased.
     *
     * @property path the outline.
     * @property color stroke colour.
     * @property width stroke width.
     */
    public data class Stroke(val path: List<PathSegment>, val color: EditColor, val width: Float) : DrawOp

    /**
     * One line of a label: stroke the glyph outlines [outlineWidth] wide in [outline] (round joins),
     * then fill them in [color]. The text starts at [x] (left edge, for any script) on [baseline].
     *
     * @property text the line.
     * @property x left edge.
     * @property baseline baseline y.
     * @property size font size.
     * @property color fill colour.
     * @property outline outline colour.
     * @property outlineWidth outline stroke width.
     */
    public data class TextLine(
        val text: String,
        val x: Float,
        val baseline: Float,
        val size: Float,
        val color: EditColor,
        val outline: EditColor,
        val outlineWidth: Float,
    ) : DrawOp
}

/**
 * A pencil stroke as a smooth curve: quadratic segments through the midpoints of the recorded
 * points, each point a control point, ending with a straight segment to the last point. Two points
 * are a straight line. A finger samples too coarsely for a raw polyline: it would show corners.
 */
public fun pencilPath(points: List<EditPoint>): List<PathSegment> {
    if (points.isEmpty()) return emptyList()
    val out = mutableListOf<PathSegment>(PathSegment.MoveTo(points[0].x, points[0].y))
    if (points.size == 1) return out
    for (i in 1 until points.size - 1) {
        val c = points[i]
        val n = points[i + 1]
        out += PathSegment.QuadTo(c.x, c.y, (c.x + n.x) / 2f, (c.y + n.y) / 2f)
    }
    out += PathSegment.LineTo(points.last().x, points.last().y)
    return out
}

/**
 * The drawing instructions of [shapes], mapped by `p → ((p.x − originX) × sx, (p.y − originY) × sy)`;
 * widths and text sizes scale by the mean of [sx] and [sy]. Shapes that are not [isMeaningful] and
 * unknown shapes draw nothing.
 */
public fun drawOps(shapes: List<EditShape>, originX: Float, originY: Float, sx: Float, sy: Float): List<DrawOp> {
    val s = (sx + sy) / 2f
    fun px(x: Float) = (x - originX) * sx
    fun py(y: Float) = (y - originY) * sy
    val ops = mutableListOf<DrawOp>()
    for (shape in shapes) {
        if (!isMeaningful(shape)) continue
        when (shape) {
            is EditShape.Pencil -> ops += DrawOp.Stroke(
                pencilPath(shape.points.map { EditPoint(px(it.x), py(it.y)) }),
                shape.color,
                shape.width * s,
            )
            is EditShape.Line -> ops += DrawOp.Stroke(
                listOf(PathSegment.MoveTo(px(shape.from.x), py(shape.from.y)), PathSegment.LineTo(px(shape.to.x), py(shape.to.y))),
                shape.color,
                shape.width * s,
            )
            is EditShape.Arrow -> {
                val path = mutableListOf<PathSegment>(
                    PathSegment.MoveTo(px(shape.from.x), py(shape.from.y)),
                    PathSegment.LineTo(px(shape.to.x), py(shape.to.y)),
                )
                arrowHead(shape.from, shape.to, shape.width)?.let { head ->
                    path += PathSegment.MoveTo(px(head.left.x), py(head.left.y))
                    path += PathSegment.LineTo(px(shape.to.x), py(shape.to.y))
                    path += PathSegment.LineTo(px(head.right.x), py(head.right.y))
                }
                ops += DrawOp.Stroke(path, shape.color, shape.width * s)
            }
            is EditShape.Rect -> {
                val r = shape.rect
                ops += DrawOp.Stroke(
                    listOf(
                        PathSegment.MoveTo(px(r.x), py(r.y)),
                        PathSegment.LineTo(px(r.right), py(r.y)),
                        PathSegment.LineTo(px(r.right), py(r.bottom)),
                        PathSegment.LineTo(px(r.x), py(r.bottom)),
                        PathSegment.Close,
                    ),
                    shape.color,
                    shape.width * s,
                )
            }
            is EditShape.Text -> {
                val outline = outlineColorFor(shape.color)
                val lines = textLines(shape.text)
                val baselines = textBaselines(shape)
                lines.forEachIndexed { i, line ->
                    if (line.isNotBlank()) {
                        ops += DrawOp.TextLine(
                            line, px(shape.at.x), py(baselines[i]), shape.size * s,
                            shape.color, outline, textOutlineWidth(shape.size) * s,
                        )
                    }
                }
            }
            is EditShape.Unknown -> Unit
        }
    }
    return ops
}

/**
 * What a renderer draws: the output's size, where the upright full-resolution source lands on it,
 * and the marks on top.
 *
 * @property output the output's pixel size.
 * @property sourceToOutput the map from upright source pixels (full resolution) to output pixels:
 *   turns, mirror, the crop's offset and the output scale. A renderer that decoded a smaller or
 *   stored-orientation copy composes its own map in front of it.
 * @property ops the marks, in output pixels, drawn after the picture in order.
 */
public class RenderPlan(public val output: PixelSize, public val sourceToOutput: OrientationMatrix, public val ops: List<DrawOp>) {
    /** Debug form. */
    override fun toString(): String = "RenderPlan($output, $sourceToOutput, ${ops.size} ops)"
}

/** The plan that draws [region] of the frame (the crop by default) at exactly [output] pixels. */
public fun ImageEdit.renderPlan(output: PixelSize, region: EditRect = this.region): RenderPlan {
    val sx = output.width / region.width
    val sy = output.height / region.height
    val m = sourceToFrame()
        .then(translateMatrix(-region.x.toDouble(), -region.y.toDouble()))
        .then(scaleMatrix(sx.toDouble(), sy.toDouble()))
    return RenderPlan(output, m, drawOps(shapes, region.x, region.y, sx, sy))
}

/**
 * The output size of an edit: the crop measured at the working resolution (the source's long edge
 * brought down to [workingLongEdge], never up), then fitted by [policy] when given
 * ([stapel.image.DownscalePolicy.fit]: the upload box, never upscaled). An edited picture is
 * therefore encoded once, already inside the upload box.
 */
public fun ImageEdit.outputSize(policy: stapel.image.DownscalePolicy?, workingLongEdge: Int = EditGeometry.WORKING_LONG_EDGE): PixelSize {
    val work = kotlin.math.min(1.0, workingLongEdge.toDouble() / source.longEdge)
    val r = region
    val atWork = PixelSize(
        kotlin.math.max(1, kotlin.math.floor(r.width * work + 0.5).toInt()),
        kotlin.math.max(1, kotlin.math.floor(r.height * work + 0.5).toInt()),
    )
    return policy?.fit(atWork) ?: atWork
}

/** The export plan: [outputSize] under [policy], the crop drawn into it. */
public fun ImageEdit.exportPlan(policy: stapel.image.DownscalePolicy?, workingLongEdge: Int = EditGeometry.WORKING_LONG_EDGE): RenderPlan =
    renderPlan(outputSize(policy, workingLongEdge))
