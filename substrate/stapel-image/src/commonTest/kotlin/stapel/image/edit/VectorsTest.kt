package stapel.image.edit

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** The shared vectors (`src/commonTest/resources/image-edit/`), run verbatim — what a web port runs too. */
class VectorsTest {
    private val geometry = VectorJson.parse(EditVectors.GEOMETRY)
    private val transforms = VectorJson.parse(EditVectors.TRANSFORMS)
    private val formatRead = VectorJson.parse(EditVectors.FORMAT_READ)

    private fun near(expected: Double, actual: Float, what: String, eps: Double = 0.01) =
        assertTrue(abs(expected - actual) <= eps, "$what: expected $expected, got $actual")

    private fun thickness(name: String) = EditThickness.entries.first { it.name.equals(name, ignoreCase = true) }

    private fun shapeOf(json: JsonObject): EditShape? {
        val doc = buildJsonObject {
            put("format", JsonPrimitive(ImageEditFormat.FORMAT))
            put("version", JsonPrimitive(1))
            put("source", buildJsonObject { put("width", JsonPrimitive(10000)); put("height", JsonPrimitive(10000)) })
            put("shapes", buildJsonArray { add(json) })
        }
        return ImageEditFormat.fromJson(doc).shapes.firstOrNull()
    }

    @Test
    fun scaleFactorAndSizes() {
        for (c in geometry.arr("scaleFactor")) near(c.num("expect"), scaleFactor(c.obj("frame").size()), "scale ${c.obj("frame")}")
        for (c in geometry.arr("lineWidth")) {
            near(c.num("expect"), lineWidthFor(thickness(c.str("thickness")), c.obj("frame").size()), "line $c", eps = 0.0)
        }
        for (c in geometry.arr("fontSize")) {
            near(c.num("expect"), fontSizeFor(thickness(c.str("thickness")), c.obj("frame").size()), "font $c", eps = 0.0)
        }
    }

    @Test
    fun arrowHeads() {
        for (c in geometry.arr("arrowHead")) {
            val head = arrowHead(c.obj("from").point(), c.obj("to").point(), c.num("width").toFloat())
            val expect = c.jsonObject.getValue("expect")
            if (expect is JsonNull) {
                assertNull(head, "zero-length arrow has no head: $c")
                continue
            }
            head ?: fail("no head for $c")
            near(expect.num("length"), head.length, "length $c")
            near(expect.obj("left").num("x"), head.left.x, "left.x $c")
            near(expect.obj("left").num("y"), head.left.y, "left.y $c")
            near(expect.obj("right").num("x"), head.right.x, "right.x $c")
            near(expect.obj("right").num("y"), head.right.y, "right.y $c")
        }
    }

    @Test
    fun outlinesMeaningAndText() {
        for (c in geometry.arr("outline")) {
            assertEquals(c.str("expect"), outlineColorFor(EditColor.parse(c.str("color"))!!).hex, "outline of ${c.str("color")}")
        }
        for (c in geometry.arr("meaningful")) {
            val expected = c.bool("expect")
            // A reader drops what is not meaningful, so "read back" and "meaningful" are the same question.
            assertEquals(expected, shapeOf(c.obj("shape")) != null, "meaningful: $c")
        }
        for (c in geometry.arr("text")) {
            val shape = shapeOf(c.obj("shape")) as EditShape.Text
            val baselines = c.arr("baselines").map { it.jsonPrimitive.content.toDouble() }
            assertEquals(baselines.size, textBaselines(shape).size)
            baselines.zip(textBaselines(shape)).forEach { (e, a) -> near(e, a, "baseline $c") }
            near(c.num("blockHeight"), textBlockHeight(shape), "block $c")
            near(c.num("outlineWidth"), textOutlineWidth(shape.size), "outline width $c")
        }
    }

