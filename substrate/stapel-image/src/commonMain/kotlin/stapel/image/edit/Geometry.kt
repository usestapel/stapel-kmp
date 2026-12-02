package stapel.image.edit

import stapel.image.PixelSize
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The three stroke weights of the editor; the same control sets the text size. */
public enum class EditThickness(
    /** Line width in frame pixels at the reference long side ([EditGeometry.BASE_SIDE]). */
    public val baseLine: Float,
    /** Font size in frame pixels at the reference long side. */
    public val baseFont: Float,
) {
    /** 3 px line, 16 px text. */
    Thin(3f, 16f),

    /** 6 px line, 26 px text. */
    Medium(6f, 26f),

    /** 10 px line, 38 px text. */
    Bold(10f, 38f),
}

/**
 * The numbers every implementation of the format shares verbatim (the web port copies them; the
 * vectors in `src/commonTest/resources/image-edit/` pin them).
 */
public object EditGeometry {
    /** The long side at which [EditThickness]'s base sizes look as intended. */
    public const val BASE_SIDE: Float = 1000f

    /** The largest [scaleFactor]: past it marks on a panorama would turn into logs. */
    public const val SCALE_CAP: Float = 6f

    /** Half the spread of an arrow head: 30°. */
    public const val ARROW_SPREAD_RAD: Float = (kotlin.math.PI / 6).toFloat()

    /** Arrow head length per line width. */
    public const val ARROW_HEAD_PER_WIDTH: Float = 3.5f

    /** Shortest arrow head, in frame pixels. */
    public const val ARROW_HEAD_MIN: Float = 10f

    /** Longest arrow head as a share of the shaft. */
    public const val ARROW_HEAD_MAX_RATIO: Float = 0.4f

    /** Line step of a text label, in font sizes. */
    public const val TEXT_LINE_HEIGHT_EM: Float = 1.25f

    /** Distance from the top of a line box to its baseline, in font sizes. */
    public const val TEXT_BASELINE_EM: Float = 1.0f

    /** Text weight (CSS scale): bold, what every platform canvas has. */
    public const val TEXT_WEIGHT: Int = 700

    /** Luma above which a mark gets the dark outline. */
    public const val OUTLINE_LUMA_THRESHOLD: Float = 160f

    /** The dark outline (and the palette's black). */
    public val OUTLINE_DARK: EditColor = EditColor(0x1A1A1A)

    /** The light outline (and the palette's white). */
    public val OUTLINE_LIGHT: EditColor = EditColor(0xFFFFFF)

    /** Smallest meaningful rectangle side and line / arrow length, in frame pixels. */
    public const val MIN_MARK: Float = 2f

    /** Smallest crop side, in frame pixels: below it the handles overlap and it is a mis-tap. */
    public const val MIN_CROP: Float = 32f

    /** The long side the editor and the renderer work at: above every phone screen, far below a sensor. */
    public const val WORKING_LONG_EDGE: Int = 2048

    /** The finger-sized grab distance of a crop corner, in dp (converted to frame pixels by the caller). */
    public const val CROP_GRAB_DP: Float = 44f

    /** The palette in toolbar order: red, orange, green, blue, white, black. Red first: it marks almost everything. */
    public val PALETTE: List<EditColor> = listOf(
        EditColor(0xE5484D),
        EditColor(0xF5A524),
        EditColor(0x30A46C),
        EditColor(0x0091FF),
        OUTLINE_LIGHT,
        OUTLINE_DARK,
    )
}

/**
 * How much thicker to draw on a frame of [frame]: long side / 1000, clamped to 1..6. A picture is
 * shown squeezed to the screen, so a mark on a 3000 px photo must be three times thicker than on a
 * 1000 px one or it renders as a hair.
 */
public fun scaleFactor(frame: PixelSize): Float =
    min(EditGeometry.SCALE_CAP, max(1f, frame.longEdge / EditGeometry.BASE_SIDE))

/** Line width for [thickness] on [frame], rounded, at least 1. */
public fun lineWidthFor(thickness: EditThickness, frame: PixelSize): Float =
    max(1f, roundHalfUp(thickness.baseLine * scaleFactor(frame)).toFloat())

/** Text size for [thickness] on [frame], rounded, at least 8. */
public fun fontSizeFor(thickness: EditThickness, frame: PixelSize): Float =
    max(8f, roundHalfUp(thickness.baseFont * scaleFactor(frame)).toFloat())

/** JavaScript's `Math.round` (halves go up), so both implementations agree on .5. */
internal fun roundHalfUp(value: Float): Int = kotlin.math.floor(value + 0.5f).toInt()

/** Distance between two points. */
public fun distance(a: EditPoint, b: EditPoint): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    return sqrt(dx * dx + dy * dy)
}

/** The rectangle spanned by two corners, sides positive. */
public fun rectBetween(a: EditPoint, b: EditPoint): EditRect =
    EditRect(min(a.x, b.x), min(a.y, b.y), abs(b.x - a.x), abs(b.y - a.y))

/**
 * The two legs of an arrow head.
 *
 * @property left the end of the leg at −30°.
 * @property right the end of the leg at +30°.
 * @property length leg length.
 */
public data class ArrowHead(val left: EditPoint, val right: EditPoint, val length: Float)

/**
 * The head of an arrow from [from] to [to] drawn [width] wide: two legs running back from the tip at
 * ±30° to the shaft, `max(3.5 × width, 10)` long but never more than 40 % of the shaft. Null for a
 * zero-length arrow (no direction).
 */
