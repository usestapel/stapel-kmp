package stapel.image.codec

import kotlinx.io.asInputStream
import kotlinx.io.buffered
import stapel.image.ExifOrientation
import stapel.image.ImageFormat
import stapel.image.ImageHeader
import stapel.image.ImageProbe
import stapel.image.ImageSource
import stapel.image.OutputFormat
import stapel.image.PixelSize
import stapel.image.sampleSizeFor
import stapel.image.edit.DrawOp
import stapel.image.edit.PathSegment
import stapel.image.edit.RenderPlan
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.font.TextLayout
import java.awt.geom.Path2D
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream

internal actual fun platformCodec(): Codec = JvmCodec

/**
 * javax.imageio (the JDK's readers: JPEG, PNG, BMP, GIF; no WebP, HEIC or AVIF — those are kept for
 * the server). Orientation and location come from the header reader (ImageIO does not interpret
 * EXIF). Memory: `setSourceSubsampling` decodes every n-th pixel ([sampleSizeFor]), so a 48 MP JPEG
 * becomes a 3 MP raster for a Full HD target. Streams are memory-cached (no temp files).
 */
internal object JvmCodec : Codec {
    private val decodable = setOf(ImageFormat.Jpeg, ImageFormat.Png, ImageFormat.Bmp)

    override suspend fun probe(source: ImageSource, header: ImageHeader): ImageProbe? {
        if (header.format !in decodable) return null
        return withReader(source) { reader ->
            ImageProbe(
                format = header.format,
                stored = PixelSize(reader.getWidth(0), reader.getHeight(0)),
                orientation = header.orientation ?: ExifOrientation.Normal,
                byteSize = source.size,
                hasLocation = header.hasLocation,
                animated = header.animated,
            )
        }
    }

    override suspend fun render(source: ImageSource, probe: ImageProbe, target: PixelSize): Rendered? {
        val storedTarget = probe.orientation.storedSize(target)
        val n = sampleSizeFor(probe.stored, storedTarget)
        val decoded = withReader(source) { reader ->
            val param = reader.defaultReadParam
            param.setSourceSubsampling(n, n, 0, 0)
            reader.read(0, param)
        } ?: return null
        val alphaChannel = decoded.colorModel.hasAlpha()
        val out = BufferedImage(target.width, target.height, if (alphaChannel) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY)
            val m = probe.orientation.matrix(storedTarget.width, storedTarget.height)
            g.transform(AffineTransform(m.a, m.b, m.c, m.d, m.tx, m.ty))
            g.drawImage(decoded, 0, 0, storedTarget.width, storedTarget.height, null)
        } finally {
            g.dispose()
        }
        return JvmRendered(out, if (alphaChannel) anyTransparent(out) else false)
    }

    override suspend fun draw(source: ImageSource, probe: ImageProbe, editSource: PixelSize, plan: RenderPlan): Rendered? {
        val n = editSampleSize(probe.stored, neededLongEdge(probe, editSource, plan))
        val decoded = withReader(source) { reader ->
            val param = reader.defaultReadParam
            param.setSourceSubsampling(n, n, 0, 0)
            reader.read(0, param)
        } ?: return null
        val alphaChannel = decoded.colorModel.hasAlpha()
        val out = BufferedImage(plan.output.width, plan.output.height, if (alphaChannel) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            val m = decodedToOutput(probe, PixelSize(decoded.width, decoded.height), decodedUpright = false, editSource, plan)
            g.drawImage(decoded, AffineTransform(m.a, m.b, m.c, m.d, m.tx, m.ty), null)
            drawOps(g, plan.ops)
        } finally {
            g.dispose()
            decoded.flush()
        }
        return JvmRendered(out, if (alphaChannel) anyTransparent(out) else false)
    }

    private fun drawOps(g: Graphics2D, ops: List<DrawOp>) {
        for (op in ops) {
            when (op) {
                is DrawOp.Stroke -> {
                    g.color = Color(op.color.argb, true)
                    g.stroke = BasicStroke(op.width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g.draw(path(op.path))
                }
                is DrawOp.TextLine -> {
                    val font = Font(Font.SANS_SERIF, Font.BOLD, 1).deriveFont(op.size)
                    val outline = TextLayout(op.text, font, g.fontRenderContext)
                        .getOutline(AffineTransform.getTranslateInstance(op.x.toDouble(), op.baseline.toDouble()))
                    g.color = Color(op.outline.argb, true)
                    g.stroke = BasicStroke(op.outlineWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g.draw(outline)
                    g.color = Color(op.color.argb, true)
                    g.fill(outline)
                }
            }
        }
    }

    private fun path(segments: List<PathSegment>): Path2D.Float = Path2D.Float().apply {
        for (s in segments) {
            when (s) {
                is PathSegment.MoveTo -> moveTo(s.x, s.y)
                is PathSegment.LineTo -> lineTo(s.x, s.y)
                is PathSegment.QuadTo -> quadTo(s.cx, s.cy, s.x, s.y)
                PathSegment.Close -> closePath()
            }
        }
    }

    private fun anyTransparent(image: BufferedImage): Boolean {
        val row = IntArray(image.width)
        for (y in 0 until image.height) {
            image.getRGB(0, y, image.width, 1, row, 0, image.width)
            if (row.any { (it ushr 24) != 0xFF }) return true
        }
        return false
    }

    private fun <T> withReader(source: ImageSource, block: (ImageReader) -> T): T? = try {
        source.open().buffered().asInputStream().use { input ->
            MemoryCacheImageInputStream(input).use { stream ->
                val reader = ImageIO.getImageReaders(stream).asSequence().firstOrNull() ?: return null
                try {
                    reader.setInput(stream, true, true)
                    block(reader)
                } finally {
                    reader.dispose()
                }
            }
        }
    } catch (_: IOException) {
        // ImageIO refuses what it cannot decode (CMYK JPEG, a broken file) with IIOException.
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private class JvmRendered(private val image: BufferedImage, override val realAlpha: Boolean?) : Rendered {
    override suspend fun encode(format: OutputFormat, quality: Float): ByteArray {
        val bytes = ByteArrayOutputStream()
        when (format) {
            OutputFormat.Png -> MemoryCacheImageOutputStream(bytes).use { out ->
                val writer = ImageIO.getImageWritersByFormatName("png").next()
                try {
                    writer.output = out
                    writer.write(null, IIOImage(image, null, null), null)
                } finally {
                    writer.dispose()
                }
            }
            OutputFormat.Jpeg -> {
                val rgb = if (image.type == BufferedImage.TYPE_INT_RGB) {
                    image
                } else {
                    BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB).also { copy ->
                        val g = copy.createGraphics()
                        try {
                            g.drawImage(image, 0, 0, null)
                        } finally {
                            g.dispose()
                        }
                    }
                }
                MemoryCacheImageOutputStream(bytes).use { out ->
                    val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
                    try {
                        val param = writer.defaultWriteParam
                        param.compressionMode = ImageWriteParam.MODE_EXPLICIT
                        param.compressionQuality = quality
                        writer.output = out
                        // No stream or image metadata: the writer emits a bare JFIF header, nothing of the source.
                        writer.write(null, IIOImage(rgb, null, null), param)
                    } finally {
                        writer.dispose()
                    }
                }
            }
        }
        return bytes.toByteArray()
    }

    override fun close() {
        image.flush()
    }
}
