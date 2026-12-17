package stapel.image

import kotlinx.io.RawSource

/**
 * A picked file before it is prepared: what the app's picker hands over.
 *
 * @property fileName the name as picked (`IMG_0001.HEIC`, `image:1234` from a content URI).
 * @property contentType the picker's MIME type, when it gave one.
 * @property size length in bytes, when known.
 * @property open opens a fresh source over the bytes; the caller closes it. May be called several
 *   times (a header read, a bounds pass, the decode).
 */
public class ImageSource(
    public val fileName: String,
    public val contentType: String?,
    public val size: Long?,
    public val open: () -> RawSource,
) {
    /** Debug form. */
    override fun toString(): String = "ImageSource($fileName, $contentType, $size bytes)"
}

/**
 * The file to upload after preparation: either the source untouched or a re-encoded copy.
 *
 * @property fileName the name to send; its extension matches the bytes ([normalizedFileName]).
 * @property contentType the MIME type of the bytes.
 * @property size length in bytes, when known (always known for a re-encoded copy).
 * @property outcome what preparation did and why.
 * @property open opens a fresh source over the bytes to send; the caller closes it.
 */
public class PreparedImage(
    public val fileName: String,
    public val contentType: String?,
    public val size: Long?,
    public val outcome: PrepareOutcome,
    public val open: () -> RawSource,
) {
    /** Debug form. */
    override fun toString(): String = "PreparedImage($fileName, $contentType, $size bytes, $outcome)"

    /** Constructors. */
    public companion object {
        /** [source] sent as it is, for [reason]; the name gets the extension of [format] when it lacks one. */
        public fun kept(source: ImageSource, reason: KeepReason, format: ImageFormat = ImageFormat.Unknown): PreparedImage =
            PreparedImage(
                fileName = normalizedFileName(source.fileName, format),
                contentType = if (format == ImageFormat.Unknown) source.contentType else format.mime,
                size = source.size,
                outcome = PrepareOutcome.Kept(reason),
                open = source.open,
            )
    }
}

/** What preparing a picture did. */
public sealed interface PrepareOutcome {
    /**
     * The source goes as it is.
     *
     * @property reason why it was not re-encoded.
     */
    public data class Kept(val reason: KeepReason) : PrepareOutcome

    /**
     * The picture was decoded, oriented, resized (when larger than the box) and re-encoded with no
     * metadata.
     *
     * @property from the source's display size.
     * @property to the encoded size.
     * @property format the encoding.
     */
    public data class Reencoded(val from: PixelSize, val to: PixelSize, val format: OutputFormat) : PrepareOutcome
}

/** Why a picture is sent untouched. */
public sealed interface KeepReason {
    /** A GIF, or an animated WebP / PNG: transcoding would keep one frame. */
    public data object Animated : KeepReason

    /** It fits the box, is JPEG / WebP / HEIC, needs no turn, has no location and is small enough. */
    public data object AlreadyCompliant : KeepReason

    /** A re-encode was not needed for size, orientation or metadata and came out no smaller. */
    public data object SmallerAsIs : KeepReason

    /**
     * This device cannot decode it (HEIC on the desktop JVM, a CMYK JPEG, not a picture at all): the
     * server, which decodes more, decides.
     *
     * @property detail what failed.
     */
    public data class Undecodable(val detail: String) : KeepReason

    /** No transcoder is installed ([ImageTranscoder.Passthrough]). */
    public data object NoTranscoder : KeepReason

    /** An edit that changes nothing ([stapel.image.edit.ImageEdit.isEmpty]): the original bytes go untouched. */
    public data object Unedited : KeepReason
}

/**
 * The encoding of a re-encoded picture.
 *
 * @property format the encoded format.
 */
public enum class OutputFormat(public val format: ImageFormat) {
    /** JPEG at the policy's quality. */
    Jpeg(ImageFormat.Jpeg),

    /** PNG, for a picture with real transparency. */
    Png(ImageFormat.Png),
}

/**
 * The device half of the upload policy: decodes, orients, resizes and re-encodes a picked picture
 * ([DownscalePolicy]). Brick domain code compiles against this interface only; the platform
 * implementation is `stapel-image-codec`'s `PlatformImageTranscoder`, installed by the app.
 * Implementations never fail for a picture they cannot decode (they keep it,
 * [KeepReason.Undecodable]); an exception means the source could not be read.
 */
public fun interface ImageTranscoder {
    /** Prepares [source] for upload under [policy]. */
    public suspend fun prepare(source: ImageSource, policy: DownscalePolicy): PreparedImage

    /** Implementations. */
    public companion object {
        /** Keeps every picture as it is (no codec installed). */
        public val Passthrough: ImageTranscoder = ImageTranscoder { source, _ -> PreparedImage.kept(source, KeepReason.NoTranscoder) }
    }
}

/**
 * What a codec knows about a picture before decoding its pixels.
 *
 * @property format the encoded format.
 * @property stored the stored pixel size (before orientation).
 * @property orientation the EXIF orientation.
 * @property byteSize the file length, when known.
 * @property hasLocation whether location metadata travels with the file; null = unknown.
 * @property animated whether it has more than one frame; null = unknown.
 */
