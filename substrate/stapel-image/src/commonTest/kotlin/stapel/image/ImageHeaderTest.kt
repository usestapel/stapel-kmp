package stapel.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The header reader on real file structures (built in [ExifFixtures]). */
class ImageHeaderTest {
    private val plain = ExifFixtures.headerOnlyJpeg(4000, 3000)

    @Test
    fun aJpegWithoutExifIsUprightAndCarriesNoLocation() {
        val h = readImageHeader(plain)
        assertEquals(ImageFormat.Jpeg, h.format)
        assertEquals(PixelSize(4000, 3000), h.size)
        assertEquals(ExifOrientation.Normal, h.orientation)
        assertEquals(false, h.hasLocation)
        assertEquals(false, h.hasAlpha)
    }

    @Test
    fun theExifOrientationIsReadInBothByteOrders() {
        for (little in listOf(true, false)) {
            for (tag in 1..8) {
                val h = readImageHeader(ExifFixtures.withExif(plain, tag, gps = false, little = little))
                assertEquals(ExifOrientation.fromTag(tag), h.orientation, "tag $tag, little=$little")
                assertEquals(false, h.hasLocation)
            }
        }
    }

    @Test
    fun aGpsBlockIsLocationMetadata() {
        val h = readImageHeader(ExifFixtures.withExif(plain, 6, gps = true))
        assertEquals(true, h.hasLocation)
        assertEquals(ExifOrientation.Rotate90, h.orientation)
        assertEquals(PixelSize(4000, 3000), h.size)
    }

    @Test
    fun anXmpBlockMakesLocationUnknownNotAbsent() {
        val xmp = "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta/>".encodeToByteArray()
        val h = readImageHeader(ExifFixtures.withApp1(plain, xmp))
        assertNull(h.hasLocation)
    }

    @Test
    fun anExifBlockCutOffByTheReadIsUnknown() {
        val withExif = ExifFixtures.withExif(plain, 6, gps = true)
        val h = readImageHeader(withExif.copyOfRange(0, 30))
        assertEquals(ImageFormat.Jpeg, h.format)
        assertNull(h.hasLocation)
        assertNull(h.orientation)
        assertNull(h.size)
    }

    @Test
    fun formatsAreRecognisedByTheirMagicBytes() {
        val png = byteArrayOf(0x89.toByte()) + "PNG\r\n\u001A\n".encodeToByteArray() +
            byteArrayOf(0, 0, 0, 13) + "IHDR".encodeToByteArray() + byteArrayOf(0, 0, 2, 0, 0, 0, 1, 0, 8, 6, 0, 0, 0) +
            byteArrayOf(0, 0, 0, 0) + byteArrayOf(0, 0, 0, 0) + "IDAT".encodeToByteArray()
        val p = readImageHeader(png)
        assertEquals(ImageFormat.Png, p.format)
        assertEquals(PixelSize(512, 256), p.size)
        assertEquals(true, p.hasAlpha, "colour type 6 has an alpha channel")
        assertEquals(false, p.animated)

        val gif = "GIF89a".encodeToByteArray() + byteArrayOf(10, 0, 20, 0)
        assertEquals(ImageFormat.Gif, readImageHeader(gif).format)
        assertEquals(PixelSize(10, 20), readImageHeader(gif).size)

        val vp8x = "RIFF".encodeToByteArray() + byteArrayOf(0, 0, 0, 0) + "WEBPVP8X".encodeToByteArray() +
            byteArrayOf(10, 0, 0, 0, 0x12, 0, 0, 0, 99, 0, 0, 49, 0, 0)
        val w = readImageHeader(vp8x)
        assertEquals(ImageFormat.WebP, w.format)
        assertEquals(PixelSize(100, 50), w.size)
        assertEquals(true, w.animated)
        assertEquals(true, w.hasAlpha)
        assertEquals(false, w.hasLocation)

        val heic = byteArrayOf(0, 0, 0, 24) + "ftypheic".encodeToByteArray() + byteArrayOf(0, 0, 0, 0) + "mif1heic".encodeToByteArray()
        assertEquals(ImageFormat.Heic, readImageHeader(heic).format)
        val avif = byteArrayOf(0, 0, 0, 20) + "ftypavif".encodeToByteArray() + byteArrayOf(0, 0, 0, 0) + "mif1".encodeToByteArray()
        assertEquals(ImageFormat.Avif, readImageHeader(avif).format)

        assertEquals(ImageFormat.Unknown, readImageHeader("%PDF-1.7".encodeToByteArray()).format)
        assertEquals(ImageFormat.Unknown, readImageHeader(ByteArray(0)).format)
    }

    @Test
    fun aFileNameGetsTheExtensionOfItsBytes() {
        assertEquals("image:1234.jpg", normalizedFileName("image:1234", ImageFormat.Jpeg))
        assertEquals("IMG_1.JPEG", normalizedFileName("IMG_1.JPEG", ImageFormat.Jpeg))
        assertEquals("photo.jpg", normalizedFileName("photo.png", ImageFormat.Jpeg))
        assertEquals("IMG_2.png", normalizedFileName("IMG_2.HEIC", ImageFormat.Png))
        assertEquals("notes.v2.jpg", normalizedFileName("notes.v2", ImageFormat.Jpeg))
        assertEquals("image.jpg", normalizedFileName("", ImageFormat.Jpeg))
        assertEquals("doc", normalizedFileName("doc", ImageFormat.Unknown))
    }
}
