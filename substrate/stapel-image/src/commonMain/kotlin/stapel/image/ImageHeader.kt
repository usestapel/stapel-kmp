package stapel.image

/**
 * An encoded picture format, recognised from the file's first bytes ([readImageHeader]).
 *
 * @property extension the file extension stapel-cdn stores for it, dot included.
 * @property mime the MIME type.
 * @property canCarryAlpha whether the format can hold transparency at all.
 */
public enum class ImageFormat(public val extension: String, public val mime: String, public val canCarryAlpha: Boolean) {
    /** JPEG (never transparent). */
    Jpeg(".jpg", "image/jpeg", false),

    /** PNG. */
    Png(".png", "image/png", true),

    /** GIF (possibly animated). */
    Gif(".gif", "image/gif", true),

    /** WebP (possibly animated). */
    WebP(".webp", "image/webp", true),

    /** HEIC / HEIF. */
    Heic(".heic", "image/heic", true),

    /** AVIF. */
    Avif(".avif", "image/avif", true),

    /** BMP. */
    Bmp(".bmp", "image/bmp", true),

    /** Not a picture this module recognises. */
    Unknown("", "application/octet-stream", false),
}

/**
 * The EXIF orientation of a stored picture (TIFF tag 0x0112): how to turn it for display.
 *
 * @property tag the TIFF tag value, 1..8.
 */
public enum class ExifOrientation(public val tag: Int) {
    /** 1: as stored. */
    Normal(1),

    /** 2: mirrored left to right. */
    FlipHorizontal(2),

    /** 3: turned half way. */
    Rotate180(3),

    /** 4: mirrored top to bottom. */
    FlipVertical(4),

    /** 5: mirrored across the main diagonal. */
    Transpose(5),

    /** 6: turned a quarter clockwise for display (the usual portrait phone photo). */
    Rotate90(6),

    /** 7: mirrored across the anti-diagonal. */
    Transverse(7),

    /** 8: turned a quarter counter-clockwise for display. */
    Rotate270(8),
    ;

    /** Whether display exchanges width and height (tags 5–8). */
    public val swapsAxes: Boolean get() = tag >= 5

    /** The display size of a picture stored at [stored]. */
    public fun displaySize(stored: PixelSize): PixelSize = if (swapsAxes) stored.swapped() else stored

    /** The stored-orientation size of a picture shown at [display]. */
    public fun storedSize(display: PixelSize): PixelSize = if (swapsAxes) display.swapped() else display

