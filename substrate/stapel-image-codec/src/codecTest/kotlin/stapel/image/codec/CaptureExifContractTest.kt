package stapel.image.codec

import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.PixelSize
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The camera seam's normalisation on every EXIF orientation: the picture comes out upright (each quadrant where
 * the person saw it) with no APP1 segment at all, so neither location nor any IFD0 text leaves the device.
 */
class CaptureExifContractTest : CodecTestBase() {
    private val codec = platformCodec()

    private fun near(a: Int, b: Int): Boolean = listOf(0, 8, 16).all { s ->
        abs(((a ushr s) and 0xFF) - ((b ushr s) and 0xFF)) <= 60
    }

    /** Whether the JPEG [bytes] has a segment [marker] before its scan. */
    private fun hasSegment(bytes: ByteArray, marker: Int): Boolean {
        var i = 2
        while (i + 3 < bytes.size && (bytes[i].toInt() and 0xFF) == 0xFF) {
            val m = bytes[i + 1].toInt() and 0xFF
            if (m == marker) return true
            if (m == 0xDA) return false
            val len = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            i += 2 + len
        }
        return false
    }

    @Test
    fun everyOrientationComesOutUprightWithNoApp1() = runTest {
        val tl = 0xE01010
        val tr = 0x10C010
        val bl = 0x1020E0
        val br = 0xE0E010
        val stored = TestImages.quadrantsJpeg(400, 300, listOf(tl, tr, bl, br))
        // The displayed top-left and top-right quadrants per EXIF orientation 1..8.
        val expect = mapOf(
            1 to (tl to tr), 2 to (tr to tl), 3 to (br to bl), 4 to (bl to br),
            5 to (tl to bl), 6 to (bl to tl), 7 to (br to tr), 8 to (tr to br),
        )
        for ((o, pair) in expect) {
            val input = ExifFixtures.withExif(stored, orientation = o, gps = true)
            assertTrue(ExifFixtures.contains(input, ExifFixtures.GPS_SENTINEL))
            val prepared = prepareWith(
                codec,
                ImageSource("c.jpg", null, input.size.toLong()) { Buffer().apply { write(input) } },
                DownscalePolicy.Capture.copy(alwaysReencode = true),
            )
            val out = readAll(ImageSource(prepared.fileName, prepared.contentType, prepared.size, prepared.open))
            assertFalse(hasSegment(out, 0xE1), "orientation $o: an APP1 (EXIF/XMP) segment left the codec")
            assertFalse(ExifFixtures.contains(out, ExifFixtures.GPS_SENTINEL), "orientation $o: GPS")
            assertFalse(ExifFixtures.contains(out, ExifFixtures.DESC_SENTINEL), "orientation $o: IFD0 text")
            val img = TestImages.decode(out)
            val turned = o >= 5
            assertEquals(if (turned) PixelSize(300, 400) else PixelSize(400, 300), PixelSize(img.width, img.height), "orientation $o size")
            val w = img.width
            val h = img.height
            assertTrue(near(img.argb(w / 4, h / 4), pair.first or OPAQUE), "orientation $o top-left was ${img.argb(w / 4, h / 4).toString(16)}")
            assertTrue(near(img.argb(3 * w / 4, h / 4), pair.second or OPAQUE), "orientation $o top-right")
        }
    }

    private companion object {
        const val OPAQUE: Int = 0xFF000000.toInt()
    }
}
