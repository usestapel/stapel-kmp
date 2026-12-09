package stapel.audio

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import stapel.result.TransportFailure
import stapel.wire.FilePart
import kotlin.time.Duration

/**
 * Whether the app may use the microphone, as data the UI renders; never a dialog of its own.
 */
public enum class MicPermission {
    /** Recording may start. */
    Granted,

    /** Not granted yet, and [AudioRecorder.requestPermission] will show the system prompt. */
    CanAsk,

    /**
     * Refused in a way the app cannot ask again (Android "don't ask again", any iOS refusal or a
     * restriction): the app should offer to open the system settings.
     */
    DeniedPermanently,

    /** This app has no recorder ([AudioRecorder.None]) or the platform has no microphone API. */
    Unsupported,
}

/**
 * The container and codec of a recorded file.
 *
 * @property mimeType the media type to upload it with.
 * @property extension the file extension, without the dot.
 */
public enum class AudioFileFormat(public val mimeType: String, public val extension: String) {
    /** AAC in an MPEG-4 container (`.m4a`): Android and iOS recordings. */
    M4aAac("audio/mp4", "m4a"),

    /** 16-bit PCM in a RIFF WAVE container (`.wav`): desktop recordings, about 8× larger than AAC. */
    Wav("audio/wav", "wav"),

    /**
     * Opus in a WebM container (`.webm`): what Chromium's and Firefox's `MediaRecorder` produce when they
     * cannot write AAC. iOS's `AVAudioPlayer` does not play it (see stapel-audio-platform's format matrix).
     */
    WebmOpus("audio/webm", "webm"),

    /** Opus in an Ogg container (`.ogg`): Firefox's `MediaRecorder` alternative; iOS does not play it either. */
    OggOpus("audio/ogg", "ogg"),
}

/**
 * A finished recording in an [AudioStorage]. The caller owns it: upload it with [asFilePart], keep it as a
 * draft (persist [handle]'s id), or [delete] it.
 *
 * @property handle where the bytes are, in [storage].
 * @property format container and codec of the bytes.
 * @property duration how long the recording ran (from the injected clock, start to stop).
 * @property sizeBytes the stored size.
 * @property levels the sampled amplitude trace, each value 0..1, at most [RecorderConfig.levelCapacity]
 *   values covering the whole recording (see [levelInterval]).
 * @property levelInterval the time each value of [levels] covers: the sample interval, doubled each
 *   time a long recording made the trace halve its resolution.
 * @property storage the storage that holds [handle].
 */
public class RecordedAudio(
    public val handle: AudioHandle,
    public val format: AudioFileFormat,
    public val duration: Duration,
    public val sizeBytes: Long,
    public val levels: List<Float>,
    public val levelInterval: Duration,
    public val storage: AudioStorage,
) {
    /** The file name (the handle's last segment), which the upload reports to the server. */
    public val fileName: String get() = handle.name

    /**
     * The recording as an upload part (`stapel.wire.MediaUploader` takes it), or null when it is gone.
     * Streamed from a file where the storage can; each call of the part's `open` reads afresh.
     */
    public suspend fun asFilePart(): FilePart? {
        val open = storage.opener(handle) ?: return null
        return FilePart(fileName = fileName, contentType = format.mimeType, size = sizeBytes, open = open)
    }

    /** [levels] in [buckets] bars normalised to the loudest ([waveformOf]). */
    public fun waveform(buckets: Int): List<Float> = waveformOf(levels, buckets)

    /** Deletes the bytes; true when they are gone afterwards. */
    public suspend fun delete(): Boolean = storage.delete(handle)

    /** Debug form. */
    override fun toString(): String = "RecordedAudio($fileName, $format, $duration, $sizeBytes bytes, ${levels.size} levels)"
}

/** Why recording or playback did not happen. */
public sealed interface AudioFailure {
    /** There is no audio input device (desktop without a microphone, a simulator without input). */
    public data object NoInput : AudioFailure

    /** There is no audio output line (a desktop without a mixer). */
    public data object NoOutput : AudioFailure

    /** The platform refused the audio session or focus right now (a phone call is in progress). */
    public data object Busy : AudioFailure

    /** The format or feature is not available on this platform (an `.m4a` file on the desktop JVM). */
    public data class Unsupported(
        /** What is unsupported. */
        val detail: String,
    ) : AudioFailure

    /** The server answered a download with a non-success [status] (401 after one refresh, 403, 404, …). */
    public data class Http(
        /** The HTTP status. */
        val status: Int,
    ) : AudioFailure

    /** No HTTP response for a download. */
    public data class Network(
        /** What went wrong on the wire. */
        val error: TransportFailure.NoResponse,
    ) : AudioFailure

    /** A download is larger than the fetcher accepts. */
    public data class TooLarge(
        /** The limit in bytes. */
        val limitBytes: Long,
    ) : AudioFailure

    /** Reading or writing a local file failed (a missing file, a full disk). */
    public data class Io(
        /** What failed. */
        val detail: String,
    ) : AudioFailure

    /** The platform media framework reported an error. */
    public data class Platform(
        /** The platform's message. */
        val detail: String,
    ) : AudioFailure
}

/** What took the audio away from a running recording or a sounding player. */
public enum class Interruption {
    /**
     * Another audio user took over: a phone or VoIP call, another app's playback or recording, Siri
     * (Android audio-focus loss, iOS `AVAudioSessionInterruptionNotification` began).
     */
    FocusLost,

    /** The output device went away (headphones unplugged, Bluetooth disconnected); playback only. */
    OutputRemoved,

    /** The app left the foreground (`stapel.runtime.AppLifecycle` reported background). */
    Background,
}

/** Playback speed steps a voice-message bubble offers. */
public enum class PlaybackSpeed(
    /** The rate factor. */
    public val factor: Float,
) {
    /** 1×. */
    Normal(1f),

    /** 1.5×. */
    OneAndHalf(1.5f),

    /** 2×. */
    Twice(2f),
    ;

    /** The next step in the 1× → 1.5× → 2× → 1× cycle a speed button walks. */
    public fun next(): PlaybackSpeed = entries[(ordinal + 1) % entries.size]
}

/** What a player plays. */
public sealed interface AudioSource {
    /** A remote file, downloaded first (with the session's bearer token when its host is the app's own). */
    public data class Url(
        /** The absolute URL. */
        val url: String,
    ) : AudioSource

    /** A stored item (a recording before or after upload) of the players' [AudioStorage]. */
    public data class Stored(
        /** Where it is. */
        val handle: AudioHandle,
    ) : AudioSource
}

/** Deletes [path] when it exists; true when it is gone afterwards. */
internal fun deleteQuietly(path: String): Boolean = try {
    SystemFileSystem.delete(Path(path), mustExist = false)
    true
} catch (e: kotlinx.io.IOException) {
    false
}

/** The size of the file at [path], or -1 when it does not exist or is not a regular file. */
internal fun fileSize(path: String): Long {
    val metadata = SystemFileSystem.metadataOrNull(Path(path)) ?: return -1
    return if (metadata.isRegularFile) metadata.size else -1
}
