package stapel.audio.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.os.Build
import stapel.audio.AudioFailure
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.audio.Interruption
import stapel.audio.engine.AudioFocus
import stapel.audio.engine.AudioFocusLease
import stapel.audio.engine.AudioPurpose
import stapel.audio.engine.PlayerEngine
import stapel.audio.engine.PlayerEngineEvents
import stapel.audio.engine.PlayerEngineFactory
import stapel.audio.engine.PlayerEngineOpen
import stapel.audio.engine.RecorderEngine
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.application
import stapel.runtime.sdkDeviceOnlyDirectory
import java.io.File
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** The platform's audio storages: files in [audioDirectories]. */
public actual fun audioStorages(platform: PlatformContext): AudioStorages = audioDirectories(platform).let {
    AudioStorages(AudioStorage.files(it.recordings), AudioStorage.files(it.downloads))
}

@OptIn(InternalStapelApi::class)
internal fun audioDirectories(platform: PlatformContext): AudioDirectories {
    val app = platform.application
    return AudioDirectories(
        recordings = sdkDeviceOnlyDirectory(app, "stapel-audio"),
        downloads = File(app.cacheDir, "stapel-audio").path,
    )
}

internal actual fun platformAudioFocus(platform: PlatformContext): AudioFocus = AndroidAudioFocus(platform.application)

internal actual fun platformRecorderEngine(platform: PlatformContext): RecorderEngine = MediaRecorderEngine(platform.application)

internal actual fun platformPlayerEngines(platform: PlatformContext): PlayerEngineFactory = MediaPlayerEngines()

/** Voice: speech content on the media usage, so it follows the media volume. */
internal val SPEECH: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()

/**
 * Audio focus: transient for playback (others duck or pause), exclusive transient for recording. Any
 * loss — permanent, transient (a call) or "may duck" (speech pauses instead of ducking) — interrupts.
 * During playback `ACTION_AUDIO_BECOMING_NOISY` (headphones unplugged) interrupts too.
 */
internal class AndroidAudioFocus(private val context: Context) : AudioFocus {
    private val manager: AudioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override fun acquire(purpose: AudioPurpose, onLost: (Interruption) -> Unit): AudioFocusLease? {
        val gain = when (purpose) {
            AudioPurpose.Playback -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            AudioPurpose.Recording -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
        }
        val listener = AudioManager.OnAudioFocusChangeListener { change -> if (change < 0) onLost(Interruption.FocusLost) }
        val abandon: () -> Unit
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(gain)
                .setAudioAttributes(SPEECH)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(listener)
                .build()
            if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return null
            abandon = { manager.abandonAudioFocusRequest(request) }
        } else {
            @Suppress("DEPRECATION")
            val granted = manager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, gain)
            if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return null
            @Suppress("DEPRECATION")
            abandon = { manager.abandonAudioFocus(listener) }
        }
        val noisy = if (purpose == AudioPurpose.Playback) {
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) onLost(Interruption.OutputRemoved)
                }
            }.also { context.registerReceiver(it, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)) }
        } else {
            null
        }
        return AudioFocusLease {
            noisy?.let(context::unregisterReceiver)
            abandon()
        }
    }
}

/** `MediaRecorder`: AAC in MPEG-4, 44.1 kHz mono, 96 kbps; the level is `maxAmplitude / 32767`. */
internal class MediaRecorderEngine(private val context: Context) : RecorderEngine {
    override val format: AudioFileFormat get() = AudioFileFormat.M4aAac

    private var recorder: MediaRecorder? = null

    @Volatile
    private var failed = false

