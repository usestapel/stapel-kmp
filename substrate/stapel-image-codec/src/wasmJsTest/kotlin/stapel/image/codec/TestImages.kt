package stapel.image.codec

import kotlinx.coroutines.await
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import org.khronos.webgl.toInt8Array
import kotlin.js.Promise

/** The browser side of the codec tests: fixtures drawn on an `OffscreenCanvas` and encoded by Chrome. */
abstract class CodecTestBase

/** Pixels as the browser decodes them (no colour-space conversion, not premultiplied). */
class Decoded(val width: Int, val height: Int, private val rgba: ByteArray) {
    fun argb(x: Int, y: Int): Int {
        val i = (y * width + x) * 4
        fun c(k: Int) = rgba[i + k].toInt() and 0xFF
        return (c(3) shl 24) or (c(0) shl 16) or (c(1) shl 8) or c(2)
    }
}

object TestImages {
    private fun css(argb: Int) =
        "rgba(${(argb shr 16) and 0xFF},${(argb shr 8) and 0xFF},${argb and 0xFF},${((argb ushr 24) and 0xFF) / 255.0})"

    /** A picture of [rects] (x, y, width, height, argb) encoded as [mime]. */
    private suspend fun encode(width: Int, height: Int, mime: String, quality: Double, rects: List<List<Int>>): ByteArray {
        val canvas = fixtureCanvas(width, height)
        for (r in rects) fillRect(canvas, r[0], r[1], r[2], r[3], css(r[4]))
        return encodeFixture(canvas, mime, quality).await<Int8Array>().toByteArray()
    }

    private fun halves(width: Int, height: Int, left: Int, right: Int) =
        listOf(listOf(0, 0, width / 2, height, left), listOf(width / 2, 0, width - width / 2, height, right))

    suspend fun jpeg(width: Int, height: Int, left: Int, right: Int): ByteArray =
        encode(width, height, "image/jpeg", 0.92, halves(width, height, left, right))

    /** A JPEG of four flat quadrants (top-left, top-right, bottom-left, bottom-right; 0xRRGGBB). */
    suspend fun quadrantsJpeg(width: Int, height: Int, colors: List<Int>): ByteArray {
        val hw = width / 2
        val hh = height / 2
        val opaque = colors.map { it or 0xFF000000.toInt() }
        return encode(
            width, height, "image/jpeg", 0.92,
            listOf(
                listOf(0, 0, hw, hh, opaque[0]), listOf(hw, 0, width - hw, hh, opaque[1]),
                listOf(0, hh, hw, height - hh, opaque[2]), listOf(hw, hh, width - hw, height - hh, opaque[3]),
            ),
        )
    }

    suspend fun png(width: Int, height: Int, left: Int, right: Int): ByteArray =
        encode(width, height, "image/png", 1.0, halves(width, height, left, right))

    /** Lossless WebP (Chrome's encoder at quality 1), halves like [png]. */
    suspend fun webp(width: Int, height: Int, left: Int, right: Int): ByteArray =
        encode(width, height, "image/webp", 1.0, halves(width, height, left, right))

    suspend fun decode(bytes: ByteArray): Decoded {
        val image = decodeFixture(bytes.toInt8Array()).await<JsAny>()
        return Decoded(imageWidth(image), imageHeight(image), imagePixels(image).toByteArray())
    }

    /** No metadata reader in the browser: the byte sentinels are the independent check here. */
    suspend fun locationByPlatform(@Suppress("UNUSED_PARAMETER") bytes: ByteArray): Boolean? = null
}

@JsFun("(w, h) => new OffscreenCanvas(w, h)")
private external fun fixtureCanvas(width: Int, height: Int): JsAny

@JsFun("(c, x, y, w, h, color) => { const g = c.getContext('2d'); g.fillStyle = color; g.fillRect(x, y, w, h); }")
private external fun fillRect(canvas: JsAny, x: Int, y: Int, w: Int, h: Int, color: String)

@JsFun(
    """(c, type, quality) => c.convertToBlob({ type: type, quality: quality })
        .then((blob) => blob.arrayBuffer()).then((buffer) => new Int8Array(buffer))""",
)
private external fun encodeFixture(canvas: JsAny, mime: String, quality: Double): Promise<Int8Array>

@JsFun(
    """(bytes) => createImageBitmap(new Blob([bytes]), { premultiplyAlpha: 'none', colorSpaceConversion: 'none' })
        .then((b) => { const c = new OffscreenCanvas(b.width, b.height); const g = c.getContext('2d');
            g.drawImage(b, 0, 0); const d = g.getImageData(0, 0, b.width, b.height);
            return { width: b.width, height: b.height, data: new Int8Array(d.data.buffer) }; })""",
)
private external fun decodeFixture(bytes: Int8Array): Promise<JsAny>

@JsFun("(i) => i.width")
private external fun imageWidth(image: JsAny): Int

@JsFun("(i) => i.height")
private external fun imageHeight(image: JsAny): Int

@JsFun("(i) => i.data")
private external fun imagePixels(image: JsAny): Int8Array
