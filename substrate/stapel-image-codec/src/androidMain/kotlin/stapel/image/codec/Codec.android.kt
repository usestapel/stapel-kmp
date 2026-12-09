package stapel.image.codec

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.media.ExifInterface
import kotlinx.io.asInputStream
import kotlinx.io.buffered
import stapel.image.ExifOrientation
import stapel.image.ImageFormat
import stapel.image.ImageHeader
import stapel.image.ImageProbe
import stapel.image.ImageSource
import stapel.image.OutputFormat
import stapel.image.PixelSize
import stapel.image.edit.DrawOp
import stapel.image.edit.PathSegment
import stapel.image.edit.RenderPlan
import stapel.image.sampleSizeFor
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

internal actual fun platformCodec(): Codec = AndroidCodec

/**
 * BitmapFactory in two passes: bounds only (`inJustDecodeBounds`), then a decode at the power-of-two
 * `inSampleSize` that stays above the target ([sampleSizeFor]) — a 48 MP photo is never decoded at
 * full size. Orientation and location: the header reader for JPEG, the framework `ExifInterface`
 * (API 24 reads JPEG; WebP and HEIF from API 28) for the rest; when ExifInterface cannot say, the
 * location is unknown and the picture is re-encoded. `Bitmap.compress` writes no metadata.
 */
internal object AndroidCodec : Codec {
    override suspend fun probe(source: ImageSource, header: ImageHeader): ImageProbe? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(source, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val exif = if (header.format == ImageFormat.Jpeg && header.orientation != null && header.hasLocation != null) null else readExif(source)
        val exifLocation = exif?.let { it.getAttribute(ExifInterface.TAG_GPS_LATITUDE) != null || it.getAttribute(ExifInterface.TAG_GPS_LONGITUDE) != null }
        val orientation = header.orientation
            ?: exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)?.let(ExifOrientation::fromTag)
            ?: ExifOrientation.Normal
        val location = when {
            header.hasLocation == true || exifLocation == true -> true
            else -> header.hasLocation
        }
        return ImageProbe(
            format = header.format,
            stored = PixelSize(bounds.outWidth, bounds.outHeight),
            orientation = orientation,
            byteSize = source.size,
            hasLocation = location,
            animated = header.animated,
        )
    }

    override suspend fun render(source: ImageSource, probe: ImageProbe, target: PixelSize): Rendered? {
        val storedTarget = probe.orientation.storedSize(target)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(probe.stored, storedTarget)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = decode(source, options) ?: return null
        try {
            val m = probe.orientation.matrix(storedTarget.width, storedTarget.height)
            val matrix = Matrix().apply {
                setScale(storedTarget.width.toFloat() / decoded.width, storedTarget.height.toFloat() / decoded.height)
                postConcat(
                    Matrix().apply {
                        setValues(
                            floatArrayOf(
                                m.a.toFloat(), m.c.toFloat(), m.tx.toFloat(),
                                m.b.toFloat(), m.d.toFloat(), m.ty.toFloat(),
                                0f, 0f, 1f,
                            ),
                        )
                    },
                )
            }
            val out = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
            Canvas(out).drawBitmap(decoded, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            val alpha = if (decoded.hasAlpha()) anyTransparent(out) else false
            if (!alpha) out.setHasAlpha(false)
            return AndroidRendered(out, alpha)
        } finally {
            decoded.recycle()
        }
    }

    override suspend fun draw(source: ImageSource, probe: ImageProbe, editSource: PixelSize, plan: RenderPlan): Rendered? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = editSampleSize(probe.stored, neededLongEdge(probe, editSource, plan))
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = decode(source, options) ?: return null
        try {
            val m = decodedToOutput(probe, PixelSize(decoded.width, decoded.height), decodedUpright = false, editSource, plan)
            val matrix = Matrix().apply {
                setValues(
                    floatArrayOf(
                        m.a.toFloat(), m.c.toFloat(), m.tx.toFloat(),
                        m.b.toFloat(), m.d.toFloat(), m.ty.toFloat(),
                        0f, 0f, 1f,
                    ),
                )
            }
            val out = Bitmap.createBitmap(plan.output.width, plan.output.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawBitmap(decoded, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            drawOps(canvas, plan.ops)
            val alpha = if (decoded.hasAlpha()) anyTransparent(out) else false
            if (!alpha) out.setHasAlpha(false)
            return AndroidRendered(out, alpha)
        } finally {
            decoded.recycle()
        }
    }

    private fun drawOps(canvas: Canvas, ops: List<DrawOp>) {
        for (op in ops) {
            when (op) {
                is DrawOp.Stroke -> canvas.drawPath(
                    path(op.path),
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        strokeWidth = op.width
                        color = op.color.argb
                    },
                )
                is DrawOp.TextLine -> {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                        textSize = op.size
                        textAlign = Paint.Align.LEFT
                    }
                    paint.style = Paint.Style.STROKE
                    paint.strokeJoin = Paint.Join.ROUND
                    paint.strokeWidth = op.outlineWidth
                    paint.color = op.outline.argb
                    canvas.drawText(op.text, op.x, op.baseline, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = op.color.argb
                    canvas.drawText(op.text, op.x, op.baseline, paint)
                }
            }
        }
    }

    private fun path(segments: List<PathSegment>): Path = Path().apply {
        for (s in segments) {
            when (s) {
                is PathSegment.MoveTo -> moveTo(s.x, s.y)
                is PathSegment.LineTo -> lineTo(s.x, s.y)
                is PathSegment.QuadTo -> quadTo(s.cx, s.cy, s.x, s.y)
                PathSegment.Close -> close()
            }
        }
    }

    private fun anyTransparent(bitmap: Bitmap): Boolean {
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            if (row.any { (it ushr 24) != 0xFF }) return true
        }
        return false
    }

    private fun decode(source: ImageSource, options: BitmapFactory.Options): Bitmap? =
        source.open().buffered().asInputStream().use { BitmapFactory.decodeStream(it, null, options) }

    private fun readExif(source: ImageSource): ExifInterface? = try {
        source.open().buffered().asInputStream().use { ExifInterface(it) }
    } catch (_: IOException) {
        null
    }
}

private class AndroidRendered(private val bitmap: Bitmap, override val realAlpha: Boolean?) : Rendered {
    override suspend fun encode(format: OutputFormat, quality: Float): ByteArray {
        val out = ByteArrayOutputStream()
        val compress = when (format) {
            OutputFormat.Jpeg -> Bitmap.CompressFormat.JPEG
            OutputFormat.Png -> Bitmap.CompressFormat.PNG
        }
        check(bitmap.compress(compress, (quality * 100).roundToInt(), out)) { "Bitmap.compress($compress) failed" }
        return out.toByteArray()
    }

    override fun close() {
        bitmap.recycle()
    }
}
