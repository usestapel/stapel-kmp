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

    fun jpeg(width: Int, height: Int, left: Int, right: Int): ByteArray =
        ByteArrayOutputStream().also { halves(width, height, left, right).compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()

    fun png(width: Int, height: Int, left: Int, right: Int): ByteArray =
        ByteArrayOutputStream().also { halves(width, height, left, right).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    fun decode(bytes: ByteArray): Decoded {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("not decodable")
        return Decoded(bitmap.width, bitmap.height, bitmap)
    }

    /** The framework's ExifInterface, independent of the header reader. */
    fun locationByPlatform(bytes: ByteArray): Boolean? {
        val exif = ExifInterface(ByteArrayInputStream(bytes))
        return exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE) != null
    }
}
