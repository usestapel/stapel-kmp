package stapel.image.codec

import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import stapel.image.DownscalePolicy
import stapel.image.ExifOrientation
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The downscale policy executed by this platform's real codec on real pictures. Fixtures are encoded
 * by the platform's own encoder ([TestImages]) and carry an EXIF block built byte by byte
 * ([ExifFixtures]): orientation, a GPS IFD and an image description, both with ASCII sentinels.
 */
class CodecContractTest : CodecTestBase() {
    private val policy = DownscalePolicy.FullHd
    private val codec = platformCodec()

    private fun source(bytes: ByteArray, name: String = "photo.jpg") =
        ImageSource(name, null, bytes.size.toLong()) { Buffer().apply { write(bytes) } }

    private suspend fun prepare(bytes: ByteArray, name: String = "photo.jpg"): Pair<PreparedImage, ByteArray> {
        val prepared = prepareWith(codec, source(bytes, name), policy)
        return prepared to readAll(ImageSource(prepared.fileName, prepared.contentType, prepared.size, prepared.open))
    }

    private fun close(actual: Int, expected: Int, tolerance: Int = 48): Boolean {
        for (shift in listOf(0, 8, 16, 24)) {
            if (kotlin.math.abs(((actual ushr shift) and 0xFF) - ((expected ushr shift) and 0xFF)) > tolerance) return false
        }
        return true
    }

    @Test
    fun aLargePhotoIsDownscaledIntoTheBoxAsJpeg() = runTest {
        val (prepared, bytes) = prepare(TestImages.jpeg(3200, 2400, RED, BLUE))
        assertEquals(PrepareOutcome.Reencoded(PixelSize(3200, 2400), PixelSize(1440, 1080), OutputFormat.Jpeg), prepared.outcome)
        assertEquals("image/jpeg", prepared.contentType)
        assertEquals(bytes.size.toLong(), prepared.size)
        assertEquals(ImageFormat.Jpeg, readImageHeader(bytes).format)
        val decoded = TestImages.decode(bytes)
        assertEquals(1440, decoded.width)
        assertEquals(1080, decoded.height)
        assertTrue(close(decoded.argb(100, 540), RED), "left stays red")
        assertTrue(close(decoded.argb(1340, 540), BLUE), "right stays blue")
    }

    @Test
    fun exifOrientationIsAppliedBeforeMeasuringAndEncoding() = runTest {
        // Stored landscape, left half red: "turn clockwise" puts red on top of a portrait picture.
        val stored = TestImages.jpeg(3200, 2400, RED, BLUE)
        val (cw, cwBytes) = prepare(ExifFixtures.withExif(stored, orientation = 6, gps = false))
        assertEquals(PrepareOutcome.Reencoded(PixelSize(2400, 3200), PixelSize(1080, 1440), OutputFormat.Jpeg), cw.outcome)
        val up = TestImages.decode(cwBytes)
        assertEquals(PixelSize(1080, 1440), PixelSize(up.width, up.height), "measured after the turn: portrait box")
        assertTrue(close(up.argb(540, 100), RED), "clockwise: the stored left half is on top, was ${up.argb(540, 100).toString(16)}")
        assertTrue(close(up.argb(540, 1340), BLUE), "clockwise: the stored right half is at the bottom")
        assertEquals(ExifOrientation.Normal, readImageHeader(cwBytes).orientation, "the output says upright, so nobody turns it twice")

        val (_, ccwBytes) = prepare(ExifFixtures.withExif(stored, orientation = 8, gps = false))
        val ccw = TestImages.decode(ccwBytes)
        assertTrue(close(ccw.argb(540, 100), BLUE), "counter-clockwise: the stored right half is on top")
        assertTrue(close(ccw.argb(540, 1340), RED))
    }

    @Test
    fun aSmallTurnedPictureIsTurnedButNeverUpscaled() = runTest {
        val (prepared, bytes) = prepare(ExifFixtures.withExif(TestImages.jpeg(400, 200, RED, BLUE), orientation = 6, gps = false))
        assertEquals(PrepareOutcome.Reencoded(PixelSize(200, 400), PixelSize(200, 400), OutputFormat.Jpeg), prepared.outcome)
        val d = TestImages.decode(bytes)
        assertEquals(PixelSize(200, 400), PixelSize(d.width, d.height))
        assertTrue(close(d.argb(100, 20), RED))
    }

