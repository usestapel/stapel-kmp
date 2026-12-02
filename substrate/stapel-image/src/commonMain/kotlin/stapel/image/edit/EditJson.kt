package stapel.image.edit

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import stapel.image.PixelSize

/** The edit cannot be read: not the format, a version this reader refuses, or a broken required field. */
public class ImageEditFormatException(message: String) : IllegalArgumentException(message)

/**
 * The versioned JSON form of an [ImageEdit], shared by every client (the spec with an example is in
 * this module's `MODULE.md`; the vectors in `src/commonTest/resources/image-edit/`).
 *
 * Writing is canonical: keys in a fixed order, colours `#rrggbb` lower case, numbers rounded to two
 * decimals and written without a fraction when whole, meaningless shapes left out, unknown shapes
 * written back as they were read. Reading is tolerant: unknown fields are ignored, unknown shape
 * types are kept ([EditShape.Unknown]), a known shape that is malformed or not meaningful is
 * dropped, a crop is clamped into the frame, a higher [VERSION] is read by the same rules (newer
 * versions only add); only a missing or foreign `format`, a missing `version` or a broken `source`
 * refuses the document.
 */
public object ImageEditFormat {
    /** The `format` value. */
    public const val FORMAT: String = "stapel.image-edit"

    /** The version this implementation writes. */
    public const val VERSION: Int = 1

    private val json = Json { prettyPrint = false }

    /** [edit] as a JSON object. */
    public fun toJson(edit: ImageEdit): JsonObject = buildJsonObject {
        put("format", JsonPrimitive(FORMAT))
        put("version", JsonPrimitive(VERSION))
        put("source", buildJsonObject {
            put("width", JsonPrimitive(edit.source.width))
            put("height", JsonPrimitive(edit.source.height))
        })
        put("quarterTurns", JsonPrimitive(edit.quarterTurns))
        put("mirrored", JsonPrimitive(edit.mirrored))
        edit.crop?.takeUnless { isFullFrame(it, edit.frame) }?.let { put("crop", rectJson(it)) }
        put("shapes", buildJsonArray { edit.shapes.filter(::isMeaningful).forEach { add(shapeJson(it)) } })
    }

    /** [edit] as canonical JSON text. */
    public fun encode(edit: ImageEdit): String = json.encodeToString(JsonObject.serializer(), toJson(edit))

