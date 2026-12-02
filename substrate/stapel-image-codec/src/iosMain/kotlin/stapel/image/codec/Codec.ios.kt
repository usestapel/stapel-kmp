@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package stapel.image.codec

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataCreateMutable
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFNumberGetValue
import platform.CoreFoundation.CFNumberRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberDoubleType
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGBitmapContextGetBytesPerRow
import platform.CoreGraphics.CGBitmapContextGetData
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRef
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetInterpolationQuality
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetAlphaInfo
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.kCGInterpolationHigh
import platform.CoreGraphics.CGRectMake
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithData
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.CGImageSourceGetCount
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImageDestinationLossyCompressionQuality
import platform.ImageIO.kCGImagePropertyGPSDictionary
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceShouldCacheImmediately
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import stapel.image.ExifOrientation
import stapel.image.ImageFormat
import stapel.image.ImageHeader
import stapel.image.ImageProbe
import stapel.image.ImageSource
import stapel.image.OutputFormat
import stapel.image.PixelSize

internal actual fun platformCodec(): Codec = IosCodec

/**
 * ImageIO + CoreGraphics (all iOS ≤ 12 API; no availability guard needed under the 15.0 floor).
 * `CGImageSourceCreateThumbnailAtIndex` with `kCGImageSourceCreateThumbnailWithTransform` applies
 * the EXIF orientation and decodes at most `kCGImageSourceThumbnailMaxPixelSize` on the long edge
 * (JPEG and HEIC are subsampled while decoding, never materialised at full size). The upright
 * pixels are drawn into an RGBA context of exactly the target size, scanned for transparency, and
 * encoded by `CGImageDestination` with no properties — only what the encoder writes itself.
 */
internal object IosCodec : Codec {
    override fun probe(source: ImageSource, header: ImageHeader): ImageProbe? = withImageSource(readAll(source)) { src ->
        if (CGImageSourceGetCount(src).toInt() < 1) return@withImageSource null
        val props = CGImageSourceCopyPropertiesAtIndex(src, 0u, null) ?: return@withImageSource null
        try {
            val w = intValue(props, kCGImagePropertyPixelWidth) ?: return@withImageSource null
            val h = intValue(props, kCGImagePropertyPixelHeight) ?: return@withImageSource null
            if (w <= 0 || h <= 0) return@withImageSource null
            val gps = CFDictionaryGetValue(props, kCGImagePropertyGPSDictionary) != null
            val location = when {
                gps || header.hasLocation == true -> true
                // XMP in a JPEG: the header reader could not rule it out; keep it unknown.
                header.format == ImageFormat.Jpeg -> header.hasLocation
                else -> false
            }
            ImageProbe(
                format = header.format,
                stored = PixelSize(w, h),
                orientation = intValue(props, kCGImagePropertyOrientation)?.let(ExifOrientation::fromTag)
                    ?: header.orientation ?: ExifOrientation.Normal,
                byteSize = source.size,
                hasLocation = location,
                animated = CGImageSourceGetCount(src).toInt() > 1 || header.animated == true,
            )
        } finally {
            CFRelease(props)
        }
    }

    override fun render(source: ImageSource, probe: ImageProbe, target: PixelSize): Rendered? = withImageSource(readAll(source)) { src ->
        val options = dictionary()
        val maxPixels = number(target.longEdge)
        CFDictionarySetValue(options, kCGImageSourceCreateThumbnailFromImageAlways, kCFBooleanTrue)
        CFDictionarySetValue(options, kCGImageSourceCreateThumbnailWithTransform, kCFBooleanTrue)
        CFDictionarySetValue(options, kCGImageSourceShouldCacheImmediately, kCFBooleanTrue)
        CFDictionarySetValue(options, kCGImageSourceThumbnailMaxPixelSize, maxPixels)
        CFRelease(maxPixels)
        val thumbnail = CGImageSourceCreateThumbnailAtIndex(src, 0u, options)
        CFRelease(options)
        thumbnail ?: return@withImageSource null
        try {
            draw(thumbnail, target)
        } finally {
            CGImageRelease(thumbnail)
        }
    }

