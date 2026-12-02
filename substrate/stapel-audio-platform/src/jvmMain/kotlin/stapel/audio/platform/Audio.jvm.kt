package stapel.audio.platform

import stapel.audio.AudioFailure
import stapel.audio.AudioFileFormat
import stapel.audio.MicPermission
import stapel.audio.engine.AudioFocus
import stapel.audio.engine.MicrophoneAccess
import stapel.audio.engine.PlayerEngine
import stapel.audio.engine.PlayerEngineEvents
import stapel.audio.engine.PlayerEngineFactory
import stapel.audio.engine.PlayerEngineOpen
import stapel.audio.engine.RecorderEngine
import stapel.runtime.PlatformContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.DataLine
import javax.sound.sampled.LineEvent
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.TargetDataLine
import javax.sound.sampled.UnsupportedAudioFileException
import kotlin.math.abs
import kotlin.math.max
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

public actual fun audioDirectories(platform: PlatformContext): AudioDirectories {
    val root = File(System.getProperty("java.io.tmpdir"), "stapel-audio")
    return AudioDirectories(recordings = File(root, "recordings").path, downloads = File(root, "downloads").path)
}

/** The desktop has no shared audio session to take or lose. */
internal actual fun platformAudioFocus(platform: PlatformContext): AudioFocus = AudioFocus.Always

internal actual fun platformRecorderEngine(platform: PlatformContext): RecorderEngine = WavRecorderEngine()

/** The JVM has no microphone permission of its own (the OS may still silence the input; see MODULE.md). */
internal actual fun platformMicrophoneAccess(platform: PlatformContext): MicrophoneAccess = object : MicrophoneAccess {
    override suspend fun status(): MicPermission = MicPermission.Granted

    override suspend fun request(): MicPermission = MicPermission.Granted
}

internal actual fun platformPlayerEngines(platform: PlatformContext): PlayerEngineFactory = ClipPlayerEngines()

/** 44.1 kHz, 16-bit, mono, signed little-endian PCM: what the WAV file holds. */
internal val RECORDING_FORMAT: AudioFormat = AudioFormat(44_100f, 16, 1, true, false)

/**
 * Records the default input line into a WAV file: a reader thread streams PCM straight to disk (no
 * in-memory copy) and keeps the peak sample for [level]; [stop] patches the RIFF sizes.
 */
internal class WavRecorderEngine : RecorderEngine {
    override val format: AudioFileFormat get() = AudioFileFormat.Wav

    private var line: TargetDataLine? = null
    private var file: RandomAccessFile? = null
    private var reader: Thread? = null
    private val peak = AtomicInteger(0)

    @Volatile
    private var running = false

    @Volatile
    private var writeFailed = false

    override fun start(path: String): AudioFailure? {
        val info = DataLine.Info(TargetDataLine::class.java, RECORDING_FORMAT)
        if (!AudioSystem.isLineSupported(info)) return AudioFailure.NoInput
        val opened = try {
            (AudioSystem.getLine(info) as TargetDataLine).apply { open(RECORDING_FORMAT) }
        } catch (e: LineUnavailableException) {
            return AudioFailure.Busy
        } catch (e: IllegalArgumentException) {
            return AudioFailure.NoInput
        } catch (e: SecurityException) {
            return AudioFailure.Platform(e.message ?: "microphone access refused")
        }
        val out = try {
            RandomAccessFile(path, "rw").apply {
                setLength(0)
                write(wavHeader(0))
            }
        } catch (e: IOException) {
            opened.close()
            return AudioFailure.Io(e.message ?: "cannot write $path")
        }
        line = opened
        file = out
        peak.set(0)
        writeFailed = false
        running = true
        opened.start()
        reader = Thread({ pump(opened, out) }, "stapel-audio-recorder").apply {
            isDaemon = true
            start()
        }
        return null
    }

    private fun pump(line: TargetDataLine, out: RandomAccessFile) {
        val buffer = ByteArray(line.bufferSize.coerceAtLeast(4096) / 4 * 2)
        while (running) {
            val read = line.read(buffer, 0, buffer.size)
            if (read <= 0) continue
            var loudest = 0
            var i = 0
            while (i + 1 < read) {
                val sample = (buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)
                loudest = max(loudest, abs(sample.toShort().toInt()))
                i += 2
            }
            peak.accumulateAndGet(loudest, ::max)
            try {
                out.write(buffer, 0, read)
            } catch (e: IOException) {
                writeFailed = true
                running = false
            }
        }
    }

    override fun level(): Float = (peak.getAndSet(0) / 32_767f).coerceIn(0f, 1f)

    override fun stop(): Boolean {
        val out = file ?: return false
        halt()
        return try {
            val dataBytes = out.length() - WAV_HEADER_BYTES
            out.seek(0)
            out.write(wavHeader(dataBytes))
            !writeFailed && dataBytes > 0
        } catch (e: IOException) {
            false
        } finally {
            closeFile()
        }
    }

