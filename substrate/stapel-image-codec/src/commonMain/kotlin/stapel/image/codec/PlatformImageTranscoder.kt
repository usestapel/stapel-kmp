package stapel.image.codec

import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.readByteArray
import stapel.image.DownscalePolicy
import stapel.image.ImageFormat
import stapel.image.ImageHeader
import stapel.image.ImageProbe
import stapel.image.ImageSource
import stapel.image.ImageTranscoder
import stapel.image.KeepReason
import stapel.image.OutputFormat
import stapel.image.PixelSize
import stapel.image.PrepareOutcome
import stapel.image.PreparedImage
import stapel.image.TranscodePlan
import stapel.image.keepSourceInstead
import stapel.image.normalizedFileName
import stapel.image.outputFormatFor
import stapel.image.planTranscode
import stapel.image.readImageHeader
import kotlin.coroutines.CoroutineContext

/**
 * The platform [ImageTranscoder]: reads the header, asks the platform decoder for the stored size,
 * orientation and metadata, applies [planTranscode], and — when the plan re-encodes — decodes
 * memory-bounded (never the full resolution of a large photo), turns the pixels upright, resizes
 * into the policy's box and encodes JPEG (or PNG for real transparency) with no metadata at all.
 * A picture this device cannot decode is kept as it is ([KeepReason.Undecodable]).
 *
 * @param ioContext where the blocking decode runs: the app's `StapelDispatchers.io`.
 */
public class PlatformImageTranscoder(private val ioContext: CoroutineContext) : ImageTranscoder {
    /** Prepares [source] under [policy] on [ioContext]. */
    override suspend fun prepare(source: ImageSource, policy: DownscalePolicy): PreparedImage =
        withContext(ioContext) { prepareWith(platformCodec(), source, policy) }
}

/**
 * The platform half: facts before decoding, then one bounded decode into upright pixels. Suspending: the
 * browser decodes and encodes asynchronously (`createImageBitmap`, `OffscreenCanvas.convertToBlob`).
 */
internal interface Codec {
    /** The probe of [source], or null when this platform cannot decode it. */
    suspend fun probe(source: ImageSource, header: ImageHeader): ImageProbe?

    /** [source] decoded, upright and resized to exactly [target]; null when the decode fails. */
    suspend fun render(source: ImageSource, probe: ImageProbe, target: PixelSize): Rendered?

    /**
     * [source] decoded bounded ([neededLongEdge], [editSampleSize]), drawn through [plan] onto a canvas of
     * `plan.output` pixels ([decodedToOutput]; the edit was made against [editSource] upright pixels), then
     * every op of the plan over it; null when the decode fails.
     */
    suspend fun draw(source: ImageSource, probe: ImageProbe, editSource: PixelSize, plan: stapel.image.edit.RenderPlan): Rendered? = null
}

/** Upright pixels of the target size, held until encoded. */
internal interface Rendered : AutoCloseable {
    /** Whether any pixel is not fully opaque; null when not determined. */
    val realAlpha: Boolean?

    /** The pixels encoded as [format] with no metadata ([quality] 0..1 for JPEG). */
    suspend fun encode(format: OutputFormat, quality: Float): ByteArray
}

internal expect fun platformCodec(): Codec

/** How many leading bytes the header reader sees (EXIF is capped at 64 KiB; ICC and XMP may precede it). */
internal const val HEADER_BYTES: Int = 256 * 1024

internal suspend fun prepareWith(codec: Codec, source: ImageSource, policy: DownscalePolicy): PreparedImage {
    val header = readImageHeader(readLeading(source, HEADER_BYTES))
    if (header.format == ImageFormat.Unknown) {
        return PreparedImage.kept(source, KeepReason.Undecodable("not a picture this device recognises"))
    }
    if (header.format == ImageFormat.Gif || header.animated == true) {
        return PreparedImage.kept(source, KeepReason.Animated, header.format)
    }
    val probe = codec.probe(source, header)
        ?: return PreparedImage.kept(source, KeepReason.Undecodable("${header.format} is not decodable on this device"), header.format)
    val plan = when (val p = planTranscode(probe, policy)) {
        is TranscodePlan.Keep -> return PreparedImage.kept(source, p.reason, probe.format)
        is TranscodePlan.Reencode -> p
    }
    val rendered = codec.render(source, probe, plan.target)
        ?: return PreparedImage.kept(source, KeepReason.Undecodable("${probe.format} decode failed"), probe.format)
    val bytes: ByteArray
    val output: OutputFormat
    rendered.use {
        output = outputFormatFor(probe.format, it.realAlpha)
        bytes = it.encode(output, policy.jpegQuality)
    }
    if (!policy.alwaysReencode && keepSourceInstead(probe, plan, bytes.size.toLong())) {
        return PreparedImage.kept(source, KeepReason.SmallerAsIs, probe.format)
    }
    return PreparedImage(
        fileName = normalizedFileName(source.fileName, output.format),
        contentType = output.format.mime,
        size = bytes.size.toLong(),
        outcome = PrepareOutcome.Reencoded(probe.display, plan.target, output),
        open = { bytesSource(bytes) },
    )
}

/** Up to [limit] leading bytes of [source]. */
internal fun readLeading(source: ImageSource, limit: Int): ByteArray {
    val buffer = Buffer()
    source.open().use { raw ->
        var total = 0L
        while (total < limit) {
            val n = raw.readAtMostTo(buffer, limit - total)
            if (n < 0) break
            total += n
        }
    }
    return buffer.readByteArray()
}

/** Every byte of [source] (an encoded file; the decoded pixels are what must stay bounded). */
internal fun readAll(source: ImageSource): ByteArray {
    val buffer = Buffer()
    source.open().use { raw ->
        var n = 0L
        while (n >= 0) n = raw.readAtMostTo(buffer, 64L * 1024)
    }
    return buffer.readByteArray()
}

internal fun bytesSource(bytes: ByteArray): RawSource = Buffer().apply { write(bytes) }
