package stapel.image.editor

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.runBlocking
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.compose.resources.decodeToImageBitmap
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.codec.PlatformImageEditRenderer
import stapel.image.edit.EditColor
import stapel.image.edit.ImageEditFormat
import stapel.image.edit.outputSize
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The preview cannot drift from the export: for every shared render vector, the editor's Compose
 * drawing ([drawEdited], what the canvas and the confirm overlay call) of the working copy is
 * compared with the platform export of the pristine source (`PlatformImageEditRenderer`, Java2D) —
 * both must meet the vector's probes and text boxes, and every 16 × 16 block outside the text
 * windows must agree within a mean of 16 per channel. Text glyphs differ by renderer (Skia here,
 * Java2D there), so only their geometry is held.
 */
class PreviewExportAgreementTest {
    private val vectors = Json.parseToJsonElement(File("../stapel-image/src/commonTest/resources/image-edit/render.json").readText()).jsonObject
    private val renderer = PlatformImageEditRenderer(EmptyCoroutineContext)
    private val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
    private val tolerance = vectors.getValue("tolerance").jsonPrimitive.int

    private fun hex(text: String) = EditColor.parse(text)!!.rgb

    private fun quadrantsJpeg(width: Int, height: Int, colors: List<Int>): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        val hw = width / 2
        val hh = height / 2
        g.color = Color(colors[0]); g.fillRect(0, 0, hw, hh)
        g.color = Color(colors[1]); g.fillRect(hw, 0, width - hw, hh)
        g.color = Color(colors[2]); g.fillRect(0, hh, hw, height - hh)
        g.color = Color(colors[3]); g.fillRect(hw, hh, width - hw, height - hh)
        g.dispose()
        val out = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        MemoryCacheImageOutputStream(out).use { stream ->
            val param = writer.defaultWriteParam
            param.compressionMode = ImageWriteParam.MODE_EXPLICIT
            param.compressionQuality = 0.92f
            writer.output = stream
            writer.write(null, IIOImage(image, null, null), param)
        }
        writer.dispose()
        return out.toByteArray()
    }

    private fun bytesOf(open: () -> kotlinx.io.RawSource): ByteArray {
        val buffer = Buffer()
        open().use { raw -> var n = 0L; while (n >= 0) n = raw.readAtMostTo(buffer, 65536L) }
        return buffer.readByteArray()
    }

    private fun source(bytes: ByteArray) = ImageSource("q.jpg", "image/jpeg", bytes.size.toLong()) { Buffer().apply { write(bytes) } }

    private fun close(a: Int, b: Int, tol: Int) = listOf(0, 8, 16).all { abs(((a ushr it) and 0xFF) - ((b ushr it) and 0xFF)) <= tol }

    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.obj(key: String) = getValue(key).jsonObject

    private fun checkVector(name: String, image: BufferedImage, case: JsonObject, who: String) {
        for (p in case.getValue("probes").jsonArray.map { it.jsonObject }) {
            val actual = image.getRGB(p.int("x"), p.int("y"))
            val expected = hex(p.getValue("color").jsonPrimitive.content)
            assertTrue(close(actual, expected, tolerance), "$who $name (${p.int("x")}, ${p.int("y")}) ${p.getValue("why").jsonPrimitive.content}: #${Integer.toHexString(actual and 0xFFFFFF)}")
        }
        case["text"]?.jsonArray?.map { it.jsonObject }?.forEach { t ->
            val w = t.obj("window")
            val bg = hex(t.getValue("background").jsonPrimitive.content)
            var l = Int.MAX_VALUE; var tp = Int.MAX_VALUE; var r = Int.MIN_VALUE; var b = Int.MIN_VALUE
            for (y in w.int("y") until w.int("y") + w.int("height")) for (x in w.int("x") until w.int("x") + w.int("width")) {
                if (!close(image.getRGB(x, y), bg, 60)) { l = minOf(l, x); r = maxOf(r, x); tp = minOf(tp, y); b = maxOf(b, y) }
            }
            for ((edge, v) in listOf("left" to l, "top" to tp, "right" to r, "bottom" to b)) {
                val range = t.getValue(edge).jsonArray.map { it.jsonPrimitive.int }
                assertTrue(v in range[0]..range[1], "$who $name text $edge = $v, expected $range")
            }
        }
    }

    @Test
    fun thePreviewDrawsWhatTheExportWrites() = runBlocking {
        val sources = vectors.obj("sources")
        for (case in vectors.getValue("cases").jsonArray.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val src = sources.obj(case.getValue("source").jsonPrimitive.content)
            val bytes = quadrantsJpeg(src.int("width"), src.int("height"), src.getValue("quadrants").jsonArray.map { hex(it.jsonPrimitive.content) })
            val edit = ImageEditFormat.fromJson(case.obj("edit"))

            val exported = renderer.render(source(bytes), edit, DownscalePolicy.FullHd)
            val exportImage = ImageIO.read(ByteArrayInputStream(bytesOf(exported.open)))

            val copy = renderer.workingCopy(source(bytes))!!
            val bitmap = copy.bytes.decodeToImageBitmap()
            val out = edit.outputSize(DownscalePolicy.FullHd)
            val preview = ImageBitmap(out.width, out.height)
            val region = edit.region
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(preview), Size(out.width.toFloat(), out.height.toFloat())) {
                drawEdited(bitmap, edit, region, 0f, 0f, out.width / region.width, measurer)
            }
            val previewImage = preview.toAwtImage()

            assertEquals(exportImage.width, previewImage.width, name)
            assertEquals(exportImage.height, previewImage.height, name)
            checkVector(name, exportImage, case, "export")
            checkVector(name, previewImage, case, "preview")

            val textWindows = case["text"]?.jsonArray?.map { it.jsonObject.obj("window") }.orEmpty()
            val block = 16
            var worst = 0
            for (by in 0 until out.height / block) for (bx in 0 until out.width / block) {
                val x0 = bx * block
                val y0 = by * block
                if (textWindows.any { w -> x0 + block > w.int("x") && x0 < w.int("x") + w.int("width") && y0 + block > w.int("y") && y0 < w.int("y") + w.int("height") }) continue
                for (shift in listOf(0, 8, 16)) {
                    var a = 0
                    var b = 0
                    for (y in y0 until y0 + block) for (x in x0 until x0 + block) {
                        a += (exportImage.getRGB(x, y) ushr shift) and 0xFF
                        b += (previewImage.getRGB(x, y) ushr shift) and 0xFF
                    }
                    val d = abs(a - b) / (block * block)
                    worst = maxOf(worst, d)
                    assertTrue(d <= 16, "$name: block ($x0, $y0) differs by $d in channel ${shift / 8}")
                }
            }
            println("preview vs export, $name: worst block mean difference $worst")
        }
    }
}
