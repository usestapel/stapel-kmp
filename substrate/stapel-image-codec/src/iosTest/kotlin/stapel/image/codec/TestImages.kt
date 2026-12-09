@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package stapel.image.codec

import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataCreateMutable
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGBitmapContextGetBytesPerRow
import platform.CoreGraphics.CGBitmapContextGetData
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextClearRect
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextRef
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithData
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateImageAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.kCGImagePropertyGPSDictionary

/** The iOS side of the codec tests: fixtures and decodes through ImageIO / CoreGraphics. */
abstract class CodecTestBase

class Decoded(val width: Int, val height: Int, private val pixels: IntArray) {
    fun argb(x: Int, y: Int): Int = pixels[y * width + x]
}

object TestImages {
    private fun context(width: Int, height: Int): CGContextRef {
        val space = CGColorSpaceCreateDeviceRGB()
        val ctx = CGBitmapContextCreate(null, width.convert(), height.convert(), 8u, (width * 4).convert(), space, CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value)
        CGColorSpaceRelease(space)
        return ctx ?: error("no context")
    }

    private fun fill(ctx: CGContextRef, x: Int, width: Int, height: Int, argb: Int) {
        val rect = CGRectMake(x.toDouble(), 0.0, width.toDouble(), height.toDouble())
        val a = (argb ushr 24) and 0xFF
        if (a == 0) {
            CGContextClearRect(ctx, rect)
            return
        }
        CGContextSetRGBFillColor(ctx, ((argb shr 16) and 0xFF) / 255.0, ((argb shr 8) and 0xFF) / 255.0, (argb and 0xFF) / 255.0, a / 255.0)
        CGContextFillRect(ctx, rect)
    }

    private fun encode(width: Int, height: Int, left: Int, right: Int, uti: String): ByteArray {
        val ctx = context(width, height)
        fill(ctx, 0, width / 2, height, left)
        fill(ctx, width / 2, width - width / 2, height, right)
        val image = CGBitmapContextCreateImage(ctx)
        CGContextRelease(ctx)
        val data = CFDataCreateMutable(null, 0)
        val type = CFStringCreateWithCString(null, uti, kCFStringEncodingUTF8)
        val dest = CGImageDestinationCreateWithData(data, type, 1u, null) ?: error("no destination")
        CGImageDestinationAddImage(dest, image, null)
        check(CGImageDestinationFinalize(dest))
        CFRelease(dest)
        CFRelease(type)
        CGImageRelease(image)
        val ptr = CFDataGetBytePtr(data)!!
        val out = ByteArray(CFDataGetLength(data).toInt()) { ptr[it].toByte() }
        CFRelease(data)
        return out
    }

    suspend fun jpeg(width: Int, height: Int, left: Int, right: Int): ByteArray = encode(width, height, left, right, "public.jpeg")

    /** A JPEG of four flat quadrants (top-left, top-right, bottom-left, bottom-right; 0xRRGGBB). */
    suspend fun quadrantsJpeg(width: Int, height: Int, colors: List<Int>): ByteArray {
        val ctx = context(width, height)
        val hw = width / 2
        val hh = height / 2
        // CoreGraphics' origin is the bottom left: the picture's top half is the upper y range.
        listOf(Triple(0, hh, colors[0]), Triple(hw, hh, colors[1]), Triple(0, 0, colors[2]), Triple(hw, 0, colors[3])).forEach { (x, y, c) ->
            CGContextSetRGBFillColor(ctx, ((c shr 16) and 0xFF) / 255.0, ((c shr 8) and 0xFF) / 255.0, (c and 0xFF) / 255.0, 1.0)
            val w = if (x == 0) hw else width - hw
            val h = if (y == 0) hh else height - hh
            CGContextFillRect(ctx, CGRectMake(x.toDouble(), y.toDouble(), w.toDouble(), h.toDouble()))
        }
        val image = CGBitmapContextCreateImage(ctx)
        CGContextRelease(ctx)
        val data = CFDataCreateMutable(null, 0)
        val type = CFStringCreateWithCString(null, "public.jpeg", kCFStringEncodingUTF8)
        val dest = CGImageDestinationCreateWithData(data, type, 1u, null) ?: error("no destination")
        CGImageDestinationAddImage(dest, image, null)
        check(CGImageDestinationFinalize(dest))
        CFRelease(dest)
        CFRelease(type)
        CGImageRelease(image)
        val ptr = CFDataGetBytePtr(data)!!
        val out = ByteArray(CFDataGetLength(data).toInt()) { ptr[it].toByte() }
        CFRelease(data)
        return out
    }

    suspend fun png(width: Int, height: Int, left: Int, right: Int): ByteArray = encode(width, height, left, right, "public.png")

    private fun <T> withSource(bytes: ByteArray, block: (platform.ImageIO.CGImageSourceRef) -> T): T {
        val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.convert()) }!!
        val src = CGImageSourceCreateWithData(data, null)!!
        try {
            return block(src)
        } finally {
            CFRelease(src)
            CFRelease(data)
        }
    }

    suspend fun decode(bytes: ByteArray): Decoded = withSource(bytes) { src ->
        val image = CGImageSourceCreateImageAtIndex(src, 0u, null) ?: error("not decodable")
        val w = CGImageGetWidth(image).toInt()
        val h = CGImageGetHeight(image).toInt()
        val ctx = context(w, h)
        CGContextDrawImage(ctx, CGRectMake(0.0, 0.0, w.toDouble(), h.toDouble()), image)
        CGImageRelease(image)
        val data = CGBitmapContextGetData(ctx)!!.reinterpret<UByteVar>()
        val stride = CGBitmapContextGetBytesPerRow(ctx).toInt()
        val pixels = IntArray(w * h) { i ->
            val o = (i / w) * stride + (i % w) * 4
            val a = data[o + 3].toInt()
            fun un(c: Int) = if (a == 0) 0 else minOf(255, c * 255 / a)
            (a shl 24) or (un(data[o].toInt()) shl 16) or (un(data[o + 1].toInt()) shl 8) or un(data[o + 2].toInt())
        }
        CGContextRelease(ctx)
        Decoded(w, h, pixels)
    }

    /** ImageIO's own metadata reader, independent of the header reader. */
    suspend fun locationByPlatform(bytes: ByteArray): Boolean? = withSource(bytes) { src ->
        val props = CGImageSourceCopyPropertiesAtIndex(src, 0u, null) ?: return@withSource false
        val gps = CFDictionaryGetValue(props, kCGImagePropertyGPSDictionary) != null
        CFRelease(props)
        gps
    }
}
