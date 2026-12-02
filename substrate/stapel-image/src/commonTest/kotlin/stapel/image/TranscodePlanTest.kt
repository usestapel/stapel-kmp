package stapel.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The policy decision: what is kept, what is re-encoded, and in which format. */
class TranscodePlanTest {
    private val policy = DownscalePolicy.FullHd

    private fun probe(
        format: ImageFormat = ImageFormat.Jpeg,
        stored: PixelSize = PixelSize(800, 600),
        orientation: ExifOrientation = ExifOrientation.Normal,
        bytes: Long? = 200_000,
        location: Boolean? = false,
        animated: Boolean? = false,
    ) = ImageProbe(format, stored, orientation, bytes, location, animated)

    @Test
    fun aSmallUprightJpegWithoutLocationIsSentUntouched() {
        assertEquals(TranscodePlan.Keep(KeepReason.AlreadyCompliant), planTranscode(probe(), policy))
        assertEquals(TranscodePlan.Keep(KeepReason.AlreadyCompliant), planTranscode(probe(format = ImageFormat.WebP), policy))
        assertEquals(TranscodePlan.Keep(KeepReason.AlreadyCompliant), planTranscode(probe(format = ImageFormat.Heic), policy))
        assertEquals(TranscodePlan.Keep(KeepReason.AlreadyCompliant), planTranscode(probe(bytes = 1_048_576), policy))
    }

    @Test
    fun aCompliantFileOverTheByteThresholdIsReencodedAtItsOwnSize() {
        assertEquals(TranscodePlan.Reencode(PixelSize(800, 600)), planTranscode(probe(bytes = 1_048_577), policy))
    }

    @Test
    fun locationMetadataIsNeverSentEvenOnACompliantFile() {
        assertEquals(TranscodePlan.Reencode(PixelSize(800, 600)), planTranscode(probe(location = true), policy))
        assertEquals(TranscodePlan.Reencode(PixelSize(800, 600)), planTranscode(probe(location = null), policy), "unknown counts as present")
    }

    @Test
    fun anUnmeasuredSizeIsNotCompliant() {
        assertEquals(TranscodePlan.Reencode(PixelSize(800, 600)), planTranscode(probe(bytes = null), policy))
    }

    @Test
    fun orientationIsAppliedBeforeMeasuring() {
        // Stored landscape 4000 x 3000 with "turn clockwise": displayed portrait, so the box is 1080 x 1920.
        val plan = planTranscode(probe(stored = PixelSize(4000, 3000), orientation = ExifOrientation.Rotate90), policy)
        assertEquals(TranscodePlan.Reencode(PixelSize(1080, 1440)), plan)
        // A compliant size with a turn still needs pixels turned (the server is not trusted to read EXIF).
        val small = planTranscode(probe(stored = PixelSize(800, 600), orientation = ExifOrientation.Rotate270), policy)
        assertEquals(TranscodePlan.Reencode(PixelSize(600, 800)), small)
    }

    @Test
    fun aLargePictureIsResizedIntoTheBoxWhateverItsFormat() {
        for (format in listOf(ImageFormat.Jpeg, ImageFormat.Png, ImageFormat.WebP, ImageFormat.Heic, ImageFormat.Bmp)) {
            assertEquals(TranscodePlan.Reencode(PixelSize(1920, 1080)), planTranscode(probe(format, PixelSize(3840, 2160)), policy))
        }
    }

    @Test
    fun aPngIsNotKeptByTheThresholdButBySizeAfterTheEncode() {
        val p = probe(format = ImageFormat.Png, bytes = 50_000)
        val plan = planTranscode(p, policy)
        assertEquals(TranscodePlan.Reencode(PixelSize(800, 600)), plan)
        assertTrue(keepSourceInstead(p, plan as TranscodePlan.Reencode, encodedBytes = 60_000))
        assertFalse(keepSourceInstead(p, plan, encodedBytes = 40_000))
        // Never when the re-encode was needed: resized, turned, or location stripped.
        val big = probe(format = ImageFormat.Png, stored = PixelSize(3000, 2000), bytes = 50_000)
        assertFalse(keepSourceInstead(big, planTranscode(big, policy) as TranscodePlan.Reencode, 10_000_000))
        val located = probe(format = ImageFormat.Png, bytes = 50_000, location = true)
        assertFalse(keepSourceInstead(located, planTranscode(located, policy) as TranscodePlan.Reencode, 10_000_000))
        val turned = probe(format = ImageFormat.Png, bytes = 50_000, orientation = ExifOrientation.Rotate180)
        assertFalse(keepSourceInstead(turned, planTranscode(turned, policy) as TranscodePlan.Reencode, 10_000_000))
    }

    @Test
    fun animatedPicturesAreNeverTranscoded() {
        assertEquals(TranscodePlan.Keep(KeepReason.Animated), planTranscode(probe(format = ImageFormat.Gif, stored = PixelSize(4000, 3000)), policy))
        assertEquals(TranscodePlan.Keep(KeepReason.Animated), planTranscode(probe(format = ImageFormat.Gif, animated = null), policy))
        assertEquals(TranscodePlan.Keep(KeepReason.Animated), planTranscode(probe(format = ImageFormat.WebP, animated = true, location = true), policy))
    }

    @Test
    fun realTransparencyKeepsAnAlphaCapableFormat() {
        assertEquals(OutputFormat.Png, outputFormatFor(ImageFormat.Png, realAlpha = true))
        assertEquals(OutputFormat.Png, outputFormatFor(ImageFormat.Png, realAlpha = null), "undetermined alpha is the safe side")
        assertEquals(OutputFormat.Jpeg, outputFormatFor(ImageFormat.Png, realAlpha = false))
        assertEquals(OutputFormat.Png, outputFormatFor(ImageFormat.WebP, realAlpha = true))
        assertEquals(OutputFormat.Jpeg, outputFormatFor(ImageFormat.Jpeg, realAlpha = null), "a JPEG cannot be transparent")
    }

    @Test
    fun withoutATranscoderTheSourceIsKeptUnderANameTheServerAccepts() = kotlinx.coroutines.test.runTest {
        val source = ImageSource("pick", "image/jpeg", 3) { kotlinx.io.Buffer().apply { write(byteArrayOf(1, 2, 3)) } }
        val prepared = ImageTranscoder.Passthrough.prepare(source, policy)
        assertEquals(PrepareOutcome.Kept(KeepReason.NoTranscoder), prepared.outcome)
        assertEquals("pick", prepared.fileName)
        val named = PreparedImage.kept(source, KeepReason.Animated, ImageFormat.Gif)
        assertEquals("pick.gif", named.fileName)
        assertEquals("image/gif", named.contentType)
    }
}
