package stapel.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Duration

/**
 * Creates players. Every player created by one [AudioPlayers] (and the recorder built next to it)
 * shares one coordinator: only one of them sounds at a time — starting one pauses the other, and a
 * recording pauses them all.
 *
 * The default, [None], is what an app without the platform module gets: [available] is false.
 */
public interface AudioPlayers {
    /** Whether this app can play audio at all; false for [None]. */
    public val available: Boolean

    /** Whether [AudioPlayer.setSpeed] changes the rate on this platform (false on the desktop JVM). */
    public val speedSupported: Boolean

    /** A new idle player (a voice-message bubble holds one); close it when the bubble goes away. */
    public fun create(): AudioPlayer

    /** Holder of [None]. */
    public companion object {
        /** No playback: [available] false; a created player fails every [AudioPlayer.play]. */
        public val None: AudioPlayers = NoPlayers
    }
}

/**
 * One playable source at a time. Calls are safe from any thread and take effect in order on the
 * player's own context; [state] reports the result.
 */
public interface AudioPlayer : AutoCloseable {
    /** Idle, loading, playing, paused, ended or failed. */
    public val state: StateFlow<PlaybackState>

    /** The requested speed (kept across sources). */
    public val speed: StateFlow<PlaybackSpeed>

    /**
     * Plays [source]: the same source resumes where it was paused (or restarts once ended); another
     * source replaces the current one. While a recording runs the player stays paused.
     */
    public fun play(source: AudioSource)

    /** Pauses at the current position; nothing when not playing. */
    public fun pause()

    /** Moves to [position] (clamped to the duration), playing or paused; an ended player becomes paused there. */
    public fun seekTo(position: Duration)

    /** Sets the speed, applied now when playing and kept for later sources. */
    public fun setSpeed(speed: PlaybackSpeed)

    /** Stops, releases the platform player and returns to [PlaybackState.Idle]. */
    public fun stop()

    /** [stop] and end the player; it ignores later calls. */
    override fun close()
}

/** What a player is doing. */
public sealed interface PlaybackState {
    /** Nothing loaded. */
    public data object Idle : PlaybackState

    /** Downloading or opening [source]. */
    public data class Loading(
        /** The source. */
        val source: AudioSource,
    ) : PlaybackState

    /** Sounding at [position] of [duration] (duration zero when the platform does not know it). */
    public data class Playing(
        /** The source. */
        val source: AudioSource,
        /** The position. */
        val position: Duration,
        /** The duration. */
        val duration: Duration,
    ) : PlaybackState

    /** Paused at [position] (by the user, another player, a recording or an [Interruption]). */
    public data class Paused(
        /** The source. */
        val source: AudioSource,
        /** The position. */
        val position: Duration,
        /** The duration. */
        val duration: Duration,
    ) : PlaybackState

    /** Played to the end; [AudioPlayer.play] with the same source starts over. */
    public data class Ended(
        /** The source. */
        val source: AudioSource,
        /** The duration. */
        val duration: Duration,
    ) : PlaybackState

    /** Could not load or play [source]. */
    public data class Failed(
        /** The source. */
        val source: AudioSource,
        /** Why. */
        val failure: AudioFailure,
    ) : PlaybackState
}

private object NoPlayers : AudioPlayers {
    override val available: Boolean get() = false
    override val speedSupported: Boolean get() = false

    override fun create(): AudioPlayer = NoPlayer()
}

private class NoPlayer : AudioPlayer {
    private val mutableState = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    override val state: StateFlow<PlaybackState> = mutableState.asStateFlow()
    override val speed: StateFlow<PlaybackSpeed> = MutableStateFlow(PlaybackSpeed.Normal).asStateFlow()

    override fun play(source: AudioSource) {
        mutableState.value = PlaybackState.Failed(source, AudioFailure.Unsupported("no audio player in this app"))
    }

    override fun pause() = Unit

    override fun seekTo(position: Duration) = Unit

    override fun setSpeed(speed: PlaybackSpeed) = Unit

    override fun stop() {
        mutableState.value = PlaybackState.Idle
    }

    override fun close() = stop()
}
