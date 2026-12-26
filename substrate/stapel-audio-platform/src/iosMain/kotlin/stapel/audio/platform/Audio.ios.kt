package stapel.audio.platform

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import platform.AVFAudio.AVAudioPlayer
import platform.AVFAudio.AVAudioPlayerDelegateProtocol
import platform.AVFAudio.AVAudioRecorder
import platform.AVFAudio.AVAudioRecorderDelegateProtocol
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionModeDefault
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.AVEncoderBitRateKey
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.AVFAudio.setActive
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.darwin.NSObject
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
import stapel.runtime.sdkDeviceOnlyDirectory
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/** The platform's audio storages: files in [audioDirectories]. */
public actual fun audioStorages(platform: PlatformContext): AudioStorages = audioDirectories(platform).let {
    AudioStorages(AudioStorage.files(it.recordings), AudioStorage.files(it.downloads))
}

@OptIn(InternalStapelApi::class)
internal fun audioDirectories(platform: PlatformContext): AudioDirectories = AudioDirectories(
    recordings = sdkDeviceOnlyDirectory("stapel-audio"),
    downloads = "${cachesDirectory()}/stapel-audio",
)

private fun cachesDirectory(): String {
    val url = NSFileManager.defaultManager.URLsForDirectory(NSCachesDirectory, NSUserDomainMask).firstOrNull() as? NSURL
    return url?.path ?: NSTemporaryDirectory().removeSuffix("/")
}

internal actual fun platformAudioFocus(platform: PlatformContext): AudioFocus = IosAudioFocus()

internal actual fun platformRecorderEngine(platform: PlatformContext): RecorderEngine = AvRecorderEngine()

internal actual fun platformPlayerEngines(platform: PlatformContext): PlayerEngineFactory = AvPlayerEngines()

/**
 * `AVAudioSession`: category `Playback` to play (sounds with the ring/silent switch on silent, as a
 * deliberate tap expects), `PlayAndRecord` to record; mode default, no options (routing is the
 * system's). Deactivated with `NotifyOthersOnDeactivation` when released, so other apps' audio resumes.
 * An interruption that begins (a call, Siri, another app's session) and, during playback, the old
 * output device going away (headphones unplugged) are losses.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosAudioFocus : AudioFocus {
    override fun acquire(purpose: AudioPurpose, onLost: (Interruption) -> Unit): AudioFocusLease? {
        val session = AVAudioSession.sharedInstance()
        val category = when (purpose) {
            AudioPurpose.Playback -> AVAudioSessionCategoryPlayback
            AudioPurpose.Recording -> AVAudioSessionCategoryPlayAndRecord
        }
        val activated = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            session.setCategory(category, AVAudioSessionModeDefault, 0uL, error.ptr) && session.setActive(true, error.ptr)
        }
        if (!activated) return null
        val center = NSNotificationCenter.defaultCenter
        val interruption = center.addObserverForName(AVAudioSessionInterruptionNotification, session, null) { note: NSNotification? ->
            if (note.unsignedValue(AVAudioSessionInterruptionTypeKey) == AVAudioSessionInterruptionTypeBegan) onLost(Interruption.FocusLost)
        }
        val route = if (purpose == AudioPurpose.Playback) {
            center.addObserverForName(AVAudioSessionRouteChangeNotification, session, null) { note: NSNotification? ->
                if (note.unsignedValue(AVAudioSessionRouteChangeReasonKey) == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) {
                    onLost(Interruption.OutputRemoved)
                }
            }
        } else {
            null
        }
        return AudioFocusLease {
            center.removeObserver(interruption)
            route?.let(center::removeObserver)
            session.setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, null)
        }
    }
}

private fun NSNotification?.unsignedValue(key: String?): ULong? = when (val value = this?.userInfo?.get(key)) {
    is NSNumber -> value.unsignedLongLongValue
    is Number -> value.toLong().toULong()
    else -> null
}

/**
 * A failable Objective-C initialiser called through its Kotlin constructor: a nil result surfaces as an
 * exception, which becomes null here (the NSError out-parameter carries the reason).
 */