    private fun draw(image: CGImageRef, target: PixelSize): Rendered? {
        val alphaInfo = CGImageGetAlphaInfo(image)
        val alphaChannel = alphaInfo != CGImageAlphaInfo.kCGImageAlphaNone &&
            alphaInfo != CGImageAlphaInfo.kCGImageAlphaNoneSkipFirst &&
            alphaInfo != CGImageAlphaInfo.kCGImageAlphaNoneSkipLast
        val space = CGColorSpaceCreateDeviceRGB()
        val context = CGBitmapContextCreate(
            null,
            target.width.convert(),
            target.height.convert(),
            8u,
            (target.width * 4).convert(),
            space,
            CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
        )
        CGColorSpaceRelease(space)
        context ?: return null
        CGContextSetInterpolationQuality(context, kCGInterpolationHigh)
        CGContextDrawImage(context, CGRectMake(0.0, 0.0, target.width.toDouble(), target.height.toDouble()), image)
        return IosRendered(context, if (alphaChannel) anyTransparent(context, target) else false)
    }

    private fun anyTransparent(context: CGContextRef, size: PixelSize): Boolean {
        val data = CGBitmapContextGetData(context)?.reinterpret<UByteVar>() ?: return true
        val stride = CGBitmapContextGetBytesPerRow(context).toInt()
        for (y in 0 until size.height) {
            val row = y * stride
            for (x in 0 until size.width) if (data[row + x * 4 + 3].toInt() != 0xFF) return true
        }
        return false
    }
}

private class IosRendered(private val context: CGContextRef, override val realAlpha: Boolean?) : Rendered {
    override fun encode(format: OutputFormat, quality: Float): ByteArray {
        val image = CGBitmapContextCreateImage(context) ?: error("CGBitmapContextCreateImage failed")
        val data = CFDataCreateMutable(null, 0) ?: error("CFDataCreateMutable failed")
        val type = CFStringCreateWithCString(
            null,
            when (format) {
                OutputFormat.Jpeg -> "public.jpeg"
                OutputFormat.Png -> "public.png"
            },
            kCFStringEncodingUTF8,
        )
        try {
            val destination = CGImageDestinationCreateWithData(data, type, 1u, null) ?: error("CGImageDestinationCreateWithData failed")
            try {
                val properties = dictionary()
                if (format == OutputFormat.Jpeg) {
                    val q = doubleNumber(quality.toDouble())
                    CFDictionarySetValue(properties, kCGImageDestinationLossyCompressionQuality, q)
                    CFRelease(q)
                }
                CGImageDestinationAddImage(destination, image, properties)
                CFRelease(properties)
                check(CGImageDestinationFinalize(destination)) { "CGImageDestinationFinalize failed" }
            } finally {
                CFRelease(destination)
            }
            val length = CFDataGetLength(data).toInt()
            val bytes = CFDataGetBytePtr(data) ?: error("empty encode")
            return ByteArray(length) { bytes[it].toByte() }
        } finally {
            CFRelease(type)
            CFRelease(data)
            CGImageRelease(image)
        }
    }

    override fun close() {
        CGContextRelease(context)
    }
}

private inline fun <T> withImageSource(bytes: ByteArray, block: (CGImageSourceRef) -> T?): T? {
    if (bytes.isEmpty()) return null
    val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.convert()) } ?: return null
    try {
        val source = CGImageSourceCreateWithData(data, null) ?: return null
        try {
            return block(source)
        } finally {
            CFRelease(source)
        }
    } finally {
        CFRelease(data)
    }
}

private fun dictionary(): CFMutableDictionaryRef =
    CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        ?: error("CFDictionaryCreateMutable failed")

private fun number(value: Int): CFNumberRef = memScoped {
    val v = alloc<IntVar>()
    v.value = value
    CFNumberCreate(null, kCFNumberIntType, v.ptr) ?: error("CFNumberCreate failed")
}

private fun doubleNumber(value: Double): CFNumberRef = memScoped {
    val v = alloc<DoubleVar>()
    v.value = value
    CFNumberCreate(null, kCFNumberDoubleType, v.ptr) ?: error("CFNumberCreate failed")
}

private fun intValue(dictionary: CFDictionaryRef, key: CFStringRef?): Int? {
    val raw: CPointer<*> = CFDictionaryGetValue(dictionary, key) ?: return null
    return memScoped {
        val v = alloc<IntVar>()
        if (CFNumberGetValue(raw.reinterpret(), kCFNumberIntType, v.ptr)) v.value else null
    }
}
