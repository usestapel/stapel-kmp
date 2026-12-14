package stapel.image.codec

import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.image.DownscalePolicy
import stapel.image.ExifOrientation
import stapel.image.ImageFormat
import stapel.image.ImageSource
import stapel.image.KeepReason
import stapel.image.PixelSize
import stapel.image.PrepareOutcome
import stapel.image.PreparedImage
import stapel.image.edit.EditColor
import stapel.image.edit.ImageEdit
import stapel.image.edit.ImageEditFormat
import stapel.image.edit.exportPlan
import stapel.image.readImageHeader
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The shared render vectors (stapel-image's `image-edit/render.json`) executed by this platform's
 * real canvas — Java2D on the JVM, CoreGraphics + CoreText on the iOS simulator, Android's Canvas
 * (Skia) under Robolectric native graphics. Every platform is held to the same expectations, so the
 * three agree with each other within the vectors' tolerance. Pixels are compared, never bytes
 * (encoders differ); text is held to its ink's bounding box, never to glyph pixels (fonts differ).
 */
class EditRenderContractTest : CodecTestBase() {
    private val codec = platformCodec()
    private val vectors = Json.parseToJsonElement(RenderVectors.RENDER).jsonObject
    private val tolerance = vectors.getValue("tolerance").jsonPrimitive.int
    private val policy = DownscalePolicy.FullHd

    private fun JsonElement.int(key: String) = jsonObject.getValue(key).jsonPrimitive.int
    private fun JsonElement.str(key: String) = jsonObject.getValue(key).jsonPrimitive.content
    private fun hex(text: String) = EditColor.parse(text)!!.rgb

    private fun quadrants(name: String): List<Int> =
        vectors.getValue("sources").jsonObject.getValue(name).jsonObject.getValue("quadrants").jsonArray.map { hex(it.jsonPrimitive.content) }

    private suspend fun small() = TestImages.quadrantsJpeg(800, 600, quadrants("small"))
    private suspend fun large() = TestImages.quadrantsJpeg(4000, 3000, quadrants("large"))

    /** The small picture stored a quarter turn counter-clockwise with EXIF "turn clockwise": upright it is [small]. */
    private suspend fun smallTurned(): ByteArray {
        val (tl, tr, bl, br) = quadrants("small")
        return ExifFixtures.withExif(TestImages.quadrantsJpeg(600, 800, listOf(tr, br, tl, bl)), orientation = 6, gps = true)
    }

    private fun source(bytes: ByteArray, name: String = "photo.jpg") =
        ImageSource(name, "image/jpeg", bytes.size.toLong()) { Buffer().apply { write(bytes) } }

    private fun bytesOf(p: PreparedImage) = readAll(ImageSource(p.fileName, p.contentType, p.size, p.open))

    private fun channelsClose(actual: Int, expected: Int, tol: Int): Boolean =
        listOf(0, 8, 16).all { abs(((actual ushr it) and 0xFF) - ((expected ushr it) and 0xFF)) <= tol }

    private fun case(name: String): JsonObject =
        vectors.getValue("cases").jsonArray.first { it.str("name") == name }.jsonObject

    private suspend fun check(case: JsonObject, sourceBytes: ByteArray) {
        val name = case.str("name")
        val edit = ImageEditFormat.fromJson(case.getValue("edit").jsonObject)
        val prepared = renderWith(codec, source(sourceBytes), edit, policy)
        val expectedSize = PixelSize(case.getValue("output").int("width"), case.getValue("output").int("height"))
        assertIs<PrepareOutcome.Reencoded>(prepared.outcome, name)
        assertEquals(expectedSize, (prepared.outcome as PrepareOutcome.Reencoded).to, name)
        val decoded = TestImages.decode(bytesOf(prepared))
        assertEquals(expectedSize, PixelSize(decoded.width, decoded.height), "$name: encoded size")
        for (p in case.getValue("probes").jsonArray) {
            val actual = decoded.argb(p.int("x"), p.int("y"))
            assertTrue(
                channelsClose(actual, hex(p.str("color")), tolerance),
                "$name: (${p.int("x")}, ${p.int("y")}) ${p.str("why")}: expected ${p.str("color")}, got #${(actual and 0xFFFFFF).toString(16).padStart(6, '0')}",
            )
        }
        case["text"]?.jsonArray?.forEach { t ->
            val win = t.jsonObject.getValue("window")
            val bg = hex(t.str("background"))
            var left = Int.MAX_VALUE
            var top = Int.MAX_VALUE
            var right = Int.MIN_VALUE
            var bottom = Int.MIN_VALUE
            for (y in win.int("y") until win.int("y") + win.int("height")) {
                for (x in win.int("x") until win.int("x") + win.int("width")) {
                    if (!channelsClose(decoded.argb(x, y), bg, 60)) {
                        left = minOf(left, x); right = maxOf(right, x); top = minOf(top, y); bottom = maxOf(bottom, y)
                    }
                }
            }
            for ((edge, value) in listOf("left" to left, "top" to top, "right" to right, "bottom" to bottom)) {
                val range = t.jsonObject.getValue(edge).jsonArray.map { it.jsonPrimitive.int }
                assertTrue(value in range[0]..range[1], "$name: text ink $edge = $value, expected within $range (ink box $left,$top..$right,$bottom)")
            }
        }
    }

    @Test
    fun marks() = runTest { check(case("marks"), small()) }

    @Test
    fun turnedAndCropped() = runTest { check(case("turned-and-cropped"), small()) }

    @Test
    fun flippedVertically() = runTest { check(case("flipped-vertically"), small()) }

    @Test
    fun largeCropped() = runTest { check(case("large-cropped"), large()) }

    @Test
    fun largeMirrored() = runTest { check(case("large-mirrored"), large()) }

    @Test
    fun everyVectorCaseHasATest() = runTest {
        assertEquals(
            setOf("marks", "turned-and-cropped", "flipped-vertically", "large-cropped", "large-mirrored"),
            vectors.getValue("cases").jsonArray.map { it.str("name") }.toSet(),
        )
    }

    @Test
    fun theEditIsInUprightPixelsWhateverTheExifOrientation() = runTest {
        val smallTurned = smallTurned()
        // The same edit on a file stored turned with EXIF orientation 6 renders exactly like on the upright file.
        assertEquals(ExifOrientation.Rotate90, readImageHeader(smallTurned).orientation)
        check(case("marks"), smallTurned)
        check(case("turned-and-cropped"), smallTurned)
    }

    @Test
    fun anEmptyEditPassesTheOriginalBytesThrough() = runTest {
        val smallTurned = smallTurned()
        val prepared = renderWith(codec, source(smallTurned, "IMG_1.JPG"), ImageEdit(PixelSize(800, 600)), policy)
        assertEquals(PrepareOutcome.Kept(KeepReason.Unedited), prepared.outcome)
        assertContentEquals(smallTurned, bytesOf(prepared), "not decoded, not re-encoded, metadata and all")
        assertEquals("IMG_1.JPG", prepared.fileName)
        // A full-frame crop cuts nothing either.
        val full = ImageEdit(PixelSize(800, 600), crop = stapel.image.edit.EditRect(0f, 0f, 800f, 600f))
        assertContentEquals(smallTurned, bytesOf(renderWith(codec, source(smallTurned), full, policy)))
    }

    @Test
    fun anUneditedPictureLargerThanTheBoxIsDrawnDownToIt() = runTest {
        // The 800 x 600 file, unedited, under the avatar box (512): drawn down, not passed through.
        val smallTurned = smallTurned()
        val prepared = renderWith(codec, source(smallTurned, "IMG_1.JPG"), ImageEdit(PixelSize(800, 600)), DownscalePolicy.Avatar)
        assertIs<PrepareOutcome.Reencoded>(prepared.outcome)
        val header = readImageHeader(bytesOf(prepared))
        assertEquals(PixelSize(512, 384), header.size, "the long side at the avatar box")
    }

    @Test
    fun anEditedPictureIsEncodedOnceInsideTheUploadBox() = runTest {
        val large = large()
        val edit = ImageEditFormat.fromJson(case("large-mirrored").getValue("edit").jsonObject)
        val edited = renderWith(codec, source(large), edit, policy)
        val bytes = bytesOf(edited)
        val header = readImageHeader(bytes)
        assertEquals(ImageFormat.Jpeg, header.format)
        assertEquals(false, header.hasLocation)
        assertTrue(bytes.size <= policy.keepUnderBytes, "under the keep ceiling: ${bytes.size}")
        assertEquals(policy.fit(PixelSize(1440, 1080)), PixelSize(1440, 1080))
        // The uploader's transcoder then sends it as it is: one encode in total.
        val again = prepareWith(codec, ImageSource(edited.fileName, edited.contentType, edited.size, edited.open), policy)
        assertEquals(PrepareOutcome.Kept(KeepReason.AlreadyCompliant), again.outcome)
        assertContentEquals(bytes, bytesOf(again))
    }

    @Test
    fun anEditStripsTheSourceLocation() = runTest {
        val smallTurned = smallTurned()
        val edit = ImageEdit(PixelSize(800, 600), mirrored = true)
        assertEquals(true, readImageHeader(smallTurned).hasLocation, "fixture carries GPS")
        val out = bytesOf(renderWith(codec, source(smallTurned), edit, policy))
        assertFalse(ExifFixtures.contains(out, ExifFixtures.GPS_SENTINEL))
        assertEquals(false, readImageHeader(out).hasLocation)
        assertEquals(ExifOrientation.Normal, readImageHeader(out).orientation)
    }

    @Test
    fun theWorkingCopyIsBoundedAndUpright() = runTest {
        val large = large()
        val smallTurned = smallTurned()
        val copy = workingCopyWith(codec, source(large), 2048)!!
        assertEquals(PixelSize(4000, 3000), copy.display)
        assertEquals(PixelSize(2048, 1536), copy.size)
        val d = TestImages.decode(copy.bytes)
        assertEquals(PixelSize(2048, 1536), PixelSize(d.width, d.height))
        val q = quadrants("large")
        assertTrue(channelsClose(d.argb(100, 100), q[0], tolerance))
        assertTrue(channelsClose(d.argb(1948, 1436), q[3], tolerance))
        val turned = workingCopyWith(codec, source(smallTurned), 2048)!!
        assertEquals(PixelSize(800, 600), turned.display, "the EXIF turn is applied")
        assertEquals(PixelSize(800, 600), turned.size, "never upscaled")
        val t = TestImages.decode(turned.bytes)
        assertTrue(channelsClose(t.argb(50, 50), q[0], tolerance), "upright: top-left is the top-left quadrant")
        assertTrue(channelsClose(t.argb(750, 50), q[1], tolerance))
    }

    @Test
    fun theExportNeverUsesMoreThanTheOutputNeeds() = runTest {
        val large = large()
        // Output 1440 wide from a 4000-wide source: the decode keeps 1440, so 1/2 (2000 px), never the full 4000.
        val probe = codec.probe(source(large), readImageHeader(large))!!
        val plan = ImageEdit(PixelSize(4000, 3000), mirrored = true).exportPlan(policy)
        assertEquals(1440, neededLongEdge(probe, PixelSize(4000, 3000), plan))
        assertEquals(2, editSampleSize(probe.stored, 1440))
        // A crop needs the working resolution (2048 on the long side) and no more.
        val crop = ImageEdit(PixelSize(4000, 3000), crop = stapel.image.edit.EditRect(0f, 0f, 2000f, 1500f)).exportPlan(policy)
        assertEquals(2048, neededLongEdge(probe, PixelSize(4000, 3000), crop))
    }
}
