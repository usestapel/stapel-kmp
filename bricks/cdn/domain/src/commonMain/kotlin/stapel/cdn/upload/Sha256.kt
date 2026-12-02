package stapel.cdn.upload

import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.readByteArray

/**
 * Streaming SHA-256 (FIPS 180-4) in common code: the dedup key stapel-cdn computes over the same
 * bytes (`hashlib.sha256(...).hexdigest()`). Fed in chunks, so a file is never held whole in memory.
 */
internal class Sha256 {
    private val h = intArrayOf(
        0x6a09e667, 0xbb67ae85.toInt(), 0x3c6ef372, 0xa54ff53a.toInt(),
        0x510e527f, 0x9b05688c.toInt(), 0x1f83d9ab, 0x5be0cd19,
    )
    private val block = ByteArray(64)
    private var blockLength = 0
    private var total = 0L
    private val w = IntArray(64)

    fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        var i = offset
        val end = offset + length
        total += length
        while (i < end) {
            val n = minOf(64 - blockLength, end - i)
            bytes.copyInto(block, blockLength, i, i + n)
            blockLength += n
            i += n
            if (blockLength == 64) {
                compress(block)
                blockLength = 0
            }
        }
    }

    fun digest(): ByteArray {
        val bitLength = total * 8
        val pad = ByteArray(if (blockLength < 56) 56 - blockLength else 120 - blockLength)
        pad[0] = 0x80.toByte()
        val savedTotal = total
        update(pad)
        val len = ByteArray(8) { (bitLength ushr (56 - 8 * it)).toByte() }
        update(len)
        total = savedTotal
        return ByteArray(32) { (h[it / 4] ushr (24 - 8 * (it % 4))).toByte() }
    }

    private fun compress(b: ByteArray) {
        for (t in 0 until 16) {
            val o = t * 4
            w[t] = (b[o].toInt() and 0xff shl 24) or (b[o + 1].toInt() and 0xff shl 16) or
                (b[o + 2].toInt() and 0xff shl 8) or (b[o + 3].toInt() and 0xff)
        }
        for (t in 16 until 64) {
            val s0 = w[t - 15].rotateRight(7) xor w[t - 15].rotateRight(18) xor (w[t - 15] ushr 3)
            val s1 = w[t - 2].rotateRight(17) xor w[t - 2].rotateRight(19) xor (w[t - 2] ushr 10)
            w[t] = w[t - 16] + s0 + w[t - 7] + s1
        }
        var a = h[0]
        var bb = h[1]
        var c = h[2]
        var d = h[3]
        var e = h[4]
        var f = h[5]
        var g = h[6]
        var hh = h[7]
        for (t in 0 until 64) {
            val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
            val ch = (e and f) xor (e.inv() and g)
            val t1 = hh + s1 + ch + K[t] + w[t]
            val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
            val maj = (a and bb) xor (a and c) xor (bb and c)
            hh = g
            g = f
            f = e
            e = d + t1
            d = c
            c = bb
            bb = a
            a = t1 + s0 + maj
        }
        h[0] += a
        h[1] += bb
        h[2] += c
        h[3] += d
        h[4] += e
        h[5] += f
        h[6] += g
        h[7] += hh
    }

    companion object {
        private val K = longArrayOf(
            0x428a2f98L, 0x71374491L, 0xb5c0fbcfL, 0xe9b5dba5L, 0x3956c25bL, 0x59f111f1L,
            0x923f82a4L, 0xab1c5ed5L, 0xd807aa98L, 0x12835b01L, 0x243185beL, 0x550c7dc3L,
            0x72be5d74L, 0x80deb1feL, 0x9bdc06a7L, 0xc19bf174L, 0xe49b69c1L, 0xefbe4786L,
            0x0fc19dc6L, 0x240ca1ccL, 0x2de92c6fL, 0x4a7484aaL, 0x5cb0a9dcL, 0x76f988daL,
            0x983e5152L, 0xa831c66dL, 0xb00327c8L, 0xbf597fc7L, 0xc6e00bf3L, 0xd5a79147L,
            0x06ca6351L, 0x14292967L, 0x27b70a85L, 0x2e1b2138L, 0x4d2c6dfcL, 0x53380d13L,
            0x650a7354L, 0x766a0abbL, 0x81c2c92eL, 0x92722c85L, 0xa2bfe8a1L, 0xa81a664bL,
            0xc24b8b70L, 0xc76c51a3L, 0xd192e819L, 0xd6990624L, 0xf40e3585L, 0x106aa070L,
            0x19a4c116L, 0x1e376c08L, 0x2748774cL, 0x34b0bcb5L, 0x391c0cb3L, 0x4ed8aa4aL,
            0x5b9cca4fL, 0x682e6ff3L, 0x748f82eeL, 0x78a5636fL, 0x84c87814L, 0x8cc70208L,
            0x90befffaL, 0xa4506cebL, 0xbef9a3f7L, 0xc67178f2L,
        ).map { it.toInt() }.toIntArray()

        /** Lowercase hex SHA-256 of everything [source] yields, read [chunk] bytes at a time; closes it. */
        fun hex(source: RawSource, chunk: Long = 64L * 1024): String {
            val sha = Sha256()
            val buffer = Buffer()
            source.use {
                while (it.readAtMostTo(buffer, chunk) >= 0) {
                    val bytes = buffer.readByteArray()
                    sha.update(bytes)
                }
            }
            return sha.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        }
    }
}