    /**
     * The affine map from a stored picture of [width] × [height] pixels (already scaled) onto its
     * display canvas: `x' = a·x + c·y + tx`, `y' = b·x + d·y + ty`.
     */
    public fun matrix(width: Int, height: Int): OrientationMatrix {
        val w = width.toDouble()
        val h = height.toDouble()
        return when (this) {
            Normal -> OrientationMatrix(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            FlipHorizontal -> OrientationMatrix(-1.0, 0.0, 0.0, 1.0, w, 0.0)
            Rotate180 -> OrientationMatrix(-1.0, 0.0, 0.0, -1.0, w, h)
            FlipVertical -> OrientationMatrix(1.0, 0.0, 0.0, -1.0, 0.0, h)
            Transpose -> OrientationMatrix(0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
            Rotate90 -> OrientationMatrix(0.0, 1.0, -1.0, 0.0, h, 0.0)
            Transverse -> OrientationMatrix(0.0, -1.0, -1.0, 0.0, h, w)
            Rotate270 -> OrientationMatrix(0.0, -1.0, 1.0, 0.0, 0.0, w)
        }
    }

    /** Lookup by tag. */
    public companion object {
        /** The orientation of TIFF tag value [tag]; anything outside 1..8 is [Normal]. */
        public fun fromTag(tag: Int): ExifOrientation = entries.firstOrNull { it.tag == tag } ?: Normal
    }
}

/**
 * A 2-D affine map `x' = a·x + c·y + tx`, `y' = b·x + d·y + ty` (the column order of
 * `java.awt.geom.AffineTransform(a, b, c, d, tx, ty)` and of a `CGAffineTransform`).
 *
 * @property a x scale.
 * @property b y shear (x contribution to y').
 * @property c x shear (y contribution to x').
 * @property d y scale.
 * @property tx x translation.
 * @property ty y translation.
 */
public data class OrientationMatrix(
    val a: Double,
    val b: Double,
    val c: Double,
    val d: Double,
    val tx: Double,
    val ty: Double,
) {
    /** The image of point ([x], [y]). */
    public fun apply(x: Double, y: Double): Pair<Double, Double> = Pair(a * x + c * y + tx, b * x + d * y + ty)
}

/**
 * What the first bytes of a picture say, read without decoding a pixel. Every fact that the bytes
 * read did not settle is null (unknown), never a guess.
 *
 * @property format the format from the magic bytes.
 * @property size the stored pixel size, when the header carries it within the bytes read.
 * @property orientation the EXIF orientation (a picture without EXIF is [ExifOrientation.Normal]).
 * @property hasLocation whether location metadata travels with the file (EXIF GPS; XMP or an EXIF
 *   block that was not read count as unknown).
 * @property hasAlpha whether the stored pixels have an alpha channel (a channel, not proof that any
 *   pixel is transparent).
 * @property animated whether the file holds more than one frame.
 */
public data class ImageHeader(
    val format: ImageFormat,
    val size: PixelSize? = null,
    val orientation: ExifOrientation? = null,
    val hasLocation: Boolean? = null,
    val hasAlpha: Boolean? = null,
    val animated: Boolean? = null,
)

/**
 * Reads the format and the metadata facts the upload policy needs from the first bytes of a file
 * (64 KiB is enough for any EXIF block, which the JPEG standard caps at 64 KiB). Never throws:
 * malformed or truncated input yields unknown (null) facts.
 */
public fun readImageHeader(bytes: ByteArray): ImageHeader {
    val r = Bytes(bytes)
    return when {
        r.u8(0) == 0xFF && r.u8(1) == 0xD8 && r.u8(2) == 0xFF -> readJpeg(r)
        r.ascii(0, 8) == "\u0089PNG\r\n\u001A\n" -> readPng(r)
        r.ascii(0, 6) == "GIF87a" || r.ascii(0, 6) == "GIF89a" -> ImageHeader(
            ImageFormat.Gif,
            size = r.size(r.le16(6), r.le16(8)),
            orientation = ExifOrientation.Normal,
            hasLocation = false,
            hasAlpha = null,
            animated = null,
        )
        r.ascii(0, 4) == "RIFF" && r.ascii(8, 4) == "WEBP" -> readWebP(r)
        r.ascii(4, 4) == "ftyp" -> readIsoBmff(r)
        r.ascii(0, 2) == "BM" -> ImageHeader(
            ImageFormat.Bmp,
            size = r.le32(18)?.let { w -> r.le32(22)?.let { h -> r.size(w, if (h < 0) -h else h) } },
            orientation = ExifOrientation.Normal,
            hasLocation = false,
        )
        else -> ImageHeader(ImageFormat.Unknown)
    }
}

/** A JPEG: walk the marker segments up to the first scan, reading SOFn and the APP1 blocks. */
private fun readJpeg(r: Bytes): ImageHeader {
    var pos = 2
    var size: PixelSize? = null
    var orientation: ExifOrientation? = null
    var location: Boolean? = false
    var reachedScan = false
    var exifUnread = false
    while (pos + 4 <= r.length) {
        if (r.u8(pos) != 0xFF) break
        val marker = r.u8(pos + 1) ?: break
        if (marker == 0xFF) {
            pos++
            continue
        }
        if (marker == 0xD8 || marker in 0xD0..0xD7 || marker == 0x01) {
            pos += 2
            continue
        }
        if (marker == 0xDA || marker == 0xD9) {
            reachedScan = true
            break
        }
        val length = r.be16(pos + 2) ?: break
        if (length < 2) break
        val body = pos + 4
        when {
            marker in SOF_MARKERS -> {
                val h = r.be16(body + 1)
                val w = r.be16(body + 3)
                if (w != null && h != null) size = r.size(w, h)
            }
            marker == 0xE1 && r.ascii(body, 6) == "Exif\u0000\u0000" -> {
                if (body + length - 2 > r.length) {
                    // The EXIF block runs past the bytes read: nothing in it is known.
                    exifUnread = true
                    location = null
                } else {
                    val exif = readTiff(r, body + 6, body + length - 2)
                    if (orientation == null) orientation = exif.first
                    when (exif.second) {
                        true -> location = true
                        null -> if (location == false) location = null
                        false -> Unit
                    }
                }
            }
            // XMP can carry exif:GPS* — whether it does is not read here.
            marker == 0xE1 && location == false -> location = null
        }
        pos += 2 + length
    }
    if (!reachedScan && size == null) {
        // Truncated before the frame header: the metadata seen so far may be incomplete.
        return ImageHeader(ImageFormat.Jpeg, null, orientation, if (location == true) true else null, false, false)
    }
    val known = orientation ?: if (exifUnread) null else ExifOrientation.Normal
    return ImageHeader(ImageFormat.Jpeg, size, known, location, false, false)
}

private val SOF_MARKERS = setOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)

/**
 * A TIFF structure (an EXIF block) in `[start, end)`: the orientation of IFD0 and whether a GPS IFD
 * pointer (tag 0x8825) is present. Malformed → (null, null).
 */
private fun readTiff(r: Bytes, start: Int, end: Int): Pair<ExifOrientation?, Boolean?> {
    val little = when (r.ascii(start, 2)) {
        "II" -> true
        "MM" -> false
        else -> return Pair(null, null)
    }
    fun u16(at: Int): Int? = if (at + 2 > end) null else if (little) r.le16(at) else r.be16(at)
    fun u32(at: Int): Long? = if (at + 4 > end) null else if (little) r.le32u(at) else r.be32u(at)
    if (u16(start + 2) != 42) return Pair(null, null)
    val ifd0 = u32(start + 4) ?: return Pair(null, null)
    val ifd = start + ifd0.toInt()
    val count = u16(ifd) ?: return Pair(null, null)
    var orientation = ExifOrientation.Normal
    var gps = false
    for (i in 0 until count) {
        val entry = ifd + 2 + i * 12
        val tag = u16(entry) ?: return Pair(null, null)
        when (tag) {
            0x0112 -> orientation = ExifOrientation.fromTag(u16(entry + 8) ?: 1)
            0x8825 -> gps = true
        }
    }
    return Pair(orientation, gps)
}

/** A PNG: IHDR, then the chunks before the first IDAT (tRNS → alpha, eXIf → metadata). */
private fun readPng(r: Bytes): ImageHeader {
    val w = r.be32(16)
    val h = r.be32(20)
    val colourType = r.u8(25)
    var alpha: Boolean? = when (colourType) {
        4, 6 -> true
        else -> null
    }
    var location: Boolean? = false
    var animated: Boolean? = null
    var pos = 8
    var reachedData = false
    while (pos + 8 <= r.length) {
        val length = r.be32(pos) ?: break
        if (length < 0) break
        when (r.ascii(pos + 4, 4)) {
            "IDAT" -> {
                reachedData = true
                break
            }
            "tRNS" -> alpha = true
            "eXIf", "iTXt", "zTXt", "tEXt" -> location = null
            "acTL" -> animated = true
        }
        pos += 12 + length
    }
    if (reachedData) {
        if (alpha == null) alpha = false
        if (animated == null) animated = false
    }
    return ImageHeader(
        ImageFormat.Png,
        size = if (w != null && h != null) r.size(w, h) else null,
        orientation = ExifOrientation.Normal,
        hasLocation = if (reachedData) location else null,
        hasAlpha = alpha,
        animated = animated,
    )
}

/** A WebP: the first chunk (VP8X carries the flags; VP8 / VP8L are a single still frame). */
private fun readWebP(r: Bytes): ImageHeader = when (r.ascii(12, 4)) {
    "VP8X" -> {
        val flags = r.u8(20) ?: 0
        val w = r.le24(24)?.plus(1)
        val h = r.le24(27)?.plus(1)
        val metadata = flags and 0x0C != 0
        ImageHeader(
            ImageFormat.WebP,
            size = if (w != null && h != null) r.size(w, h) else null,
            orientation = if (flags and 0x08 != 0) null else ExifOrientation.Normal,
            hasLocation = if (metadata) null else false,
            hasAlpha = flags and 0x10 != 0,
            animated = flags and 0x02 != 0,
        )
    }
    "VP8 " -> ImageHeader(
        ImageFormat.WebP,
        size = r.le16(26)?.let { w -> r.le16(28)?.let { h -> r.size(w and 0x3FFF, h and 0x3FFF) } },
        orientation = ExifOrientation.Normal,
        hasLocation = false,
        hasAlpha = false,
        animated = false,
    )
    "VP8L" -> {
        val bits = r.le32u(21)
        ImageHeader(
            ImageFormat.WebP,
            size = bits?.let { r.size(((it and 0x3FFF) + 1).toInt(), (((it shr 14) and 0x3FFF) + 1).toInt()) },
            orientation = ExifOrientation.Normal,
            hasLocation = false,
            hasAlpha = bits?.let { (it shr 28) and 1L == 1L },
            animated = false,
        )
    }
    else -> ImageHeader(ImageFormat.WebP)
}

/** An ISO base media file: HEIC/HEIF or AVIF by the major and compatible brands. */
private fun readIsoBmff(r: Bytes): ImageHeader {
    val boxSize = r.be32(0) ?: return ImageHeader(ImageFormat.Unknown)
    val brands = buildList {
        add(r.ascii(8, 4))
        var at = 16
        while (at + 4 <= minOf(boxSize, r.length)) {
            add(r.ascii(at, 4))
            at += 4
        }
    }
    return when {
        brands.any { it == "avif" || it == "avis" } -> ImageHeader(ImageFormat.Avif)
        brands.any { it in HEIF_BRANDS } -> ImageHeader(ImageFormat.Heic)
        else -> ImageHeader(ImageFormat.Unknown)
    }
}

private val HEIF_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1")

/** Bounds-checked big/little-endian reads over a byte array; out of range is null. */
private class Bytes(private val b: ByteArray) {
    val length: Int get() = b.size

