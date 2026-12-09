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
 * too): WebP input, which the desktop JVM cannot decode, and a format the browser cannot decode at all.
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

        fun coroutineContextOfTest() = kotlin.coroutines.EmptyCoroutineContext
    }
}
