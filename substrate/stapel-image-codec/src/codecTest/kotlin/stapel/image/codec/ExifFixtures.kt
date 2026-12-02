package stapel.image.codec

/**
 * Builds EXIF blocks and splices them into JPEG bytes, so every metadata test runs on a real file
 * structure. The GPS IFD carries the ASCII sentinel [GPS_SENTINEL] (GPSMapDatum) and IFD0 carries
 * [DESC_SENTINEL] (ImageDescription): a byte search for them proves metadata survived or not
 * without trusting any parser.
 */
object ExifFixtures {
    const val GPS_SENTINEL: String = "STAPEL-TEST-GPS"
    const val DESC_SENTINEL: String = "STAPEL-TEST-DESC"

    private class Entry(val tag: Int, val type: Int, val count: Int, val value: ByteArray)

    /** The APP1 payload (`Exif\0\0` + TIFF) with [orientation] (null = no tag) and a GPS IFD when [gps]. */
    fun exifPayload(orientation: Int?, gps: Boolean, little: Boolean = true): ByteArray {
        fun u16(v: Int) = if (little) byteArrayOf(v.toByte(), (v shr 8).toByte()) else byteArrayOf((v shr 8).toByte(), v.toByte())
        fun u32(v: Int) = if (little) {
            byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        } else {
            byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        }
        fun ascii(s: String) = (s + "\u0000").encodeToByteArray()

        val gpsEntries = listOf(
            Entry(0x0001, 2, 2, ascii("N")),
            Entry(0x0002, 5, 3, u32(55) + u32(1) + u32(45) + u32(1) + u32(0) + u32(1)),
            Entry(0x0012, 2, GPS_SENTINEL.length + 1, ascii(GPS_SENTINEL)),
        )
        fun ifdSize(entries: List<Entry>) = 2 + entries.size * 12 + 4
        fun dataSize(entries: List<Entry>) = entries.sumOf { if (it.value.size > 4) it.value.size else 0 }

        val ifd0Base = buildList {
            add(Entry(0x010E, 2, DESC_SENTINEL.length + 1, ascii(DESC_SENTINEL)))
            if (orientation != null) add(Entry(0x0112, 3, 1, u16(orientation)))
            if (gps) add(Entry(0x8825, 4, 1, u32(0)))
        }
        val ifd0Offset = 8
        val gpsOffset = ifd0Offset + ifdSize(ifd0Base) + dataSize(ifd0Base)
        val ifd0 = ifd0Base.map { if (it.tag == 0x8825) Entry(it.tag, it.type, it.count, u32(gpsOffset)) else it }

        fun writeIfd(offset: Int, entries: List<Entry>): ByteArray {
            var dataAt = offset + ifdSize(entries)
            var head = u16(entries.size)
            var data = ByteArray(0)
            for (e in entries) {
                head += u16(e.tag) + u16(e.type) + u32(e.count)
                if (e.value.size <= 4) {
                    head += e.value + ByteArray(4 - e.value.size)
                } else {
                    head += u32(dataAt)
                    data += e.value
                    dataAt += e.value.size
                }
            }
            return head + u32(0) + data
        }

        val tiffHeader = (if (little) "II" else "MM").encodeToByteArray() + u16(42) + u32(ifd0Offset)
        var tiff = tiffHeader + writeIfd(ifd0Offset, ifd0)
        if (gps) tiff += writeIfd(gpsOffset, gpsEntries)
        return "Exif".encodeToByteArray() + byteArrayOf(0, 0) + tiff
    }

    /** [jpeg] with its APP1 segments removed and an APP1 holding [payload] right after SOI. */
    fun withApp1(jpeg: ByteArray, payload: ByteArray): ByteArray {
        require(jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) { "not a JPEG" }
        var out = jpeg.copyOfRange(0, 2)
        val length = payload.size + 2
        out += byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()) + payload
        var pos = 2
        while (pos + 4 <= jpeg.size && jpeg[pos] == 0xFF.toByte()) {
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker == 0xDA) break
            val segLength = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            if (marker != 0xE1) out += jpeg.copyOfRange(pos, pos + 2 + segLength)
            pos += 2 + segLength
        }
        return out + jpeg.copyOfRange(pos, jpeg.size)
    }

    /** [jpeg] with EXIF [orientation] and, when [gps], a GPS block. */
    fun withExif(jpeg: ByteArray, orientation: Int?, gps: Boolean, little: Boolean = true): ByteArray =
        withApp1(jpeg, exifPayload(orientation, gps, little))

    /** Whether [bytes] contain [text] as ASCII. */
    fun contains(bytes: ByteArray, text: String): Boolean {
        val needle = text.encodeToByteArray()
        outer@ for (i in 0..bytes.size - needle.size) {
            for (j in needle.indices) if (bytes[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    /**
     * A minimal structurally valid JPEG prefix: SOI, a JFIF APP0, a baseline SOF0 of [width] × [height]
     * and a SOS marker (no scan data — enough for the header reader, not for a decoder).
     */
    fun headerOnlyJpeg(width: Int, height: Int): ByteArray {
        val app0 = byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0, 16) + "JFIF".encodeToByteArray() +
            byteArrayOf(0, 1, 1, 0, 0, 1, 0, 1, 0, 0)
        val sof = byteArrayOf(
            0xFF.toByte(), 0xC0.toByte(), 0, 11, 8,
            (height shr 8).toByte(), height.toByte(), (width shr 8).toByte(), width.toByte(),
            1, 1, 0x11, 0,
        )
        val sos = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 8, 1, 1, 0, 0, 63, 0)
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app0 + sof + sos + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    }
}
