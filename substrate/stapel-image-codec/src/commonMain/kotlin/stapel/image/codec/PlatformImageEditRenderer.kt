package stapel.image.codec

import kotlinx.coroutines.withContext
import stapel.image.DownscalePolicy
import stapel.image.ImageFormat
import stapel.image.ImageProbe
import stapel.image.ImageSource
import stapel.image.KeepReason
import stapel.image.OrientationMatrix
import stapel.image.OutputFormat
import stapel.image.PixelSize
import stapel.image.PrepareOutcome
import stapel.image.PreparedImage
import stapel.image.edit.EditGeometry
import stapel.image.edit.ImageEdit
import stapel.image.edit.ImageEditRenderer
import stapel.image.edit.RenderPlan
import stapel.image.edit.WorkingCopy
import stapel.image.edit.exportPlan
import stapel.image.edit.renderPlan
import stapel.image.edit.scaleMatrix
import stapel.image.edit.then
import stapel.image.normalizedFileName
import stapel.image.outputFormatFor
import stapel.image.readImageHeader
import kotlin.coroutines.CoroutineContext
import kotlin.math.max
import kotlin.math.min

/**
 * The platform [ImageEditRenderer]: decodes memory-bounded for the working resolution
 * ([EditGeometry.WORKING_LONG_EDGE]), draws the picture through the edit's plan (EXIF orientation,
 * turns, mirror, crop, output scale as one affine map, one resample) and the marks over it with the
 * platform's own canvas — Android `Canvas`, iOS CoreGraphics + CoreText, desktop Java2D — from the
 * same [stapel.image.edit.DrawOp] list the editor's preview draws.
 *
 * @param ioContext where the blocking decode runs: the app's `StapelDispatchers.io`.
 */
public class PlatformImageEditRenderer(private val ioContext: CoroutineContext) : ImageEditRenderer {
    /** The upright working copy of [source] under [maxLongEdge], JPEG 0.92 (PNG when transparent). */
    override suspend fun workingCopy(source: ImageSource, maxLongEdge: Int): WorkingCopy? =
        withContext(ioContext) { workingCopyWith(platformCodec(), source, maxLongEdge) }

    /** [edit] applied to [source] under [policy] (see [ImageEditRenderer.render]). */
    override suspend fun render(source: ImageSource, edit: ImageEdit, policy: DownscalePolicy): PreparedImage =
        withContext(ioContext) { renderWith(platformCodec(), source, edit, policy) }
}

/** JPEG quality of a working copy: it is only looked at, never sent. */
internal const val WORKING_QUALITY: Float = 0.92f

/** The lowest JPEG quality the export steps down to while the file is above the keep ceiling. */
internal const val MIN_EXPORT_QUALITY: Float = 0.5f

/** The step of that descent. */
internal const val QUALITY_STEP: Float = 0.1f

/**
 * The map from the pixels a codec decoded ([decoded], stored orientation unless [decodedUpright])
 * to the output of [plan], for an edit made against a source of [editSource] upright pixels whose
 * real upright size is the probe's display size.
 */
internal fun decodedToOutput(
    probe: ImageProbe,
    decoded: PixelSize,
    decodedUpright: Boolean,
    editSource: PixelSize,
    plan: RenderPlan,
): OrientationMatrix {
    val orient = if (decodedUpright) {
        stapel.image.edit.IdentityMatrix
    } else {
        probe.orientation.matrix(decoded.width, decoded.height)
    }
    val upright = if (decodedUpright) decoded else probe.orientation.displaySize(decoded)
    val toSource = scaleMatrix(editSource.width.toDouble() / upright.width, editSource.height.toDouble() / upright.height)
    return orient.then(toSource).then(plan.sourceToOutput)
}

/**
 * The power-of-two subsampling of a bounded decode: the largest `n` that keeps the decoded long
 * edge at or above [needed] pixels (so the final resample only shrinks), never below 1. The working
 * long edge bounds [needed], so a decode is at most twice the working resolution per side.
 */
internal fun editSampleSize(stored: PixelSize, needed: Int): Int {
    var n = 1
    while (stored.longEdge / (n * 2) >= needed) n *= 2
    return n
}

/** The long edge, in stored pixels, a decode must keep for [plan] (never above the working edge). */
internal fun neededLongEdge(probe: ImageProbe, editSource: PixelSize, plan: RenderPlan): Int {
    val m = plan.sourceToOutput
    // Output pixels per edit-source pixel (axis-aligned maps: one of a / c is zero).
    val scale = max(kotlin.math.abs(m.a) + kotlin.math.abs(m.c), kotlin.math.abs(m.b) + kotlin.math.abs(m.d))
    val perDisplay = scale * editSource.longEdge / probe.display.longEdge
    val needed = kotlin.math.ceil(probe.display.longEdge * perDisplay - 1e-3).toInt()
    return min(max(1, needed), EditGeometry.WORKING_LONG_EDGE)
}

internal suspend fun workingCopyWith(codec: Codec, source: ImageSource, maxLongEdge: Int): WorkingCopy? {
    val header = readImageHeader(readLeading(source, HEADER_BYTES))
    if (header.format == ImageFormat.Unknown) return null
    val probe = codec.probe(source, header) ?: return null
    val display = probe.display
    val size = DownscalePolicy(maxLongEdge, maxLongEdge).fit(display)
    val plan = ImageEdit(display).renderPlan(size)
    val rendered = codec.draw(source, probe, display, plan) ?: return null
    rendered.use {
        val format = outputFormatFor(probe.format, it.realAlpha)
        return WorkingCopy(display, size, format.format, it.encode(format, WORKING_QUALITY))
    }
}

internal suspend fun renderWith(codec: Codec, source: ImageSource, edit: ImageEdit, policy: DownscalePolicy): PreparedImage {
    val header = readImageHeader(readLeading(source, HEADER_BYTES))
    if (header.format == ImageFormat.Unknown) {
        if (edit.isEmpty) return PreparedImage.kept(source, KeepReason.Unedited)
        return PreparedImage.kept(source, KeepReason.Undecodable("not a picture this device recognises"))
    }
    val probe = codec.probe(source, header)
    // Unedited and inside the box: the original as it is. Unedited but larger: drawn down to the box.
    if (edit.isEmpty && (probe == null || policy.fit(probe.display) == probe.display)) return PreparedImage.kept(source, KeepReason.Unedited)
    if (probe == null) return PreparedImage.kept(source, KeepReason.Undecodable("${header.format} is not decodable on this device"), header.format)
    val plan = edit.exportPlan(policy)
    val rendered = codec.draw(source, probe, edit.source, plan)
        ?: return PreparedImage.kept(source, KeepReason.Undecodable("${probe.format} decode failed"), probe.format)
    val output: OutputFormat
    var bytes: ByteArray
    rendered.use {
        output = outputFormatFor(probe.format, it.realAlpha)
        var quality = policy.jpegQuality
        bytes = it.encode(output, quality)
        // Same pixels, a lower quality: still one generation of loss, and the uploader then keeps the file as it is.
        while (output == OutputFormat.Jpeg && bytes.size > policy.keepUnderBytes && quality - QUALITY_STEP >= MIN_EXPORT_QUALITY - 1e-4f) {
            quality -= QUALITY_STEP
            bytes = it.encode(output, quality)
        }
    }
    val encoded = bytes
    return PreparedImage(
        fileName = normalizedFileName(source.fileName, output.format),
        contentType = output.format.mime,
        size = encoded.size.toLong(),
        outcome = PrepareOutcome.Reencoded(probe.display, plan.output, output),
        open = { bytesSource(encoded) },
    )
}
