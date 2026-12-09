package stapel.image.codec

import kotlinx.coroutines.await
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import org.khronos.webgl.toInt8Array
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
import kotlin.js.Promise
import kotlin.math.max

internal actual fun platformCodec(): Codec = BrowserCodec

/**
 * The browser's own codec: `createImageBitmap` decodes (with `imageOrientation: "from-image"`, so the
 * pixels arrive upright, the EXIF turn applied by the browser, and `resizeWidth` / `resizeHeight`, so they
 * arrive at the size the plan needs), an `OffscreenCanvas` 2D context draws and `convertToBlob` encodes
 * JPEG or PNG with no metadata at all. Orientation and location come from the header reader, as on the
 * other platforms. What the browser cannot decode (HEIC in Chromium and Firefox) is kept for the server
 * ([stapel.image.KeepReason.Undecodable]).
 *
 * The probe answers from the header for JPEG, PNG and WebP (every browser with WasmGC decodes them) and
 * decodes once to learn whether any other format is decodable here and its size. The encoded source is read
 * whole (bounded by the intake ceiling); the decode is the browser's: with a resize it hands back only the
 * target's pixels, but whether it decodes at full resolution first is the engine's business and not measured.
 */
internal object BrowserCodec : Codec {
    private val decodableEverywhere = setOf(ImageFormat.Jpeg, ImageFormat.Png, ImageFormat.WebP)

    override suspend fun probe(source: ImageSource, header: ImageHeader): ImageProbe? {
        val orientation = header.orientation ?: ExifOrientation.Normal
        val stored = if (header.format in decodableEverywhere && header.size != null) {
            header.size
        } else {
            val bitmap = decode(readAll(source), header.format, null) ?: return null
            try {
                orientation.storedSize(PixelSize(bitmapWidth(bitmap), bitmapHeight(bitmap)))
            } finally {
                closeBitmap(bitmap)
            }
        } ?: return null
        return ImageProbe(
            format = header.format,
            stored = stored,
            orientation = orientation,
            byteSize = source.size,
            hasLocation = header.hasLocation,
            animated = header.animated,
        )
    }

    override suspend fun render(source: ImageSource, probe: ImageProbe, target: PixelSize): Rendered? {
        val bitmap = decode(readAll(source), probe.format, target) ?: return null
        try {
            if (bitmapWidth(bitmap) != target.width || bitmapHeight(bitmap) != target.height) return null
            val canvas = newCanvas(target.width, target.height)
            drawBitmap(canvas, bitmap, target.width, target.height)
            return BrowserRendered(canvas, if (probe.format.canCarryAlpha) anyTransparent(canvas) else false)
        } finally {
            closeBitmap(bitmap)
        }
    }

    override suspend fun draw(source: ImageSource, probe: ImageProbe, editSource: PixelSize, plan: RenderPlan): Rendered? {
        val n = editSampleSize(probe.stored, neededLongEdge(probe, editSource, plan))
        val decodedSize = PixelSize(max(1, probe.display.width / n), max(1, probe.display.height / n))
        val bitmap = decode(readAll(source), probe.format, decodedSize) ?: return null
        try {
            val decoded = PixelSize(bitmapWidth(bitmap), bitmapHeight(bitmap))
            if (decoded != decodedSize) return null
            val m = decodedToOutput(probe, decoded, decodedUpright = true, editSource, plan)
            val canvas = newCanvas(plan.output.width, plan.output.height)
            drawBitmapTransformed(canvas, bitmap, m.a, m.b, m.c, m.d, m.tx, m.ty)
            drawOps(canvas, plan.ops)
            return BrowserRendered(canvas, if (probe.format.canCarryAlpha) anyTransparent(canvas) else false)
        } finally {
            closeBitmap(bitmap)
        }
    }

    private fun drawOps(canvas: JsAny, ops: List<DrawOp>) {
        for (op in ops) {
            when (op) {
                is DrawOp.Stroke -> {
                    beginPath(canvas)
                    for (s in op.path) {
                        when (s) {
                            is PathSegment.MoveTo -> moveTo(canvas, s.x.toDouble(), s.y.toDouble())
                            is PathSegment.LineTo -> lineTo(canvas, s.x.toDouble(), s.y.toDouble())
                            is PathSegment.QuadTo -> quadTo(canvas, s.cx.toDouble(), s.cy.toDouble(), s.x.toDouble(), s.y.toDouble())
                            PathSegment.Close -> closePath(canvas)
                        }
                    }
                    strokePath(canvas, css(op.color.argb), op.width.toDouble())
                }
                is DrawOp.TextLine -> drawText(
                    canvas, op.text, op.x.toDouble(), op.baseline.toDouble(), op.size.toDouble(),
                    css(op.color.argb), css(op.outline.argb), op.outlineWidth.toDouble(),
                )
            }
        }
    }