    @Test
    fun cropRules() {
        for (c in geometry.arr("clampCrop")) {
            val r = clampCrop(c.obj("rect").rect(), c.obj("frame").size())
            val e = c.obj("expect").rect()
            near(e.x.toDouble(), r.x, "x $c"); near(e.y.toDouble(), r.y, "y $c")
            near(e.width.toDouble(), r.width, "w $c"); near(e.height.toDouble(), r.height, "h $c")
        }
        for (c in geometry.arr("cropHandleAt")) {
            val got = cropHandleAt(c.obj("point").point(), c.obj("rect").rect(), c.num("radius").toFloat())
            val expect = c.jsonObject.getValue("expect")
            val name = if (expect is JsonNull) null else expect.jsonPrimitive.content
            assertEquals(name, got?.name?.replaceFirstChar { it.lowercase() }, "handle $c")
        }
        for (c in geometry.arr("grabRadius")) {
            near(c.num("expect"), grabRadius(c.num("density").toFloat(), c.num("pixelsPerFramePixel").toFloat()), "grab $c")
        }
    }

    @Test
    fun transformsOfAnEdit() {
        for (c in transforms.arr("edits")) {
            var edit = ImageEditFormat.fromJson(c.obj("input"))
            for (op in c.arr("ops")) {
                edit = when (op.jsonPrimitive.content) {
                    "cw" -> edit.rotatedClockwise()
                    "ccw" -> edit.rotatedCounterClockwise()
                    "mirrorH" -> edit.mirroredHorizontally()
                    "mirrorV" -> edit.mirroredVertically()
                    else -> fail("unknown op $op")
                }
            }
            val actual = ImageEditFormat.toJson(edit)
            assertTrue(VectorJson.equivalent(c.obj("expect"), actual, eps = 0.01), "${c.str("name")}:\n expected ${c.obj("expect")}\n actual   $actual")
        }
        for (c in transforms.arr("sourceToFrame")) {
            val edit = ImageEdit(c.obj("source").size(), quarterTurns = c.int("quarterTurns"), mirrored = c.bool("mirrored"))
            val p = c.obj("point").point()
            val (x, y) = edit.sourceToFrame().apply(p.x.toDouble(), p.y.toDouble())
            val e = c.obj("expect").point()
            near(e.x.toDouble(), x.toFloat(), "x $c"); near(e.y.toDouble(), y.toFloat(), "y $c")
        }
    }

    @Test
    fun readingVectors() {
        for (c in formatRead.arr("cases")) {
            val name = c.str("name")
            val input = c.jsonObject.getValue("input").toString()
            val expect = c.jsonObject.getValue("expect")
            if (expect is JsonPrimitive && expect.isString && expect.content == "error") {
                assertFailsWith<ImageEditFormatException>(name) { ImageEditFormat.decode(input) }
                assertNull(ImageEditFormat.decodeOrNull(input), name)
                continue
            }
            val edit = ImageEditFormat.decode(input)
            val written = VectorJson.parse(ImageEditFormat.encode(edit))
            assertTrue(VectorJson.equivalent(expect, written), "$name:\n expected $expect\n written  $written")
            // Canonical output is a fixed point: reading and writing it again changes nothing.
            val once = ImageEditFormat.encode(edit)
            assertEquals(once, ImageEditFormat.encode(ImageEditFormat.decode(once)), "$name round trip")
        }
    }

    @Test
    fun theSpecExampleIsTheFirstReadVector() {
        val first = formatRead.arr("cases").first()
        assertEquals("canonical-example", first.str("name"))
        val edit = ImageEditFormat.fromJson(first.obj("input"))
        assertEquals(1, edit.quarterTurns)
        assertEquals(5, edit.shapes.size)
        assertEquals(listOf("Tap here", "then here"), textLines((edit.shapes.last() as EditShape.Text).text))
        assertTrue(first.obj("input").getValue("shapes").jsonArray.last().jsonObject.containsKey("size"))
    }
}