    fun u8(at: Int): Int? = if (at < 0 || at >= b.size) null else b[at].toInt() and 0xFF

    fun be16(at: Int): Int? {
        val hi = u8(at) ?: return null
        val lo = u8(at + 1) ?: return null
        return (hi shl 8) or lo
    }

    fun le16(at: Int): Int? {
        val lo = u8(at) ?: return null
        val hi = u8(at + 1) ?: return null
        return (hi shl 8) or lo
    }

    fun le24(at: Int): Int? {
        val lo = le16(at) ?: return null
        val hi = u8(at + 2) ?: return null
        return (hi shl 16) or lo
    }

    fun be32u(at: Int): Long? {
        val hi = be16(at) ?: return null
        val lo = be16(at + 2) ?: return null
        return (hi.toLong() shl 16) or lo.toLong()
    }

    fun le32u(at: Int): Long? {
        val lo = le16(at) ?: return null
        val hi = le16(at + 2) ?: return null
        return (hi.toLong() shl 16) or lo.toLong()
    }

    fun be32(at: Int): Int? = be32u(at)?.toInt()

    fun le32(at: Int): Int? = le32u(at)?.toInt()

    fun ascii(at: Int, count: Int): String {
        if (at < 0 || at + count > b.size) return ""
        return CharArray(count) { (b[at + it].toInt() and 0xFF).toChar() }.concatToString()
    }

    fun size(w: Int?, h: Int?): PixelSize? = if (w != null && h != null && w > 0 && h > 0) PixelSize(w, h) else null
}
