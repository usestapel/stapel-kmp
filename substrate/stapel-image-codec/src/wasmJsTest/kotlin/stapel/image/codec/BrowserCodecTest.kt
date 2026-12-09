package stapel.image.codec

import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import stapel.image.DownscalePolicy
import stapel.image.ImageFormat
import stapel.image.ImageSource
import stapel.image.KeepReason
import stapel.image.OutputFormat
import stapel.image.PixelSize
import stapel.image.PrepareOutcome
import stapel.image.PreparedImage
import stapel.image.readImageHeader
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What only the browser codec has to answer, on top of the shared contract (`src/codecTest`, which runs here
 * too and already covers EXIF orientations 6 and 8 with swapped output dimensions, a PNG with real
 * transparency and a JPEG above the Full HD box): WebP input, which the desktop JVM cannot decode, a format
 * the browser cannot decode at all, every other EXIF orientation (mirrors included, both byte orders), partial
 * alpha and a portrait above the box.
 */
class BrowserCodecTest {
    private fun source(bytes: ByteArray, name: String) = ImageSource(name, null, bytes.size.toLong()) { Buffer().apply { write(bytes) } }

    private suspend fun prepare(bytes: ByteArray, name: String): Pair<PreparedImage, ByteArray> {
        val prepared = PlatformImageTranscoder(coroutineContextOfTest()).prepare(source(bytes, name), DownscalePolicy.FullHd)
        return prepared to readAll(ImageSource(prepared.fileName, prepared.contentType, prepared.size, prepared.open))
    }

    private fun close(actual: Int, expected: Int, tolerance: Int = 48): Boolean =
        listOf(0, 8, 16, 24).all { kotlin.math.abs(((actual ushr it) and 0xFF) - ((expected ushr it) and 0xFF)) <= tolerance }

    @Test
    fun aLargeOpaqueWebpBecomesAJpegInsideTheBox() = runTest {
        val webp = TestImages.webp(2400, 1200, RED, BLUE)
        assertEquals(ImageFormat.WebP, readImageHeader(webp).format, "fixture precondition: Chrome encoded WebP")
        val (prepared, bytes) = prepare(webp, "shot.webp")
        assertEquals(PrepareOutcome.Reencoded(PixelSize(2400, 1200), PixelSize(1920, 960), OutputFormat.Jpeg), prepared.outcome)
        assertEquals("shot.jpg", prepared.fileName)
        val d = TestImages.decode(bytes)
        assertEquals(PixelSize(1920, 960), PixelSize(d.width, d.height))
        assertTrue(close(d.argb(100, 480), RED))
        assertTrue(close(d.argb(1820, 480), BLUE))
    }

    @Test
    fun aTransparentWebpBecomesAPng() = runTest {
        val (prepared, bytes) = prepare(TestImages.webp(2400, 1200, CLEAR, RED), "sticker.webp")
        assertEquals(PrepareOutcome.Reencoded(PixelSize(2400, 1200), PixelSize(1920, 960), OutputFormat.Png), prepared.outcome)
        assertEquals("sticker.png", prepared.fileName)
        val d = TestImages.decode(bytes)
        assertEquals(0, d.argb(200, 480) ushr 24, "the transparent half stays transparent")
        assertTrue(close(d.argb(1700, 480), RED))
    }

    /**
     * HEIC: recognised by the header, not decodable by Chromium (`createImageBitmap` rejects it). The answer
     * is explicit and the same as on the desktop JVM: the file is kept byte for byte with
     * `KeepReason.Undecodable`, never an error, and the server decides. (A browser that decodes HEIC, Safari
     * 17+, takes the probe's decode path and re-encodes it.)
     */
    @Test
    fun heicIsKeptForTheServerWhenTheBrowserCannotDecodeIt() = runTest {
        val heic = isoBmff("heic") + ByteArray(512) { (it * 31).toByte() }
        assertEquals(ImageFormat.Heic, readImageHeader(heic).format, "fixture precondition: an HEIC header")
        val (prepared, output) = prepare(heic, "IMG_0001.HEIC")
        assertEquals(PrepareOutcome.Kept(KeepReason.Undecodable("${ImageFormat.Heic} is not decodable on this device")), prepared.outcome)
        assertContentEquals(heic, output)
        assertEquals("IMG_0001.HEIC", prepared.fileName)
    }

