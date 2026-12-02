package stapel.audio.engine

import stapel.audio.AudioFailure
import stapel.audio.AudioFileFormat
import stapel.audio.Interruption
import stapel.audio.MicPermission
import kotlin.time.Duration

/**
 * The platform's microphone encoder, driven by [stapel.audio.EngineAudioRecorder]. One recording at a
 * time. [start], [stop] and [abort] block and are called on the I/O context; [level] is called on the
 * recorder's context every sample interval. Implementations never throw.
 */
public interface RecorderEngine {
    /** The format [start] writes. */
    public val format: AudioFileFormat

    /** Opens the microphone and starts writing [path] (its directory exists). Null on success. */
    public fun start(path: String): AudioFailure?

    /** The peak amplitude since the previous call (or since [start]), 0..1. */
    public fun level(): Float

    /** Stops and finalises the file; false when the file is not usable. Releases the microphone. */
    public fun stop(): Boolean

    /** Stops without finalising (the caller deletes the file). Releases the microphone. */
    public fun abort()
}

/** The platform's microphone permission, as data. */
public interface MicrophoneAccess {
    /** The permission now, without prompting. */
    public suspend fun status(): MicPermission

    /** Prompts when the platform can ([MicPermission.CanAsk] and a screen to prompt on); answers the result. */
    public suspend fun request(): MicPermission
}

/**
 * Opens local files for playback. [open] blocks and is called on the I/O context; the engine it returns
 * is driven on the player's context.
 */
public interface PlayerEngineFactory {
    /** Whether [PlayerEngine.setSpeed] can change the rate. */
    public val speedSupported: Boolean

    /** Opens [path], prepared and paused at 0. [events] may be called on any thread. */
    public fun open(path: String, events: PlayerEngineEvents): PlayerEngineOpen
}

/** What [PlayerEngineFactory.open] did. */
public sealed interface PlayerEngineOpen {
    /** Ready to play. */
    public class Opened(
        /** The opened engine. */
        public val engine: PlayerEngine,
    ) : PlayerEngineOpen

    /** Not playable here. */
    public class Failed(
        /** Why. */
        public val failure: AudioFailure,
    ) : PlayerEngineOpen
}

/** Callbacks of an opened engine; any thread. */
public interface PlayerEngineEvents {
    /** Played to the end. */
    public fun completed()

    /** Playback failed after opening. */
    public fun failed(failure: AudioFailure)
}

/** One opened file. Implementations never throw. */
public interface PlayerEngine {
    /** The duration, when the platform knows it. */
    public val duration: Duration?

    /** The current position. */
    public val position: Duration

    /** Starts or resumes sounding. */
    public fun play()

    /** Pauses, keeping the position. */
    public fun pause()

    /** Moves to [position]. */
    public fun seekTo(position: Duration)

    /** Sets the rate [factor]; false when the platform cannot. Applies to the current and later play. */
    public fun setSpeed(factor: Float): Boolean

    /** Frees the platform player; the engine is not used afterwards. */
    public fun release()
}

/** What the audio session is taken for. */
public enum class AudioPurpose {
    /** Sounding a player (iOS category `Playback`; Android transient focus, speech). */
    Playback,

    /** Recording (iOS category `PlayAndRecord`; Android exclusive transient focus). */
    Recording,
}

/**
 * The platform's audio session / audio focus. [acquire] and [AudioFocusLease.release] are called on
 * the coordinator's context; the loss callback may come on any thread.
 */
public interface AudioFocus {
    /**
     * Takes the session for [purpose]; null when the platform refuses (a call is in progress).
     * [onLost] reports the session being taken away while the lease is held.
     */
    public fun acquire(purpose: AudioPurpose, onLost: (Interruption) -> Unit): AudioFocusLease?

    /** Holder of [Always]. */
    public companion object {
        /** Always granted, never lost: platforms without a shared audio session (the desktop JVM). */
        public val Always: AudioFocus = object : AudioFocus {
            override fun acquire(purpose: AudioPurpose, onLost: (Interruption) -> Unit): AudioFocusLease = AudioFocusLease { }
        }
    }
}

/** A held audio session; [release] gives it back (iOS deactivates and notifies others, Android abandons focus). */
public fun interface AudioFocusLease {
    /** Gives the session back. */
    public fun release()
}

/** Turns a URL into a local file the player engine can open. */
public fun interface AudioFetcher {
    /** Downloads (or finds cached) [url]. */
    public suspend fun fetch(url: String): FetchResult

    /** Holder of [None]. */
    public companion object {
        /** Refuses every URL: an app without a fetcher plays local files only. */
        public val None: AudioFetcher = AudioFetcher { FetchResult.Failed(AudioFailure.Unsupported("no audio fetcher for URLs")) }
    }
}

/** What [AudioFetcher.fetch] did. */
public sealed interface FetchResult {
    /** The local file. */
    public class Fetched(
        /** Its absolute path. */
        public val path: String,
    ) : FetchResult

    /** Why there is no file. */
    public class Failed(
        /** Why. */
        public val failure: AudioFailure,
    ) : FetchResult
}
