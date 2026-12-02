package stapel.audio.platform

import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** A mono 16-bit little-endian PCM WAV of a [hz] sine at half scale, [millis] long. */
fun sineWav(millis: Int, hz: Double = 440.0, rate: Int = 44_100): ByteArray {
    val samples = rate * millis / 1000
    val data = samples * 2
    val out = ByteArray(44 + data)
    var at = 0
    fun ascii(text: String) = text.forEach { out[at++] = it.code.toByte() }
    fun int32(value: Int) = repeat(4) { out[at++] = (value shr (8 * it)).toByte() }
    fun int16(value: Int) = repeat(2) { out[at++] = (value shr (8 * it)).toByte() }
    ascii("RIFF"); int32(36 + data); ascii("WAVE")
    ascii("fmt "); int32(16); int16(1); int16(1); int32(rate); int32(rate * 2); int16(2); int16(16)
    ascii("data"); int32(data)
    for (i in 0 until samples) int16((sin(2 * PI * hz * i / rate) * 16_383).roundToInt())
    return out
}

/** [bytes] written to a new file named [name] in a fresh temporary directory; its path. */
fun tempFile(name: String, bytes: ByteArray): String {
    val dir = Path(SystemTemporaryDirectory, "stapel-audio-platform-${Random.nextLong().toULong()}")
    SystemFileSystem.createDirectories(dir)
    val path = Path(dir, name)
    SystemFileSystem.sink(path).buffered().use { it.write(bytes) }
    return path.toString()
}

/** A fresh empty temporary directory. */
fun tempDir(): String {
    val dir = Path(SystemTemporaryDirectory, "stapel-audio-platform-${Random.nextLong().toULong()}")
    SystemFileSystem.createDirectories(dir)
    return dir.toString()
}