    /**
     * Every EXIF orientation on a picture of four distinct quadrants: canvas-encoded JPEGs carry no EXIF, so
     * the block is written by hand ([ExifFixtures]) in both byte orders. Each corner of the output must hold
     * the stored quadrant the orientation brings there, and 5–8 swap width and height (1 is already upright
     * and kept as it is).
     */
    @Test
    fun everyExifOrientationLandsTheStoredQuadrantsUpright() = runTest {
        val stored = TestImages.quadrantsJpeg(800, 600, listOf(RED, GREEN, BLUE, YELLOW))
        // Displayed top-left, top-right, bottom-left, bottom-right as stored quadrants (0 TL, 1 TR, 2 BL, 3 BR).
        val corners = mapOf(
            1 to listOf(0, 1, 2, 3), 2 to listOf(1, 0, 3, 2), 3 to listOf(3, 2, 1, 0), 4 to listOf(2, 3, 0, 1),
            5 to listOf(0, 2, 1, 3), 6 to listOf(2, 0, 3, 1), 7 to listOf(3, 1, 2, 0), 8 to listOf(1, 3, 0, 2),
        )
        val colors = listOf(RED, GREEN, BLUE, YELLOW)
        for (little in listOf(true, false)) {
            for ((orientation, expected) in corners) {
                val (prepared, bytes) = prepare(ExifFixtures.withExif(stored, orientation, gps = false, little = little), "q.jpg")
                val turned = orientation >= 5
                val size = if (turned) PixelSize(600, 800) else PixelSize(800, 600)
                val label = "orientation $orientation (${if (little) "II" else "MM"})"
                val outcome = if (orientation == 1) PrepareOutcome.Kept(KeepReason.AlreadyCompliant) else PrepareOutcome.Reencoded(size, size, OutputFormat.Jpeg)
                assertEquals(outcome, prepared.outcome, label)
                val d = TestImages.decode(bytes)
                assertEquals(size, PixelSize(d.width, d.height), label)
                val points = listOf(
                    d.width / 4 to d.height / 4, d.width * 3 / 4 to d.height / 4,
                    d.width / 4 to d.height * 3 / 4, d.width * 3 / 4 to d.height * 3 / 4,
                )
                points.forEachIndexed { corner, (x, y) ->
                    val want = colors[expected[corner]]
                    assertTrue(close(d.argb(x, y), want), "$label corner $corner: ${d.argb(x, y).toString(16)} != ${want.toString(16)}")
                }
            }
        }
    }

    @Test
    fun partialAlphaSurvivesAsPng() = runTest {
        val (prepared, bytes) = prepare(TestImages.png(2400, 1200, HALF_RED, CLEAR), "glass.png")
        assertEquals(PrepareOutcome.Reencoded(PixelSize(2400, 1200), PixelSize(1920, 960), OutputFormat.Png), prepared.outcome)
        val d = TestImages.decode(bytes)
        val left = d.argb(400, 480)
        assertTrue(kotlin.math.abs((left ushr 24) - 0x80) <= 4, "half alpha kept, was ${(left ushr 24).toString(16)}")
        assertTrue(close(left or 0xFF000000.toInt(), RED), "the colour under the alpha is kept, was ${left.toString(16)}")
        assertEquals(0, d.argb(1700, 480) ushr 24)
    }

    @Test
    fun aPortraitAboveTheBoxIsDownscaledWithItsAspect() = runTest {
        val (prepared, bytes) = prepare(TestImages.jpeg(1500, 4000, RED, BLUE), "tall.jpg")
        assertEquals(PrepareOutcome.Reencoded(PixelSize(1500, 4000), PixelSize(720, 1920), OutputFormat.Jpeg), prepared.outcome)
        val d = TestImages.decode(bytes)
        assertEquals(PixelSize(720, 1920), PixelSize(d.width, d.height))
        assertTrue(close(d.argb(100, 960), RED))
        assertTrue(close(d.argb(620, 960), BLUE))
    }

    /** An `ftyp` box naming [brand] as the major and a compatible brand. */
    private fun isoBmff(brand: String): ByteArray {
        val body = "ftyp".encodeToByteArray() + brand.encodeToByteArray() + byteArrayOf(0, 0, 0, 0) +
            "mif1".encodeToByteArray() + brand.encodeToByteArray()
        val size = body.size + 4
        return byteArrayOf(0, 0, 0, size.toByte()) + body
    }

    private companion object {
        const val RED: Int = 0xFFE01010.toInt()
        const val BLUE: Int = 0xFF1020E0.toInt()
        const val CLEAR: Int = 0x00000000
        const val GREEN: Int = 0xFF10C010.toInt()
        const val YELLOW: Int = 0xFFE0E010.toInt()
        const val HALF_RED: Int = 0x80E01010.toInt()

        fun coroutineContextOfTest() = kotlin.coroutines.EmptyCoroutineContext
    }
}