public fun arrowHead(from: EditPoint, to: EditPoint, width: Float): ArrowHead? {
    val shaft = distance(from, to)
    if (shaft <= 0f) return null
    val lineWidth = max(1f, width)
    val length = min(
        max(lineWidth * EditGeometry.ARROW_HEAD_PER_WIDTH, EditGeometry.ARROW_HEAD_MIN),
        shaft * EditGeometry.ARROW_HEAD_MAX_RATIO,
    )
    val angle = atan2(to.y - from.y, to.x - from.x)
    val spread = EditGeometry.ARROW_SPREAD_RAD
    return ArrowHead(
        left = EditPoint(to.x - length * cos(angle - spread), to.y - length * sin(angle - spread)),
        right = EditPoint(to.x - length * cos(angle + spread), to.y - length * sin(angle + spread)),
        length = length,
    )
}

/**
 * The outline behind a mark of [color]: near-black behind light marks, white behind dark ones
 * (BT.601 luma `(299 r + 587 g + 114 b) / 1000` above 160 is light).
 */
public fun outlineColorFor(color: EditColor): EditColor {
    val luma = (color.red * 299f + color.green * 587f + color.blue * 114f) / 1000f
    return if (luma > EditGeometry.OUTLINE_LUMA_THRESHOLD) EditGeometry.OUTLINE_DARK else EditGeometry.OUTLINE_LIGHT
}

/** The outline width of a text label of [size]: `max(2, size / 6)`. */
public fun textOutlineWidth(size: Float): Float = max(2f, size / 6f)

/** The lines of a label: split at `\n` (a `\r\n` counts as one break). */
public fun textLines(text: String): List<String> = text.replace("\r\n", "\n").split('\n')

/** The baseline y of every line of [shape], in frame pixels. */
public fun textBaselines(shape: EditShape.Text): List<Float> =
    textLines(shape.text).indices.map { i ->
        shape.at.y + shape.size * (EditGeometry.TEXT_BASELINE_EM + EditGeometry.TEXT_LINE_HEIGHT_EM * i)
    }

/** The height of a label's line boxes: `lines × 1.25 × size`. */
public fun textBlockHeight(shape: EditShape.Text): Float =
    textLines(shape.text).size * EditGeometry.TEXT_LINE_HEIGHT_EM * shape.size

/**
 * Whether a shape is worth keeping: a rectangle at least 2 × 2, a line or arrow at least 2 px long,
 * a pencil stroke of at least 2 points, a label that is not blank. Anything else is a mis-tap; readers
 * and editors drop it. An [EditShape.Unknown] is kept (it is not this version's to judge).
 */
public fun isMeaningful(shape: EditShape): Boolean = when (shape) {
    is EditShape.Text -> shape.text.isNotBlank()
    is EditShape.Rect -> shape.rect.width >= EditGeometry.MIN_MARK && shape.rect.height >= EditGeometry.MIN_MARK
    is EditShape.Pencil -> shape.points.size >= 2
    is EditShape.Line -> distance(shape.from, shape.to) >= EditGeometry.MIN_MARK
    is EditShape.Arrow -> distance(shape.from, shape.to) >= EditGeometry.MIN_MARK
    is EditShape.Unknown -> true
}

/**
 * The shape a tool makes from a gesture's points (already in frame pixels): a rectangle spans the
 * first and last point, a line and an arrow join them, a pencil keeps them all. Null when the
 * result is not [isMeaningful]. Text is made with [EditShape.Text] directly.
 */
public fun shapeFor(tool: EditTool, color: EditColor, width: Float, points: List<EditPoint>): EditShape? {
    if (points.isEmpty()) return null
    val w = max(1f, roundHalfUp(width).toFloat())
    val shape = when (tool) {
        EditTool.Pencil -> EditShape.Pencil(color, w, points)
        EditTool.Arrow -> EditShape.Arrow(color, w, points.first(), points.last())
        EditTool.Line -> EditShape.Line(color, w, points.first(), points.last())
        EditTool.Rect -> EditShape.Rect(color, w, rectBetween(points.first(), points.last()))
        EditTool.Text -> return null
    }
    return shape.takeIf(::isMeaningful)
}

/**
 * The points a shape's extent is judged by (crop warnings, transforms): a rectangle's four corners,
 * a line's ends, a pencil's points, a label's anchor. Unknown shapes have none.
 */
public fun anchorPoints(shape: EditShape): List<EditPoint> = when (shape) {
    is EditShape.Pencil -> shape.points
    is EditShape.Line -> listOf(shape.from, shape.to)
    is EditShape.Arrow -> listOf(shape.from, shape.to)
    is EditShape.Rect -> with(shape.rect) { listOf(EditPoint(x, y), EditPoint(right, y), EditPoint(x, bottom), EditPoint(right, bottom)) }
    is EditShape.Text -> listOf(shape.at)
    is EditShape.Unknown -> emptyList()
}

/** Whether any shape of [shapes] has an anchor point outside [crop]: those marks would be cut away. */
public fun shapesOutside(shapes: List<EditShape>, crop: EditRect): Boolean =
    shapes.any { shape -> anchorPoints(shape).any { it !in crop } }

/** Rounded to [decimals] places, halves up (the wire precision is 2). */
internal fun roundTo(value: Float, decimals: Int = 2): Double {
    var f = 1.0
    repeat(decimals) { f *= 10.0 }
    return kotlin.math.floor(value * f + 0.5) / f
}