private inline fun <T> initOrNull(create: () -> T): T? = try {
    create()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

/** `AVAudioRecorder`: AAC in MPEG-4, 44.1 kHz mono, 96 kbps; the level is `10^(averagePower/20)`. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class AvRecorderEngine : RecorderEngine {
    override val format: AudioFileFormat get() = AudioFileFormat.M4aAac

    private var recorder: AVAudioRecorder? = null
    private var delegate: RecorderDelegate? = null

    override suspend fun start(target: AudioHandle): AudioFailure? {
        val path = target.id
        val settings: Map<Any?, Any?> = mapOf(
            AVFormatIDKey to kAudioFormatMPEG4AAC,
            AVSampleRateKey to SAMPLE_RATE,
            AVNumberOfChannelsKey to 1,
            AVEncoderBitRateKey to BIT_RATE,
        )
        val (created, message) = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            val r = initOrNull { AVAudioRecorder(NSURL.fileURLWithPath(path), settings, error.ptr) }
            r to error.value?.localizedDescription
        }
        val r = created ?: return AudioFailure.Platform(message ?: "AVAudioRecorder could not be created")
        val d = RecorderDelegate()
        r.delegate = d
        r.meteringEnabled = true
        if (!r.prepareToRecord() || !r.record()) {
            r.delegate = null
            return AudioFailure.NoInput
        }
        recorder = r
        delegate = d
        return null
    }

    override fun level(): Float {
        val r = recorder ?: return 0f
        r.updateMeters()
        val decibels = r.averagePowerForChannel(0u)
        return 10.0.pow(decibels / 20.0).toFloat().coerceIn(0f, 1f)
    }

    override suspend fun stop(): Boolean {
        val r = recorder ?: return false
        recorder = null
        r.stop()
        r.delegate = null
        val ok = delegate?.failed != true
        delegate = null
        return ok
    }

    override suspend fun abort() {
        val r = recorder ?: return
        recorder = null
        r.stop()
        r.deleteRecording()
        r.delegate = null
        delegate = null
    }

    internal companion object {
        const val SAMPLE_RATE: Double = 44_100.0
        const val BIT_RATE: Int = 96_000
    }
}

private class RecorderDelegate : NSObject(), AVAudioRecorderDelegateProtocol {
    var failed: Boolean = false

    override fun audioRecorderEncodeErrorDidOccur(recorder: AVAudioRecorder, error: NSError?) {
        failed = true
    }
}

/** `AVAudioPlayer` on a local file (decodes AAC/m4a, WAV, MP3, …), rate enabled for 1.5× / 2×. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class AvPlayerEngines : PlayerEngineFactory {
    override val speedSupported: Boolean get() = true

    override suspend fun open(handle: AudioHandle, events: PlayerEngineEvents): PlayerEngineOpen {
        val path = handle.id
        val (created, message) = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            val p = initOrNull { AVAudioPlayer(NSURL.fileURLWithPath(path), error.ptr) }
            p to error.value?.localizedDescription
        }
        val player = created ?: return PlayerEngineOpen.Failed(AudioFailure.Unsupported(message ?: "AVAudioPlayer cannot open $path"))
        val delegate = PlayerDelegate(events)
        player.delegate = delegate
        player.enableRate = true
        // Preloads the buffers; when it cannot (no output yet), play() prepares again and reports.
        player.prepareToPlay()
        return PlayerEngineOpen.Opened(AvPlayerEngine(player, delegate, events))
    }
}

/** Holds [delegate] strongly: `AVAudioPlayer.delegate` is weak. */
@OptIn(ExperimentalForeignApi::class)
private class AvPlayerEngine(
    private val player: AVAudioPlayer,
    private var delegate: PlayerDelegate?,
    private val events: PlayerEngineEvents,
) : PlayerEngine {
    override val duration: Duration? = player.duration.takeIf { it > 0.0 }?.seconds
    override val position: Duration get() = player.currentTime.seconds

    override fun play() {
        if (!player.play()) events.failed(AudioFailure.Platform("AVAudioPlayer could not start (no audio output?)"))
    }

    override fun pause() {
        player.pause()
    }

    override fun seekTo(position: Duration) {
        player.currentTime = position.toDouble(DurationUnit.SECONDS)
    }

    override fun setSpeed(factor: Float): Boolean {
        player.rate = factor
        return true
    }

    override fun release() {
        player.stop()
        player.delegate = null
        delegate = null
    }
}

@OptIn(BetaInteropApi::class)
private class PlayerDelegate(private val events: PlayerEngineEvents) : NSObject(), AVAudioPlayerDelegateProtocol {
    override fun audioPlayerDidFinishPlaying(player: AVAudioPlayer, successfully: Boolean) {
        if (successfully) events.completed() else events.failed(AudioFailure.Platform("AVAudioPlayer stopped before the end"))
    }

    override fun audioPlayerDecodeErrorDidOccur(player: AVAudioPlayer, error: NSError?) {
        events.failed(AudioFailure.Platform(error?.localizedDescription ?: "AVAudioPlayer decode error"))
    }
}