    @Test
    fun locationAndOtherMetadataDoNotSurviveTheReencode() = runTest {
        val input = ExifFixtures.withExif(TestImages.jpeg(3200, 2400, RED, BLUE), orientation = 6, gps = true)
        assertTrue(ExifFixtures.contains(input, ExifFixtures.GPS_SENTINEL), "the fixture carries GPS")
        assertTrue(ExifFixtures.contains(input, ExifFixtures.DESC_SENTINEL))
        assertEquals(true, readImageHeader(input).hasLocation)
        TestImages.locationByPlatform(input)?.let { assertTrue(it, "the platform's own reader sees the fixture's location") }

        val (_, output) = prepare(input)
        assertFalse(ExifFixtures.contains(output, ExifFixtures.GPS_SENTINEL), "GPS bytes survived")
        assertFalse(ExifFixtures.contains(output, ExifFixtures.DESC_SENTINEL), "source metadata survived")
        assertEquals(false, readImageHeader(output).hasLocation)
        TestImages.locationByPlatform(output)?.let { assertFalse(it, "the platform's own reader finds a location") }
    }

    @Test
    fun aCameraCaptureComesOutUprightWithNoMetadataAtItsOwnSize() = runTest {
        // What stapel-ui's camera seam runs on a system camera's file: a turned photo with location and a description.
        val input = ExifFixtures.withExif(TestImages.jpeg(800, 600, RED, BLUE), orientation = 6, gps = true)
        val prepared = prepareWith(codec, source(input, "capture.jpg"), DownscalePolicy.Capture)
        val output = readAll(ImageSource(prepared.fileName, prepared.contentType, prepared.size, prepared.open))
        assertEquals(PrepareOutcome.Reencoded(PixelSize(600, 800), PixelSize(600, 800), OutputFormat.Jpeg), prepared.outcome)
        assertEquals("image/jpeg", prepared.contentType)
        val up = TestImages.decode(output)
        assertEquals(PixelSize(600, 800), PixelSize(up.width, up.height), "never downscaled under the 4096 box")
        assertTrue(close(up.argb(300, 40), RED), "pixels upright: the stored left half is on top")
        assertEquals(ExifOrientation.Normal, readImageHeader(output).orientation, "the orientation tag is reset")
        assertFalse(ExifFixtures.contains(output, ExifFixtures.GPS_SENTINEL), "no location")
        assertFalse(ExifFixtures.contains(output, ExifFixtures.DESC_SENTINEL), "no other metadata")
    }

    @Test
    fun alwaysReencodeSendsNoMetadataEvenForAnUprightLocationFreePicture() = runTest {
        // Upright, small, no location, but a description: the shared rule may send it as it is; a capture may not.
        val input = ExifFixtures.withExif(TestImages.jpeg(800, 600, RED, BLUE), orientation = 1, gps = false)
        assertTrue(ExifFixtures.contains(input, ExifFixtures.DESC_SENTINEL))
        val prepared = prepareWith(codec, source(input, "capture.jpg"), DownscalePolicy.Capture.copy(alwaysReencode = true))
        val output = readAll(ImageSource(prepared.fileName, prepared.contentType, prepared.size, prepared.open))
        assertEquals(PrepareOutcome.Reencoded(PixelSize(800, 600), PixelSize(800, 600), OutputFormat.Jpeg), prepared.outcome)
        assertFalse(ExifFixtures.contains(output, ExifFixtures.DESC_SENTINEL), "no metadata at all")

        val small = TestImages.jpeg(800, 600, RED, BLUE)
        val kept = prepareWith(codec, source(small), DownscalePolicy.FullHd.copy(alwaysReencode = true))
        assertIs<PrepareOutcome.Reencoded>(kept.outcome, "even a compliant file under the byte ceiling")
    }