    override fun abort() {
        halt()
        closeFile()
    }

    private fun halt() {
        running = false
        line?.let {
            it.stop()
            it.close()
        }
        line = null
        reader?.join(JOIN_MILLIS)
        reader = null
    }

    private fun closeFile() {
        try {
            file?.close()
        } catch (e: IOException) {
            // The file is finished or about to be deleted; nothing to recover.
        }
        file = null
    }

    private companion object {
        const val JOIN_MILLIS = 2_000L
    }
}

internal const val WAV_HEADER_BYTES: Int = 44

/** A canonical 44-byte RIFF/WAVE header for [dataBytes] of [RECORDING_FORMAT] PCM. */
internal fun wavHeader(dataBytes: Long): ByteArray {
    val channels = RECORDING_FORMAT.channels
    val rate = RECORDING_FORMAT.sampleRate.toInt()
    val bits = RECORDING_FORMAT.sampleSizeInBits
    val blockAlign = channels * bits / 8
    val header = java.nio.ByteBuffer.allocate(WAV_HEADER_BYTES).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray(Charsets.US_ASCII))
    header.putInt((36 + dataBytes).coerceAtMost(UInt.MAX_VALUE.toLong()).toInt())
    header.put("WAVE".toByteArray(Charsets.US_ASCII))
    header.put("fmt ".toByteArray(Charsets.US_ASCII))
    header.putInt(16)
    header.putShort(1)
    header.putShort(channels.toShort())
    header.putInt(rate)
    header.putInt(rate * blockAlign)
    header.putShort(blockAlign.toShort())
    header.putShort(bits.toShort())
    header.put("data".toByteArray(Charsets.US_ASCII))
    header.putInt(dataBytes.coerceAtMost(UInt.MAX_VALUE.toLong()).toInt())
    return header.array()
}

/**
 * Plays what `javax.sound.sampled` can decode (WAV, AIFF, AU) through a [Clip]. AAC / `.m4a` has no
 * decoder in the JDK: opening one fails with [AudioFailure.Unsupported]. A Clip has no rate control, so
 * the speed stays 1×.
 */
internal class ClipPlayerEngines : PlayerEngineFactory {
    override val speedSupported: Boolean get() = false

    override fun open(path: String, events: PlayerEngineEvents): PlayerEngineOpen {
        // Decode first: an undecodable file is Unsupported whether or not this machine has an output.
        val stream = try {
            AudioSystem.getAudioInputStream(File(path))
        } catch (e: UnsupportedAudioFileException) {
            return PlayerEngineOpen.Failed(AudioFailure.Unsupported("the desktop JVM cannot decode ${File(path).extension.ifEmpty { "this file" }}"))
        } catch (e: IOException) {
            return PlayerEngineOpen.Failed(AudioFailure.Io(e.message ?: "cannot read $path"))
        }
        val clip = stream.use {
            val opened = try {
                AudioSystem.getClip()
            } catch (e: LineUnavailableException) {
                return PlayerEngineOpen.Failed(AudioFailure.Busy)
            } catch (e: IllegalArgumentException) {
                return PlayerEngineOpen.Failed(AudioFailure.NoOutput)
            } catch (e: SecurityException) {
                return PlayerEngineOpen.Failed(AudioFailure.Platform(e.message ?: "audio output refused"))
            }
            try {
                opened.open(it)
            } catch (e: LineUnavailableException) {
                opened.close()
                return PlayerEngineOpen.Failed(AudioFailure.Busy)
            } catch (e: IllegalArgumentException) {
                opened.close()
                return PlayerEngineOpen.Failed(AudioFailure.Unsupported(e.message ?: "no line for this format"))
            } catch (e: IOException) {
                opened.close()
                return PlayerEngineOpen.Failed(AudioFailure.Io(e.message ?: "cannot read $path"))
            }
            opened
        }
        return PlayerEngineOpen.Opened(ClipEngine(clip, events))
    }
}

private class ClipEngine(private val clip: Clip, private val events: PlayerEngineEvents) : PlayerEngine {
    @Volatile
    private var pausing = false

    init {
        clip.addLineListener { event ->
            if (event.type == LineEvent.Type.STOP && !pausing && clip.framePosition >= clip.frameLength) events.completed()
        }
    }

    override val duration: Duration? get() = clip.microsecondLength.takeIf { it > 0 }?.microseconds
    override val position: Duration get() = clip.microsecondPosition.microseconds

    override fun play() {
        pausing = false
        if (clip.framePosition >= clip.frameLength) clip.framePosition = 0
        clip.start()
    }

    override fun pause() {
        pausing = true
        clip.stop()
    }

    override fun seekTo(position: Duration) {
        clip.microsecondPosition = position.inWholeMicroseconds.coerceIn(0, clip.microsecondLength)
    }

    override fun setSpeed(factor: Float): Boolean = factor == 1f

    override fun release() {
        pausing = true
        clip.stop()
        clip.close()
    }
}
