package stapel.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The shared policy numbers and the box math (the web port copies these vectors). */
class DownscalePolicyTest {
    private val policy = DownscalePolicy.FullHd

    @Test
    fun theFullHdNumbersAreTheOnesTheWebCopies() {
        assertEquals(1920, policy.maxLongEdge)
        assertEquals(1080, policy.maxShortEdge)
        assertEquals(0.80f, policy.jpegQuality)
        assertEquals(1_048_576L, policy.keepUnderBytes)
    }

    @Test
    fun aLandscapePhotoFitsInsideTheBoxByItsShortEdge() {
        assertEquals(PixelSize(1440, 1080), policy.fit(PixelSize(4000, 3000)))
        assertEquals(PixelSize(1620, 1080), policy.fit(PixelSize(6000, 4000)))
        assertEquals(PixelSize(1920, 1080), policy.fit(PixelSize(3840, 2160)))
    }

    @Test
    fun aPortraitPhotoFitsTheBoxInItsOwnOrientation() {
        assertEquals(PixelSize(1080, 1440), policy.fit(PixelSize(3000, 4000)))
        assertEquals(PixelSize(1080, 1920), policy.fit(PixelSize(2160, 3840)))
    }

    @Test
    fun aPanoramaIsLimitedByItsLongEdge() {
        assertEquals(PixelSize(1920, 240), policy.fit(PixelSize(8000, 1000)))
        assertEquals(PixelSize(1728, 1080), policy.fit(PixelSize(1920, 1200)))
    }

    @Test
    fun neverUpscale() {
        assertEquals(PixelSize(640, 480), policy.fit(PixelSize(640, 480)))
        assertEquals(PixelSize(1920, 1080), policy.fit(PixelSize(1920, 1080)))
        assertEquals(PixelSize(1, 1), policy.fit(PixelSize(1, 1)))
    }

    @Test
    fun theAspectIsKeptWithinAPixelAndNeitherSideLeavesTheBox() {
        val sizes = listOf(PixelSize(4032, 3024), PixelSize(3024, 4032), PixelSize(7999, 1234), PixelSize(1081, 1921), PixelSize(5000, 5000))
        for (s in sizes) {
            val t = policy.fit(s)
            assertTrue(t.longEdge <= 1920 && t.shortEdge <= 1080, "$s -> $t leaves the box")
            val expectedHeight = s.height.toDouble() * t.width / s.width
            assertTrue(kotlin.math.abs(expectedHeight - t.height) <= 1.0, "$s -> $t distorts the aspect")
        }
    }

    @Test
    fun aMemoryBoundedDecodeSamplesByThePowerOfTwoThatStaysAboveTheTarget() {
        assertEquals(4, sampleSizeFor(PixelSize(8000, 6000), PixelSize(1440, 1080)))
        assertEquals(2, sampleSizeFor(PixelSize(4000, 3000), PixelSize(1440, 1080)))
        assertEquals(1, sampleSizeFor(PixelSize(1920, 1080), PixelSize(1920, 1080)))
        assertEquals(1, sampleSizeFor(PixelSize(2000, 1100), PixelSize(1920, 1080)))
        // A 48 MP photo for a Full HD target decodes at 1/4 per side: 3 MP, never 48.
        val n = sampleSizeFor(PixelSize(8064, 6048), PixelSize(1440, 1080))
        assertEquals(4, n)
        assertTrue((8064 / n) * (6048 / n) < 4 * 1440 * 1080)
    }

    @Test
    fun aPolicyOutsideItsRangeIsRefused() {
        assertFailsWith<IllegalArgumentException> { DownscalePolicy(maxLongEdge = 100, maxShortEdge = 200) }
        assertFailsWith<IllegalArgumentException> { DownscalePolicy(jpegQuality = 0f) }
        assertFailsWith<IllegalArgumentException> { PixelSize(0, 10) }
    }

    @Test
    fun eachOrientationMapsTheStoredCornersOntoTheDisplayCanvas() {
        // A stored 4 x 2 picture; where does its top-left corner (0, 0) and its top-right (4, 0) land?
        val w = 4
        val h = 2
        fun at(o: ExifOrientation, x: Double, y: Double) = o.matrix(w, h).apply(x, y)
        assertEquals(Pair(0.0, 0.0), at(ExifOrientation.Normal, 0.0, 0.0))
        assertEquals(Pair(4.0, 0.0), at(ExifOrientation.FlipHorizontal, 0.0, 0.0))
        assertEquals(Pair(4.0, 2.0), at(ExifOrientation.Rotate180, 0.0, 0.0))
        assertEquals(Pair(0.0, 2.0), at(ExifOrientation.FlipVertical, 0.0, 0.0))
        // Quarter turns: the display canvas is 2 x 4.
        assertEquals(Pair(2.0, 0.0), at(ExifOrientation.Rotate90, 0.0, 0.0), "clockwise: top-left goes top-right")
        assertEquals(Pair(2.0, 4.0), at(ExifOrientation.Rotate90, 4.0, 0.0), "clockwise: top-right goes bottom-right")
        assertEquals(Pair(0.0, 4.0), at(ExifOrientation.Rotate270, 0.0, 0.0), "counter-clockwise: top-left goes bottom-left")
        assertEquals(Pair(0.0, 0.0), at(ExifOrientation.Transpose, 0.0, 0.0))
        assertEquals(Pair(2.0, 4.0), at(ExifOrientation.Transverse, 0.0, 0.0))
        for (o in ExifOrientation.entries) {
            val (x, y) = at(o, 4.0, 2.0)
            val display = o.displaySize(PixelSize(w, h))
            assertTrue(x in 0.0..display.width.toDouble() && y in 0.0..display.height.toDouble(), "$o leaves the canvas")
        }
    }
}