    @Test
    fun aCompliantPictureWithALocationIsReencodedNotSent() = runTest {
        val input = ExifFixtures.withExif(TestImages.jpeg(800, 600, RED, BLUE), orientation = 1, gps = true)
        val (prepared, output) = prepare(input)
        assertEquals(PrepareOutcome.Reencoded(PixelSize(800, 600), PixelSize(800, 600), OutputFormat.Jpeg), prepared.outcome)
        assertFalse(ExifFixtures.contains(output, ExifFixtures.GPS_SENTINEL))
    }

    @Test
    fun aSmallCompliantJpegIsSentByteForByte() = runTest {
        val input = TestImages.jpeg(800, 600, RED, BLUE)
        assertEquals(false, readImageHeader(input).hasLocation, "fixture precondition: no location")
        val (prepared, output) = prepare(input, "IMG_0001.JPG")
        assertEquals(PrepareOutcome.Kept(KeepReason.AlreadyCompliant), prepared.outcome)
        assertContentEquals(input, output)
        assertEquals("IMG_0001.JPG", prepared.fileName)
    }

    @Test
    fun realTransparencyKeepsPngAtTheReducedSize() = runTest {
        val (prepared, bytes) = prepare(TestImages.png(2400, 1200, CLEAR, RED), "logo.png")
        assertEquals(PrepareOutcome.Reencoded(PixelSize(2400, 1200), PixelSize(1920, 960), OutputFormat.Png), prepared.outcome)
        assertEquals("logo.png", prepared.fileName)
        assertEquals(ImageFormat.Png, readImageHeader(bytes).format)
        val d = TestImages.decode(bytes)
        assertEquals(PixelSize(1920, 960), PixelSize(d.width, d.height))
        assertEquals(0, d.argb(200, 480) ushr 24, "the transparent half stays transparent, no underlay")
        assertTrue(close(d.argb(1700, 480), RED))
    }

    @Test
    fun anOpaquePngWithAnAlphaChannelBecomesJpeg() = runTest {
        val (prepared, bytes) = prepare(TestImages.png(2400, 1200, RED, BLUE), "shot.png")
        assertEquals(PrepareOutcome.Reencoded(PixelSize(2400, 1200), PixelSize(1920, 960), OutputFormat.Jpeg), prepared.outcome)
        assertEquals("shot.jpg", prepared.fileName)
        assertEquals(ImageFormat.Jpeg, readImageHeader(bytes).format)
    }

    @Test
    fun aGifIsNeverDecodedOrTranscoded() = runTest {
        val gif = "GIF89a".encodeToByteArray() + byteArrayOf(0x40, 0x1F, 0x40, 0x1F) + ByteArray(32) { 7 }
        val (prepared, output) = prepare(gif, "anim")
        assertEquals(PrepareOutcome.Kept(KeepReason.Animated), prepared.outcome)
        assertContentEquals(gif, output)
        assertEquals("anim.gif", prepared.fileName)
    }

    @Test
    fun whatThisDeviceCannotDecodeIsLeftToTheServer() = runTest {
        val notAPicture = "%PDF-1.7 not a picture".encodeToByteArray()
        val (prepared, output) = prepare(notAPicture, "doc.pdf")
        assertIs<KeepReason.Undecodable>((prepared.outcome as PrepareOutcome.Kept).reason)
        assertContentEquals(notAPicture, output)
        // A JPEG header over garbage: recognised, not decodable — kept, never an error.
        val broken = ExifFixtures.headerOnlyJpeg(4000, 3000)
        val (keptBroken, _) = prepare(broken)
        assertIs<PrepareOutcome.Kept>(keptBroken.outcome)
    }

    @Test
    fun theTranscoderRunsOnTheGivenContext() = runTest {
        val prepared = PlatformImageTranscoder(coroutineContext).prepare(source(TestImages.jpeg(3200, 2400, RED, BLUE)), policy)
        assertEquals(PixelSize(1440, 1080), (prepared.outcome as PrepareOutcome.Reencoded).to)
    }

    private companion object {
        const val RED: Int = 0xFFE01010.toInt()
        const val BLUE: Int = 0xFF1020E0.toInt()
        const val CLEAR: Int = 0x00000000
    }
}