    /** [bytes] decoded upright at [size] (its natural size when null); null when the browser cannot. */
    private suspend fun decode(bytes: ByteArray, format: ImageFormat, size: PixelSize?): JsAny? =
        createBitmap(bytes.toInt8Array(), format.mime, size?.width ?: 0, size?.height ?: 0).await<JsAny?>()

    private fun css(argb: Int): String {
        val a = (argb ushr 24) and 0xFF
        return "rgba(${(argb shr 16) and 0xFF},${(argb shr 8) and 0xFF},${argb and 0xFF},${a / 255.0})"
    }
}

private class BrowserRendered(private val canvas: JsAny, override val realAlpha: Boolean?) : Rendered {
    override suspend fun encode(format: OutputFormat, quality: Float): ByteArray =
        encodeCanvas(canvas, format.format.mime, quality.toDouble()).await<Int8Array>().toByteArray()

    override fun close() {
        releaseCanvas(canvas)
    }
}

@JsFun(
    """(bytes, mime, w, h) => createImageBitmap(new Blob([bytes], { type: mime }), w > 0
        ? { imageOrientation: 'from-image', resizeWidth: w, resizeHeight: h, resizeQuality: 'high' }
        : { imageOrientation: 'from-image' }).catch(() => null)""",
)
private external fun createBitmap(bytes: Int8Array, mime: String, w: Int, h: Int): Promise<JsAny?>

@JsFun("(b) => b.width")
private external fun bitmapWidth(bitmap: JsAny): Int

@JsFun("(b) => b.height")
private external fun bitmapHeight(bitmap: JsAny): Int

@JsFun("(b) => b.close()")
private external fun closeBitmap(bitmap: JsAny)

@JsFun("(w, h) => new OffscreenCanvas(w, h)")
private external fun newCanvas(width: Int, height: Int): JsAny

@JsFun("(c) => { c.width = 0; c.height = 0; }")
private external fun releaseCanvas(canvas: JsAny)

@JsFun(
    """(c, b, w, h) => { const g = c.getContext('2d'); g.imageSmoothingEnabled = true;
        g.imageSmoothingQuality = 'high'; g.drawImage(b, 0, 0, w, h); }""",
)
private external fun drawBitmap(canvas: JsAny, bitmap: JsAny, width: Int, height: Int)

@JsFun(
    """(c, bm, a, b, cc, d, e, f) => { const g = c.getContext('2d'); g.imageSmoothingEnabled = true;
        g.imageSmoothingQuality = 'high'; g.setTransform(a, b, cc, d, e, f); g.drawImage(bm, 0, 0); g.resetTransform(); }""",
)
private external fun drawBitmapTransformed(canvas: JsAny, bitmap: JsAny, a: Double, b: Double, c: Double, d: Double, tx: Double, ty: Double)

@JsFun("(c) => c.getContext('2d').beginPath()")
private external fun beginPath(canvas: JsAny)

@JsFun("(c, x, y) => c.getContext('2d').moveTo(x, y)")
private external fun moveTo(canvas: JsAny, x: Double, y: Double)

@JsFun("(c, x, y) => c.getContext('2d').lineTo(x, y)")
private external fun lineTo(canvas: JsAny, x: Double, y: Double)

@JsFun("(c, cx, cy, x, y) => c.getContext('2d').quadraticCurveTo(cx, cy, x, y)")
private external fun quadTo(canvas: JsAny, cx: Double, cy: Double, x: Double, y: Double)

@JsFun("(c) => c.getContext('2d').closePath()")
private external fun closePath(canvas: JsAny)

@JsFun(
    """(c, color, width) => { const g = c.getContext('2d'); g.strokeStyle = color; g.lineWidth = width;
        g.lineCap = 'round'; g.lineJoin = 'round'; g.stroke(); }""",
)
private external fun strokePath(canvas: JsAny, color: String, width: Double)

@JsFun(
    """(c, text, x, y, size, color, outline, outlineWidth) => { const g = c.getContext('2d');
        g.font = 'bold ' + size + 'px sans-serif'; g.textBaseline = 'alphabetic'; g.textAlign = 'left';
        g.lineJoin = 'round'; g.lineCap = 'round'; g.lineWidth = outlineWidth; g.strokeStyle = outline;
        g.strokeText(text, x, y); g.fillStyle = color; g.fillText(text, x, y); }""",
)
private external fun drawText(
    canvas: JsAny,
    text: String,
    x: Double,
    baseline: Double,
    size: Double,
    color: String,
    outline: String,
    outlineWidth: Double,
)

@JsFun(
    """(c) => { const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
        for (let i = 3; i < d.length; i += 4) { if (d[i] !== 255) return true; } return false; }""",
)
private external fun anyTransparent(canvas: JsAny): Boolean

@JsFun(
    """(c, type, quality) => c.convertToBlob({ type: type, quality: quality })
        .then((blob) => blob.arrayBuffer()).then((buffer) => new Int8Array(buffer))""",
)
private external fun encodeCanvas(canvas: JsAny, mime: String, quality: Double): Promise<Int8Array>