    /** The edit in [text]; throws [ImageEditFormatException] when it cannot be read. */
    public fun decode(text: String): ImageEdit {
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw ImageEditFormatException("not JSON: ${e.message}")
        }
        return fromJson(element as? JsonObject ?: throw ImageEditFormatException("not a JSON object"))
    }

    /** The edit in [text], or null when it cannot be read. */
    public fun decodeOrNull(text: String): ImageEdit? = try {
        decode(text)
    } catch (_: ImageEditFormatException) {
        null
    }

    /** The edit in [obj]; throws [ImageEditFormatException] when it cannot be read. */
    public fun fromJson(obj: JsonObject): ImageEdit {
        val format = (obj["format"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (format != FORMAT) throw ImageEditFormatException("format is '$format', expected '$FORMAT'")
        val version = (obj["version"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        if (version == null || version < 1) throw ImageEditFormatException("version is missing or not a positive integer")
        val source = (obj["source"] as? JsonObject)?.let { s ->
            val w = number(s["width"])?.toInt()
            val h = number(s["height"])?.toInt()
            if (w != null && h != null && w > 0 && h > 0) PixelSize(w, h) else null
        } ?: throw ImageEditFormatException("source must hold a positive width and height")
        val turns = number(obj["quarterTurns"])?.toInt()?.let { ((it % 4) + 4) % 4 } ?: 0
        val mirrored = (obj["mirrored"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: false
        val base = ImageEdit(source, quarterTurns = turns, mirrored = mirrored)
        val crop = (obj["crop"] as? JsonObject)?.let(::rect)?.let { clampCrop(it, base.frame) }
            ?.takeUnless { isFullFrame(it, base.frame) }
        val shapes = (obj["shapes"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::shape) }
        return base.copy(shapes = shapes, crop = crop)
    }

    private fun shape(obj: JsonObject): EditShape? {
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val tool = EditTool.entries.firstOrNull { it.wire == type } ?: return EditShape.Unknown(type, obj)
        val color = (obj["color"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(EditColor::parse) ?: return null
        val points = (obj["points"] as? JsonArray).orEmpty().map { (it as? JsonObject)?.let(::point) ?: return null }
        val width = number(obj["width"])?.toFloat()
        val shape = when (tool) {
            EditTool.Pencil -> EditShape.Pencil(color, strokeWidth(width) ?: return null, points)
            EditTool.Line -> if (points.size < 2) return null else EditShape.Line(color, strokeWidth(width) ?: return null, points.first(), points.last())
            EditTool.Arrow -> if (points.size < 2) return null else EditShape.Arrow(color, strokeWidth(width) ?: return null, points.first(), points.last())
            EditTool.Rect -> EditShape.Rect(color, strokeWidth(width) ?: return null, (obj["rect"] as? JsonObject)?.let(::rect) ?: return null)
            EditTool.Text -> {
                // `size` is the format's; a legacy text shape carried its font size in `width`.
                val size = number(obj["size"])?.toFloat() ?: width
                val text = (obj["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                EditShape.Text(color, strokeWidth(size) ?: return null, points.firstOrNull() ?: return null, text)
            }
        }
        return shape.takeIf(::isMeaningful)
    }

    private fun strokeWidth(value: Float?): Float? = value?.takeIf { it.isFinite() && it > 0f }

    private fun point(obj: JsonObject): EditPoint? {
        val x = number(obj["x"])?.toFloat() ?: return null
        val y = number(obj["y"])?.toFloat() ?: return null
        return EditPoint(x, y)
    }

    private fun rect(obj: JsonObject): EditRect? {
        val x = number(obj["x"])?.toFloat() ?: return null
        val y = number(obj["y"])?.toFloat() ?: return null
        val w = number(obj["width"])?.toFloat() ?: return null
        val h = number(obj["height"])?.toFloat() ?: return null
        if (w < 0f || h < 0f) return null
        return EditRect(x, y, w, h)
    }

    private fun number(element: JsonElement?): Double? {
        val p = element as? JsonPrimitive ?: return null
        if (p.isString || p is JsonNull) return null
        return p.doubleOrNull?.takeIf { it.isFinite() }
    }

    private fun num(value: Float): JsonPrimitive {
        val r = roundTo(value)
        val whole = r.toLong()
        return if (whole.toDouble() == r) JsonPrimitive(whole) else JsonPrimitive(r)
    }

    private fun pointJson(p: EditPoint): JsonObject = buildJsonObject {
        put("x", num(p.x))
        put("y", num(p.y))
    }

    private fun rectJson(r: EditRect): JsonObject = buildJsonObject {
        put("x", num(r.x))
        put("y", num(r.y))
        put("width", num(r.width))
        put("height", num(r.height))
    }

    private fun shapeJson(shape: EditShape): JsonObject = when (shape) {
        is EditShape.Unknown -> shape.json
        is EditShape.Text -> buildJsonObject {
            put("type", JsonPrimitive(EditTool.Text.wire))
            put("color", JsonPrimitive(shape.color.hex))
            put("size", num(shape.size))
            put("points", buildJsonArray { add(pointJson(shape.at)) })
            put("text", JsonPrimitive(shape.text))
        }
        is EditShape.Rect -> buildJsonObject {
            put("type", JsonPrimitive(EditTool.Rect.wire))
            put("color", JsonPrimitive(shape.color.hex))
            put("width", num(shape.width))
            put("rect", rectJson(shape.rect))
        }
        is EditShape.Pencil -> stroke(EditTool.Pencil, shape.color, shape.width, shape.points)
        is EditShape.Line -> stroke(EditTool.Line, shape.color, shape.width, listOf(shape.from, shape.to))
        is EditShape.Arrow -> stroke(EditTool.Arrow, shape.color, shape.width, listOf(shape.from, shape.to))
    }

    private fun stroke(tool: EditTool, color: EditColor, width: Float, points: List<EditPoint>): JsonObject = buildJsonObject {
        put("type", JsonPrimitive(tool.wire))
        put("color", JsonPrimitive(color.hex))
        put("width", num(width))
        put("points", buildJsonArray { points.forEach { add(pointJson(it)) } })
    }
}
