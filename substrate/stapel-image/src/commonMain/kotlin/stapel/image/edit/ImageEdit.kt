package stapel.image.edit

import kotlinx.serialization.json.JsonObject
import stapel.image.PixelSize

/**
 * A point in frame pixels ([ImageEdit] states the coordinate space).
 *
 * @property x pixels from the left edge.
 * @property y pixels from the top edge.
 */
public data class EditPoint(val x: Float, val y: Float)

/**
 * A rectangle in frame pixels, sides never negative.
 *
 * @property x left edge.
 * @property y top edge.
 * @property width extent to the right.
 * @property height extent downwards.
 */
public data class EditRect(val x: Float, val y: Float, val width: Float, val height: Float) {
    /** Right edge. */
    public val right: Float get() = x + width

    /** Bottom edge. */
    public val bottom: Float get() = y + height

    /** Whether [point] lies inside or on the edge. */
    public operator fun contains(point: EditPoint): Boolean =
        point.x >= x && point.x <= right && point.y >= y && point.y <= bottom
}

/**
 * An opaque colour of a mark, `#rrggbb` on the wire.
 *
 * @property rgb the colour as `0xRRGGBB`.
 */
public data class EditColor(val rgb: Int) {
    init {
        require(rgb in 0..0xFFFFFF) { "EditColor: expected 0xRRGGBB, got ${rgb.toString(16)}" }
    }

    /** Red channel, 0..255. */
    public val red: Int get() = (rgb shr 16) and 0xFF

    /** Green channel, 0..255. */
    public val green: Int get() = (rgb shr 8) and 0xFF

    /** Blue channel, 0..255. */
    public val blue: Int get() = rgb and 0xFF

    /** The colour as an opaque `0xAARRGGBB` int (what platform canvases take). */
    public val argb: Int get() = (0xFF shl 24) or rgb

    /** The wire form, lower case: `#e5484d`. */
    public val hex: String get() = "#" + rgb.toString(16).padStart(6, '0')

    /** The wire form. */
    override fun toString(): String = hex

    /** Parsing. */
    public companion object {
        /**
         * The colour of `#rrggbb` or `#rgb` (case-insensitive), or null for anything else — an alpha
         * channel (`#rrggbbaa`) is not part of the format.
         */
        public fun parse(text: String): EditColor? {
            if (!text.startsWith("#")) return null
            val body = text.substring(1)
            if (body.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) return null
            val full = when (body.length) {
                6 -> body
                3 -> body.map { "$it$it" }.joinToString("")
                else -> return null
            }
            return EditColor(full.toInt(16))
        }
    }
}

/**
 * The drawing tools, in toolbar order.
 *
 * @property wire the shape `type` on the wire.
 */
public enum class EditTool(public val wire: String) {
    /** Freehand stroke. */
    Pencil("pencil"),

    /** A straight line with a head at its end. */
    Arrow("arrow"),

    /** A straight line. */
    Line("line"),

    /** A rectangle outline. */
    Rect("rect"),

    /** A text label. */
    Text("text"),
}

/**
 * One mark of an edit, in frame pixels. Every known shape draws with round caps and joins; see the
 * format spec in this module's `MODULE.md` for how each one renders.
 */
public sealed interface EditShape {
    /** Its colour; null only for [Unknown]. */
    public val color: EditColor?

    /**
     * A freehand stroke, drawn as a smoothed curve through [points] (quadratic segments through the
     * midpoints, [pencilPath]).
     *
     * @property color stroke colour.
     * @property width stroke width in frame pixels.
     * @property points the recorded points, in order.
     */
    public data class Pencil(override val color: EditColor, val width: Float, val points: List<EditPoint>) : EditShape

    /**
     * A straight line.
     *
     * @property color stroke colour.
     * @property width stroke width in frame pixels.
     * @property from start.
     * @property to end.
     */
    public data class Line(override val color: EditColor, val width: Float, val from: EditPoint, val to: EditPoint) : EditShape

    /**
     * A line from [from] to [to] with a two-legged head at [to] ([arrowHead]).
     *
     * @property color stroke colour.
     * @property width stroke width in frame pixels.
     * @property from tail.
     * @property to tip.
     */
    public data class Arrow(override val color: EditColor, val width: Float, val from: EditPoint, val to: EditPoint) : EditShape

