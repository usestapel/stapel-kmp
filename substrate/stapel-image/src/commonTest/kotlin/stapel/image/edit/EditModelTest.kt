package stapel.image.edit

import kotlinx.serialization.json.jsonObject
import stapel.image.DownscalePolicy
import stapel.image.PixelSize
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditModelTest {
    private val red = EditGeometry.PALETTE[0]
    private fun close(a: Float, b: Float, eps: Float = 0.01f) = abs(a - b) <= eps

    @Test
    fun theFrameMapAndTheEditTransformsAgree() {
        // Whatever sequence of turns and mirrors: a source pixel lands where the shapes say it is.
        val ops = listOf<(ImageEdit) -> ImageEdit>(
            { it.rotatedClockwise() }, { it.rotatedCounterClockwise() }, { it.mirroredHorizontally() }, { it.mirroredVertically() },
        )
        val probe = EditPoint(37f, 11f)
        var edit = ImageEdit(PixelSize(400, 300))
        // A marker shape sits exactly on the source point; it must follow the map.
        val (fx, fy) = edit.sourceToFrame().apply(probe.x.toDouble(), probe.y.toDouble())
        edit = edit.copy(shapes = listOf(EditShape.Text(red, 20f, EditPoint(fx.toFloat(), fy.toFloat()), "x")))
        val sequence = listOf(0, 2, 1, 3, 0, 0, 2, 3, 1, 2, 2, 0)
        for (i in sequence) {
            edit = ops[i](edit)
            val (x, y) = edit.sourceToFrame().apply(probe.x.toDouble(), probe.y.toDouble())
            val at = (edit.shapes.single() as EditShape.Text).at
            assertTrue(close(at.x, x.toFloat()) && close(at.y, y.toFloat()), "after op $i: shape at $at, source maps to ($x, $y), $edit")
        }
    }

    @Test
    fun aShapeDrawnThenTurnedThenCroppedLandsWhereExpected() {
        // 800x600 picture; an arrow tip drawn at (700, 100), near the top-right corner.
        var edit = ImageEdit(PixelSize(800, 600), shapes = listOf(EditShape.Arrow(red, 6f, EditPoint(600f, 100f), EditPoint(700f, 100f))))
        edit = edit.rotatedClockwise()
        // Frame is now 600x800 and the top-right corner went to the bottom-right: (x, y) -> (600 - y, x).
        val arrow = edit.shapes.single() as EditShape.Arrow
        assertEquals(EditPoint(500f, 700f), arrow.to)
        edit = edit.copy(crop = EditRect(400f, 600f, 200f, 200f))
        val plan = edit.exportPlan(DownscalePolicy.FullHd)
        assertEquals(PixelSize(200, 200), plan.output)
        val stroke = assertIs<DrawOp.Stroke>(plan.ops.single())
        assertEquals(PathSegment.MoveTo(100f, 0f), stroke.path[0], "tail (500, 600) minus the crop origin")
        assertEquals(PathSegment.LineTo(100f, 100f), stroke.path[1], "tip (500, 700) minus the crop origin")
        // The picture follows the same map: source (700, 100) is output (100, 100).
        val (ox, oy) = plan.sourceToOutput.apply(700.0, 100.0)
        assertTrue(close(ox.toFloat(), 100f) && close(oy.toFloat(), 100f), "($ox, $oy)")
    }

    @Test
    fun outputSizesOfTheRenderVectors() {
        val render = VectorJson.parse(EditVectors.RENDER)
        for (c in render.arr("cases")) {
            val edit = ImageEditFormat.fromJson(c.obj("edit"))
            assertEquals(c.obj("output").size(), edit.outputSize(DownscalePolicy.FullHd), c.str("name"))
        }
        // Without a policy the crop is measured at the working resolution only.
        assertEquals(PixelSize(2048, 1536), ImageEdit(PixelSize(4000, 3000)).outputSize(null))
        assertEquals(PixelSize(800, 600), ImageEdit(PixelSize(800, 600)).outputSize(null), "never upscaled")
    }

    @Test
    fun opsScaleWithTheOutput() {
        val edit = ImageEdit(
            PixelSize(4000, 3000),
            shapes = listOf(EditShape.Line(red, 20f, EditPoint(0f, 0f), EditPoint(4000f, 3000f)), EditShape.Text(red, 100f, EditPoint(1000f, 1000f), "a\n\nb")),
        )
        val plan = edit.exportPlan(DownscalePolicy.FullHd)
        assertEquals(PixelSize(1440, 1080), plan.output)
        val s = 1440f / 4000f
        val line = assertIs<DrawOp.Stroke>(plan.ops[0])
        assertTrue(close(line.width, 20f * s, 0.05f))
        assertEquals(PathSegment.LineTo(1440f, 1080f), line.path[1])
        val lines = plan.ops.drop(1).map { assertIs<DrawOp.TextLine>(it) }
        assertEquals(listOf("a", "b"), lines.map { it.text }, "a blank line draws nothing but still takes its place")
        assertTrue(close(lines[0].baseline, (1000f + 100f) * s, 0.05f))
        assertTrue(close(lines[1].baseline, (1000f + 100f * (1f + 2 * 1.25f)) * s, 0.05f))
        assertEquals(EditGeometry.OUTLINE_LIGHT, lines[0].outline, "red gets the white outline")
    }

    @Test
    fun emptiness() {
        val base = ImageEdit(PixelSize(800, 600))
        assertTrue(base.isEmpty)
        assertTrue(base.copy(crop = EditRect(0f, 0f, 800f, 600f)).isEmpty, "a full-frame crop cuts nothing")
        assertFalse(base.copy(crop = EditRect(0f, 0f, 400f, 600f)).isEmpty)
        assertFalse(base.copy(quarterTurns = 2).isEmpty)
        assertFalse(base.copy(mirrored = true).isEmpty)
        val halfTurnThenFlip = base.rotatedClockwise().rotatedClockwise().mirroredVertically()
        assertEquals(0, halfTurnThenFlip.quarterTurns, "half a turn and a vertical flip is a mirror")
        assertTrue(halfTurnThenFlip.mirrored)
        assertTrue(base.mirroredHorizontally().mirroredHorizontally().isEmpty)
        assertTrue(base.rotatedClockwise().rotatedCounterClockwise().isEmpty)
        val unknown = ImageEditFormat.decode(
            """{"format":"stapel.image-edit","version":1,"source":{"width":8,"height":8},"shapes":[{"type":"blur"}]}""",
        )
        assertFalse(unknown.isEmpty, "a shape this version cannot draw is still a change")
        assertEquals("blur", (unknown.shapes.single() as EditShape.Unknown).json["type"]?.toString()?.trim('"'))
        assertTrue(ImageEditFormat.toJson(unknown).getValue("shapes").toString().contains("blur"))
        assertTrue(ImageEditFormat.toJson(unknown).jsonObject.containsKey("version"))
    }

    @Test
    fun colours() {
        assertEquals("#e5484d", EditColor.parse("#E5484D")?.hex)
        assertEquals("#aabbcc", EditColor.parse("#abc")?.hex)
        assertEquals("#000000", EditColor(0).hex)
        assertNull(EditColor.parse("e5484d"))
        assertNull(EditColor.parse("#e5484d80"))
        assertNull(EditColor.parse("#ggg"))
        assertEquals(6, EditGeometry.PALETTE.size)
        assertEquals(0xFFE5484D.toInt(), EditGeometry.PALETTE[0].argb)
    }

    @Test
    fun cropGestures() {
        val frame = PixelSize(800, 600)
        val rect = EditRect(100f, 100f, 400f, 300f)
        // Corner drag: the opposite corner stays.
        assertEquals(EditRect(50f, 80f, 450f, 320f), resizeCrop(rect, CropHandle.TopLeft, EditPoint(50f, 80f), frame))
        // Past the opposite corner: flips, stays positive.
        assertEquals(EditRect(500f, 400f, 100f, 100f), resizeCrop(rect, CropHandle.TopLeft, EditPoint(600f, 500f), frame))
        // Never below the minimum.
        assertEquals(32f, resizeCrop(rect, CropHandle.BottomRight, EditPoint(101f, 101f), frame).width)
        // Moving stops at the edge without shrinking.
        assertEquals(EditRect(400f, 300f, 400f, 300f), moveCrop(rect, 1000f, 1000f, frame))
        // Locked aspect: square, grows along the axis the finger went further, stops at the frame.
        val square = centeredAspectCrop(frame, 1f)
        assertEquals(EditRect(100f, 0f, 600f, 600f), square)
        val grown = resizeCropLocked(EditRect(100f, 100f, 200f, 200f), CropHandle.BottomRight, EditPoint(350f, 900f), frame, 1f)
        assertEquals(EditRect(100f, 100f, 500f, 500f), grown, "limited by the room below")
        val small = resizeCropLocked(EditRect(100f, 100f, 200f, 200f), CropHandle.TopLeft, EditPoint(299f, 299f), frame, 1f)
        assertEquals(32f, small.width)
        assertEquals(small.width, small.height)
        // Shapes outside the crop are reported.
        val shapes = listOf(EditShape.Line(red, 6f, EditPoint(10f, 10f), EditPoint(50f, 10f)))
        assertTrue(shapesOutside(shapes, rect))
        assertFalse(shapesOutside(shapes, EditRect(0f, 0f, 60f, 60f)))
    }

    @Test
    fun toolsMakeMeaningfulShapesOnly() {
        val pts = listOf(EditPoint(0f, 0f), EditPoint(5f, 5f), EditPoint(30f, 40f))
        assertEquals(EditShape.Arrow(red, 6f, pts.first(), pts.last()), shapeFor(EditTool.Arrow, red, 6.4f, pts))
        assertEquals(EditShape.Rect(red, 7f, EditRect(0f, 0f, 30f, 40f)), shapeFor(EditTool.Rect, red, 6.5f, pts))
        assertNull(shapeFor(EditTool.Line, red, 6f, listOf(EditPoint(0f, 0f), EditPoint(1f, 1f))))
        assertNull(shapeFor(EditTool.Pencil, red, 6f, listOf(EditPoint(0f, 0f))))
        assertNull(shapeFor(EditTool.Text, red, 6f, pts))
        val pencil = pencilPath(listOf(EditPoint(0f, 0f), EditPoint(10f, 10f), EditPoint(20f, 0f)))
        assertEquals(
            listOf(PathSegment.MoveTo(0f, 0f), PathSegment.QuadTo(10f, 10f, 15f, 5f), PathSegment.LineTo(20f, 0f)),
            pencil,
        )
    }
}
