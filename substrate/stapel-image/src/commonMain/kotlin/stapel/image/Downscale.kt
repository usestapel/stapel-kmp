package stapel.image

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A pixel size, width × height, both at least 1.
 *
 * @property width pixels across.
 * @property height pixels down.
 */
public data class PixelSize(val width: Int, val height: Int) {
    init {
        require(width > 0 && height > 0) { "PixelSize: both sides must be positive, got ${width}x$height" }
    }

    /** The longer side. */
    public val longEdge: Int get() = max(width, height)

    /** The shorter side. */
    public val shortEdge: Int get() = min(width, height)

    /** The same size with the sides exchanged (a quarter turn). */
    public fun swapped(): PixelSize = PixelSize(height, width)

    /** Debug form, `WxH`. */
    override fun toString(): String = "${width}x$height"
}

/**
 * How a picture is prepared on the device before it is uploaded. The numbers are shared with the
 * web client verbatim; [FullHd] is the default everywhere.
 *
 * - **Box:** the picture is fitted inside a [maxLongEdge] × [maxShortEdge] box in its own
 *   orientation (a portrait photo fits 1080 × 1920, a landscape one 1920 × 1080), aspect kept,
 *   never upscaled ([fit]).
 * - **Encoding:** a re-encoded picture is JPEG at [jpegQuality], or PNG when it has real
 *   transparency ([outputFormatFor]).
 * - **Keep as is:** a picture that already fits, is already JPEG / WebP / HEIC, needs no
 *   orientation fix, carries no location and weighs at most [keepUnderBytes] is sent untouched
 *   ([planTranscode]).
 *
 * @property maxLongEdge the longest side allowed, in pixels.
 * @property maxShortEdge the shortest side allowed, in pixels.
 * @property jpegQuality JPEG quality, 0..1.
 * @property keepUnderBytes the byte ceiling under which a compliant file is sent untouched.
 * @property alwaysReencode true: every picture this device can decode is re-encoded, so no metadata at all
 *   leaves the device (not even a compliant file's camera make or capture time) — [planTranscode] keeps nothing
 *   for compliance and [keepSourceInstead] does not apply. A GIF or an undecodable file is still kept. False by
 *   default (the shared upload rule); the camera seam sets it for its captures.
 */
public data class DownscalePolicy(
    val maxLongEdge: Int = FULL_HD_LONG_EDGE,
    val maxShortEdge: Int = FULL_HD_SHORT_EDGE,
    val jpegQuality: Float = DEFAULT_JPEG_QUALITY,
    val keepUnderBytes: Long = DEFAULT_KEEP_UNDER_BYTES,
    val alwaysReencode: Boolean = false,
) {
    init {
        require(maxLongEdge > 0 && maxShortEdge > 0) { "DownscalePolicy: the box must be positive" }
        require(maxShortEdge <= maxLongEdge) { "DownscalePolicy: maxShortEdge must not exceed maxLongEdge" }
        require(jpegQuality > 0f && jpegQuality <= 1f) { "DownscalePolicy: jpegQuality must be in (0, 1]" }
        require(keepUnderBytes >= 0) { "DownscalePolicy: keepUnderBytes must not be negative" }
    }

    /**
     * The size [size] (already in display orientation) is drawn at: the largest size inside the
     * box that keeps the aspect, or [size] itself when it already fits (never upscaled). Each side
     * is rounded to the nearest pixel and is at least 1.
     */
    public fun fit(size: PixelSize): PixelSize {
        val scale = min(
            1.0,
            min(maxLongEdge.toDouble() / size.longEdge, maxShortEdge.toDouble() / size.shortEdge),
        )
        if (scale >= 1.0) return size
        return PixelSize(
            max(1, (size.width * scale).roundToInt()),
            max(1, (size.height * scale).roundToInt()),
        )
    }

    /** The default policy and its numbers. */
    public companion object {
        /** Full HD long edge. */
        public const val FULL_HD_LONG_EDGE: Int = 1920

        /** Full HD short edge. */
        public const val FULL_HD_SHORT_EDGE: Int = 1080

        /** JPEG quality of a re-encoded picture. */
        public const val DEFAULT_JPEG_QUALITY: Float = 0.80f

        /**
         * 1 MiB. A 1920 × 1080 frame is 2.07 MP; 1 MiB over it is ~4 bits per pixel, above what a
         * quality-0.80 JPEG of a photograph takes (typically 1.5–2.5 bpp, 0.4–0.65 MB). A compliant
         * file under the ceiling is therefore already at or below what a re-encode would produce,
         * and re-encoding it would only add a generation of loss; a compliant file above it is
         * over-quality and a re-encode saves a third or more of the bytes.
         */
        public const val DEFAULT_KEEP_UNDER_BYTES: Long = 1_048_576L

        /** 1920 × 1080, JPEG 0.80, keep under 1 MiB. */
        public val FullHd: DownscalePolicy = DownscalePolicy()

        /** The long side of an avatar: three times a 160 dp profile header picture, above the CDN's avatar tiers. */
        public const val AVATAR_EDGE: Int = 512

        /**
         * An avatar: at most 512 × 512 (an avatar is drawn at most ~160 dp, 3× density), JPEG 0.85, kept
         * as it is only under 256 KiB.
         */
        public val Avatar: DownscalePolicy = DownscalePolicy(AVATAR_EDGE, AVATAR_EDGE, 0.85f, 262_144L)

        /** The longest side of a camera capture: a 12 MP phone photo (4032 × 3024) keeps its pixels. */
        public const val CAPTURE_EDGE: Int = 4096

        /** JPEG quality of a camera capture: high, the upload's own policy downsizes it later. */
        public const val CAPTURE_JPEG_QUALITY: Float = 0.92f

        /**
         * A camera capture on its way out of the camera seam (stapel-ui's `StapelCamera`): at most
         * 4096 × 4096, JPEG 0.92, and never kept under a byte ceiling (0), so a picture is decoded, turned
         * upright and re-encoded with no metadata (the camera seam also sets [alwaysReencode], so not even a
         * re-encode that is not smaller sends the source). Generous on purpose: the app's upload policy
         * ([FullHd], [Avatar]) still applies afterwards.
         */
        public val Capture: DownscalePolicy = DownscalePolicy(CAPTURE_EDGE, CAPTURE_EDGE, CAPTURE_JPEG_QUALITY, 0L)
    }
}

/**
 * The power-of-two subsampling factor for a memory-bounded decode: the largest `n` (1, 2, 4, …) for
 * which [stored] divided by `n` is still at least [target] on both sides, so the decoder never
 * materialises more than about four times the target's pixels (a 48 MP photo for a 2 MP target
 * decodes at 1/4 per side: 3 MP) and the final resample only ever shrinks. Both sizes are in the
 * file's stored orientation.
 */
public fun sampleSizeFor(stored: PixelSize, target: PixelSize): Int {
    var n = 1
    while (stored.width / (n * 2) >= target.width && stored.height / (n * 2) >= target.height) n *= 2
    return n
}
