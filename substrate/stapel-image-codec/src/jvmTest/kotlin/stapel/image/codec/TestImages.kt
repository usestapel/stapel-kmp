package stapel.image.codec

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream

/** The JVM side of the codec tests: fixtures encoded and outputs decoded by javax.imageio. */
abstract class CodecTestBase

class Decoded(val width: Int, val height: Int, private val image: BufferedImage) {
    fun argb(x: Int, y: Int): Int = image.getRGB(x, y)
}

object TestImages {
    private fun halves(width: Int, height: Int, left: Int, right: Int, type: Int): BufferedImage {
        val image = BufferedImage(width, height, type)
        val g = image.createGraphics()
        g.composite = java.awt.AlphaComposite.Src
        g.color = Color(left, true)
        g.fillRect(0, 0, width / 2, height)
        g.color = Color(right, true)
        g.fillRect(width / 2, 0, width - width / 2, height)
        g.dispose()
        return image
    }

    suspend fun jpeg(width: Int, height: Int, left: Int, right: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        MemoryCacheImageOutputStream(bytes).use { out ->
            val param = writer.defaultWriteParam
            param.compressionMode = ImageWriteParam.MODE_EXPLICIT
            param.compressionQuality = 0.92f
            writer.output = out
            writer.write(null, IIOImage(halves(width, height, left, right, BufferedImage.TYPE_INT_RGB), null, null), param)
        }
        writer.dispose()
        return bytes.toByteArray()
    }

    /** A JPEG of four flat quadrants (top-left, top-right, bottom-left, bottom-right; 0xRRGGBB). */
    suspend fun quadrantsJpeg(width: Int, height: Int, colors: List<Int>): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        val hw = width / 2
        val hh = height / 2
        listOf(Triple(0, 0, colors[0]), Triple(hw, 0, colors[1]), Triple(0, hh, colors[2]), Triple(hw, hh, colors[3])).forEach { (x, y, c) ->
            g.color = Color(c)
            g.fillRect(x, y, if (x == 0) hw else width - hw, if (y == 0) hh else height - hh)
        }
        g.dispose()
        val bytes = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        MemoryCacheImageOutputStream(bytes).use { out ->
            val param = writer.defaultWriteParam
            param.compressionMode = ImageWriteParam.MODE_EXPLICIT
            param.compressionQuality = 0.92f
            writer.output = out
            writer.write(null, IIOImage(image, null, null), param)
        }
        writer.dispose()
        return bytes.toByteArray()
    }

    suspend fun png(width: Int, height: Int, left: Int, right: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        ImageIO.write(halves(width, height, left, right, BufferedImage.TYPE_INT_ARGB), "png", bytes)
        return bytes.toByteArray()
    }

    suspend fun decode(bytes: ByteArray): Decoded {
        val image = ImageIO.read(ByteArrayInputStream(bytes)) ?: error("not decodable")
        return Decoded(image.width, image.height, image)
    }

    /** The JDK has no EXIF reader of its own: the byte sentinels are the independent check here. */
    suspend fun locationByPlatform(@Suppress("UNUSED_PARAMETER") bytes: ByteArray): Boolean? = null
}