    override suspend fun start(target: AudioHandle): AudioFailure? {
        val path = target.id
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        failed = false
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(SAMPLE_RATE)
            r.setAudioEncodingBitRate(BIT_RATE)
            r.setOutputFile(path)
            r.setOnErrorListener { _, _, _ -> failed = true }
            r.prepare()
            r.start()
        } catch (e: IOException) {
            r.release()
            return AudioFailure.Io(e.message ?: "cannot prepare the recorder")
        } catch (e: IllegalStateException) {
            // The microphone is held by another app or a call.
            r.release()
            return AudioFailure.Busy
        } catch (e: SecurityException) {
            r.release()
            return AudioFailure.Platform(e.message ?: "RECORD_AUDIO not granted")
        }
        recorder = r
        return null
    }

    override fun level(): Float {
        val r = recorder ?: return 0f
        return try {
            (r.maxAmplitude / MAX_AMPLITUDE).coerceIn(0f, 1f)
        } catch (e: IllegalStateException) {
            0f
        }
    }

    override suspend fun stop(): Boolean {
        val r = recorder ?: return false
        recorder = null
        return try {
            r.stop()
            !failed
        } catch (e: IllegalStateException) {
            false
        } catch (e: RuntimeException) {
            // MediaRecorder.stop() throws when no valid audio was received.
            false
        } finally {
            r.release()
        }
    }

    override suspend fun abort() {
        val r = recorder ?: return
        recorder = null
        try {
            r.stop()
        } catch (e: RuntimeException) {
            // Nothing recorded or already stopped; the file is deleted by the caller.
        } finally {
            r.release()
        }
    }

    internal companion object {
        const val SAMPLE_RATE: Int = 44_100
        const val BIT_RATE: Int = 96_000
        const val MAX_AMPLITUDE: Float = 32_767f
    }
}

/** `MediaPlayer` on a local file, speech attributes; speed through `PlaybackParams` (API 23+). */
internal class MediaPlayerEngines : PlayerEngineFactory {
    override val speedSupported: Boolean get() = true

    override suspend fun open(handle: AudioHandle, events: PlayerEngineEvents): PlayerEngineOpen {
        val path = handle.id
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(SPEECH)
            player.setDataSource(path)
            player.prepare()
        } catch (e: IOException) {
            player.release()
            return PlayerEngineOpen.Failed(AudioFailure.Unsupported(e.message ?: "MediaPlayer cannot open $path"))
        } catch (e: IllegalStateException) {
            player.release()
            return PlayerEngineOpen.Failed(AudioFailure.Platform(e.message ?: "MediaPlayer state"))
        } catch (e: IllegalArgumentException) {
            player.release()
            return PlayerEngineOpen.Failed(AudioFailure.Io(e.message ?: "bad path $path"))
        }
        player.setOnCompletionListener { events.completed() }
        player.setOnErrorListener { _, what, extra ->
            events.failed(AudioFailure.Platform("MediaPlayer error $what/$extra"))
            true
        }
        return PlayerEngineOpen.Opened(MediaPlayerEngine(player))
    }
}

private class MediaPlayerEngine(private val player: MediaPlayer) : PlayerEngine {
    private var speed = 1f
    private var appliedSpeed = 1f

    override val duration: Duration? = player.duration.takeIf { it > 0 }?.milliseconds

    override val position: Duration
        get() = try {
            player.currentPosition.milliseconds
        } catch (e: IllegalStateException) {
            Duration.ZERO
        }

    override fun play() {
        guarded { player.start() }
        try {
            applySpeed()
        } catch (e: IllegalArgumentException) {
            // The device refuses this rate: it plays at the rate it had.
        } catch (e: IllegalStateException) {
            // Reported through the error listener.
        }
    }

    override fun pause() {
        guarded { if (player.isPlaying) player.pause() }
    }

    override fun seekTo(position: Duration) {
        guarded { player.seekTo(position.inWholeMilliseconds.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()) }
    }

    /**
     * Applied while playing; while paused it waits for [play] (setting it on a paused player would start
     * it). False when the device refuses the rate.
     */
    override fun setSpeed(factor: Float): Boolean {
        speed = factor
        return try {
            if (player.isPlaying) applySpeed()
            true
        } catch (e: IllegalStateException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /** Only the speed is set; the other parameters keep their current values. */
    private fun applySpeed() {
        if (speed == appliedSpeed) return
        player.playbackParams = PlaybackParams().setSpeed(speed)
        appliedSpeed = speed
    }

    override fun release() {
        player.setOnCompletionListener(null)
        player.setOnErrorListener(null)
        player.release()
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalStateException) {
            // A released or errored player: the error listener has reported it.
        }
    }
}