public data class ImageProbe(
    val format: ImageFormat,
    val stored: PixelSize,
    val orientation: ExifOrientation,
    val byteSize: Long?,
    val hasLocation: Boolean?,
    val animated: Boolean?,
) {
    /** The size as displayed. */
    public val display: PixelSize get() = orientation.displaySize(stored)
}

/** The decision for one picture. */
public sealed interface TranscodePlan {
    /**
     * Send the source untouched.
     *
     * @property reason why.
     */
    public data class Keep(val reason: KeepReason) : TranscodePlan

    /**
     * Decode, orient and re-encode at [target] (display orientation; equal to the display size when
     * only orientation or metadata required the re-encode).
     *
     * @property target the encoded size.
     */
    public data class Reencode(val target: PixelSize) : TranscodePlan
}

/** The formats sent untouched when compliant: the server decodes them as they are. */
public val KEEPABLE_FORMATS: Set<ImageFormat> = setOf(ImageFormat.Jpeg, ImageFormat.WebP, ImageFormat.Heic)

/**
 * The policy decision, in order:
 * 1. a GIF, or anything known to be animated, is kept ([KeepReason.Animated]) — unknown animation
 *    of a WebP / PNG counts as still (the platform decoders report it);
 * 2. a picture that already fits the box, is in [KEEPABLE_FORMATS], has orientation
 *    [ExifOrientation.Normal], is known to carry no location and is known to weigh at most
 *    [DownscalePolicy.keepUnderBytes] is kept ([KeepReason.AlreadyCompliant]); an unknown size or
 *    an unknown location is not compliant (re-encoding is the side that cannot leak or overshoot);
 * 3. anything else is re-encoded at [DownscalePolicy.fit] of its display size.
 *
 * Under [DownscalePolicy.alwaysReencode] step 2 never keeps.
 */
public fun planTranscode(probe: ImageProbe, policy: DownscalePolicy): TranscodePlan {
    if (probe.format == ImageFormat.Gif || probe.animated == true) return TranscodePlan.Keep(KeepReason.Animated)
    val display = probe.display
    val target = policy.fit(display)
    val bytes = probe.byteSize
    val compliant = !policy.alwaysReencode &&
        target == display &&
        probe.format in KEEPABLE_FORMATS &&
        probe.orientation == ExifOrientation.Normal &&
        probe.hasLocation == false &&
        bytes != null && bytes <= policy.keepUnderBytes
    return if (compliant) TranscodePlan.Keep(KeepReason.AlreadyCompliant) else TranscodePlan.Reencode(target)
}

/**
 * The encoding of a re-encoded picture: PNG when the source format can carry transparency and the
 * decoded pixels have it ([realAlpha] true) or it could not be determined (null — the safe side: a
 * transparent logo never gets a silent black or white underlay), JPEG otherwise.
 */
public fun outputFormatFor(source: ImageFormat, realAlpha: Boolean?): OutputFormat =
    if (source.canCarryAlpha && realAlpha != false) OutputFormat.Png else OutputFormat.Jpeg

/**
 * Whether to send the source after all once the re-encode is done: only when the re-encode was not
 * needed for size, orientation or metadata (the source fits, is upright, carries no location, its
 * length is known) and the encoded bytes are not smaller. A small compliant PNG screenshot stays a
 * PNG instead of growing into a JPEG.
 */
public fun keepSourceInstead(probe: ImageProbe, plan: TranscodePlan.Reencode, encodedBytes: Long): Boolean {
    val sourceBytes = probe.byteSize ?: return false
    return plan.target == probe.display &&
        probe.orientation == ExifOrientation.Normal &&
        probe.hasLocation == false &&
        encodedBytes >= sourceBytes
}

/**
 * [name] with an extension that matches [format]: unchanged when it already ends with one of the
 * format's extensions (`.jpg`/`.jpeg`, `.heic`/`.heif`, …) or the format is unknown; otherwise the
 * format's extension replaces a trailing image extension or is appended. stapel-cdn checks the
 * extension of the name it receives, so a picker name without one (`image:1234`) would be refused.
 */
public fun normalizedFileName(name: String, format: ImageFormat): String {
    if (format == ImageFormat.Unknown) return name
    val base = name.ifBlank { "image" }
    val ext = extensionOf(base)
    if (ext in extensionsOf(format)) return base
    val stem = if (ext != "" && ImageFormat.entries.any { ext in extensionsOf(it) }) base.dropLast(ext.length) else base
    return stem + format.extension
}

/** The lowercase extension of [name], dot included, or `""`. */
public fun extensionOf(name: String): String {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.length - 1) return ""
    val ext = name.substring(dot).lowercase()
    return if (ext.contains('/') || ext.contains(':')) "" else ext
}

private fun extensionsOf(format: ImageFormat): Set<String> = when (format) {
    ImageFormat.Jpeg -> setOf(".jpg", ".jpeg", ".jpe")
    ImageFormat.Heic -> setOf(".heic", ".heif")
    ImageFormat.Unknown -> emptySet()
    else -> setOf(format.extension)
}