    /**
     * A rectangle outline, the stroke centred on the edge.
     *
     * @property color stroke colour.
     * @property width stroke width in frame pixels.
     * @property rect the rectangle.
     */
    public data class Rect(override val color: EditColor, val width: Float, val rect: EditRect) : EditShape

    /**
     * A text label, horizontal whatever the turns. [at] is the top-left of the first line box; line
     * `i` has its baseline at `at.y + size × (1 + 1.25 × i)` ([textBaselines]); lines are split at
     * `\n`. Drawn outline first ([outlineColorFor], width [textOutlineWidth]), fill over it, weight
     * 700 (bold) of the platform's sans-serif.
     *
     * @property color fill colour.
     * @property size font size in frame pixels.
     * @property at top-left of the first line box.
     * @property text the label; may hold `\n`.
     */
    public data class Text(override val color: EditColor, val size: Float, val at: EditPoint, val text: String) : EditShape

    /**
     * A shape of a type this version does not know, kept verbatim so that re-saving an edit made by
     * a newer editor does not lose it. Never drawn.
     *
     * @property type the wire `type`.
     * @property json the whole shape object as read.
     */
    public data class Unknown(val type: String, val json: JsonObject) : EditShape {
        /** Unknown shapes have no colour this version understands. */
        override val color: EditColor? get() = null
    }
}

/**
 * Everything a person did to a picture in the editor, as one value: marks, crop, quarter turns and
 * a mirror. The picture itself is never part of it — an editor always starts from the pristine
 * source plus this value, so a crop can be widened again and nothing is encoded twice.
 *
 * **Coordinate space (the "frame").** [source] is the picture's size as displayed: its stored pixels
 * turned upright by the file's EXIF orientation, at full resolution. The frame is that upright
 * picture turned [quarterTurns] × 90° clockwise and then, when [mirrored], flipped left to right.
 * Every coordinate of [shapes] and [crop] is a pixel of the frame: origin at its top-left corner, x to
 * the right, y downwards, fractions allowed. [frame] is its size ([source] with the sides exchanged
 * after an odd number of turns). The output picture is the frame cut to [crop] (the whole frame when
 * null). An implementation that works on a downscaled copy maps by the uniform factor
 * `copy long edge / source long edge`.
 *
 * @property source the upright size of the picture at full resolution.
 * @property shapes the marks, drawn in order.
 * @property crop the kept part of the frame; null = all of it.
 * @property quarterTurns clockwise quarter turns, 0..3, applied before the mirror.
 * @property mirrored flipped left to right after the turns. A vertical flip is a mirror plus two turns.
 */
public data class ImageEdit(
    val source: PixelSize,
    val shapes: List<EditShape> = emptyList(),
    val crop: EditRect? = null,
    val quarterTurns: Int = 0,
    val mirrored: Boolean = false,
) {
    init {
        require(quarterTurns in 0..3) { "ImageEdit: quarterTurns must be 0..3, got $quarterTurns" }
    }

    /** The frame's size: [source] turned. */
    public val frame: PixelSize get() = if (quarterTurns % 2 == 1) source.swapped() else source

    /** The part of the frame that is output: [crop], or the whole frame. */
    public val region: EditRect get() = crop ?: EditRect(0f, 0f, frame.width.toFloat(), frame.height.toFloat())

    /** Whether the crop keeps the whole frame (or there is none). */
    public val isFullFrame: Boolean get() = crop?.let { isFullFrame(it, frame) } ?: true

    /**
     * Whether this edit changes nothing: no shape (an [EditShape.Unknown] counts as a change), no
     * crop that cuts anything, no turn, no mirror. An empty edit sends the original bytes untouched.
     */
    public val isEmpty: Boolean get() = shapes.isEmpty() && isFullFrame && quarterTurns == 0 && !mirrored

    /** Debug form. */
    override fun toString(): String =
        "ImageEdit(source=$source, shapes=${shapes.size}, crop=$crop, quarterTurns=$quarterTurns, mirrored=$mirrored)"
}
