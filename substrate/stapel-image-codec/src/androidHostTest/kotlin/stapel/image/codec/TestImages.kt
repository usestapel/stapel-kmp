package stapel.image.codec

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.media.ExifInterface
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * The Android side of the codec tests: Robolectric with native graphics, so BitmapFactory, Canvas and
 * Bitmap.compress are the real Skia code, not shadows. (`@RunWith` is inherited by the test class.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class CodecTestBase

class Decoded(val width: Int, val height: Int, private val bitmap: Bitmap) {
    fun argb(x: Int, y: Int): Int = bitmap.getPixel(x, y)
}

object TestImages {
    private fun halves(width: Int, height: Int, left: Int, right: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        paint.color = left
        canvas.drawRect(0f, 0f, (width / 2).toFloat(), height.toFloat(), paint)
        paint.color = right
        canvas.drawRect((width / 2).toFloat(), 0f, width.toFloat(), height.toFloat(), paint)
        return bitmap
    }

    suspend fun jpeg(width: Int, height: Int, left: Int, right: Int): ByteArray =
        ByteArrayOutputStream().also { halves(width, height, left, right).compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()

    /** A JPEG of four flat quadrants (top-left, top-right, bottom-left, bottom-right; 0xRRGGBB). */
    suspend fun quadrantsJpeg(width: Int, height: Int, colors: List<Int>): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        val hw = width / 2f
        val hh = height / 2f
        listOf(Triple(0f, 0f, colors[0]), Triple(hw, 0f, colors[1]), Triple(0f, hh, colors[2]), Triple(hw, hh, colors[3])).forEach { (x, y, c) ->
            paint.color = c or (0xFF shl 24)
            canvas.drawRect(x, y, if (x == 0f) hw else width.toFloat(), if (y == 0f) hh else height.toFloat(), paint)
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
    }

    suspend fun png(width: Int, height: Int, left: Int, right: Int): ByteArray =
        ByteArrayOutputStream().also { halves(width, height, left, right).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    suspend fun decode(bytes: ByteArray): Decoded {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("not decodable")
        return Decoded(bitmap.width, bitmap.height, bitmap)
    }

    /** The framework's ExifInterface, independent of the header reader. */
    suspend fun locationByPlatform(bytes: ByteArray): Boolean? {
        val exif = ExifInterface(ByteArrayInputStream(bytes))
        return exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE) != null
    }
}
