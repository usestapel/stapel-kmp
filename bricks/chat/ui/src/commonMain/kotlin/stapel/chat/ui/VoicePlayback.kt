package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import stapel.audio.AudioPlayer
import stapel.audio.AudioPlayers
import stapel.audio.AudioSource
import stapel.audio.PlaybackSpeed
import stapel.audio.PlaybackState
import kotlin.time.Duration

/**
 * The voice messages of one thread screen, by voice id: each keeps its player and position while its
 * bubble is scrolled away and back, and they all close with the screen. The players come from one
 * [AudioPlayers], whose coordinator lets one sound at a time (starting one pauses the other).
 */
@Stable
internal class VoicePlayback(private val players: AudioPlayers, private val scope: CoroutineScope) {
    private val tracks = mutableMapOf<String, VoiceTrack>()

    /** Whether playback speed can be changed on this platform. */
    val speedSupported: Boolean get() = players.speedSupported

    /** The track of voice [id] (created on first use, kept until the screen goes). */
    fun track(id: String): VoiceTrack = tracks.getOrPut(id) { VoiceTrack(players, scope) }

    /** Closes every player. */
    fun close() {
        tracks.values.forEach { it.close() }
        tracks.clear()
    }
}

/**
 * One voice message's playback: the bubble's player (created with the track, as the audio seam asks: a
 * bubble holds one; the platform player itself opens only on play) and [state] mirroring it. A seek
 * before the duration is known is remembered and applied when playback starts.
 */
@Stable
internal class VoiceTrack(private val players: AudioPlayers, private val scope: CoroutineScope) {
    private val player: AudioPlayer = players.create()

    /** The player's state. */
    var state: PlaybackState by mutableStateOf(player.state.value)
        private set

    /** The requested speed. */
    var speed: PlaybackSpeed by mutableStateOf(player.speed.value)
        private set

    /** Where a seek asked to be before playback knew the duration, as a fraction 0..1; null = none. */
    var pendingFraction: Float? by mutableStateOf(null)
        private set

    /** The fraction the finger is dragging over the waveform, shown until it lifts; null = not scrubbing. */
    var scrubFraction: Float? by mutableStateOf(null)
        private set

    private val watchers: List<Job> = listOf(
        scope.launch {
            player.state.collect { s ->
                state = s
                val fraction = pendingFraction
                if (fraction != null && s is PlaybackState.Playing && s.duration.isPositive()) {
                    pendingFraction = null
                    player.seekTo(s.duration * fraction.toDouble())
                }
            }
        },
        scope.launch { player.speed.collect { speed = it } },
    )

    /** Play from [source] (resuming, restarting once ended, or retrying a failure), or pause when playing. */
    fun toggle(source: AudioSource) {
        val p = player
        if (state is PlaybackState.Playing || state is PlaybackState.Loading) p.pause() else p.play(source)
    }

    /** The finger is over the waveform at [fraction] (display only). */
    fun scrub(fraction: Float) {
        scrubFraction = fraction.coerceIn(0f, 1f)
    }

    /** The finger lifted: seek to where it was; false when nothing was being scrubbed. */
    fun commitScrub(): Boolean {
        val fraction = scrubFraction ?: return false
        scrubFraction = null
        seek(fraction)
        return true
    }

    /** Moves to [fraction] of the message: now when the duration is known, else when playback starts. */
    fun seek(fraction: Float) {
        val f = fraction.coerceIn(0f, 1f)
        val duration = when (val s = state) {
            is PlaybackState.Playing -> s.duration
            is PlaybackState.Paused -> s.duration
            is PlaybackState.Ended -> s.duration
            else -> Duration.ZERO
        }
        if (duration.isPositive()) {
            pendingFraction = null
            player.seekTo(duration * f.toDouble())
        } else {
            pendingFraction = f
        }
    }

    /** The next speed step (1× → 1.5× → 2× → 1×). */
    fun nextSpeed() {
        player.setSpeed(speed.next())
    }

    /** Releases the player. */
    fun close() {
        watchers.forEach { it.cancel() }
        player.close()
    }
}

/** The thread's voice playback (null outside a thread screen: bubbles then draw without playing). */
internal val LocalVoicePlayback: ProvidableCompositionLocal<VoicePlayback?> = staticCompositionLocalOf { null }

/** A [VoicePlayback] over [players] for the composition's lifetime. */
@Composable
internal fun rememberVoicePlayback(players: AudioPlayers): VoicePlayback {
    val scope = rememberCoroutineScope()
    val playback = remember(players, scope) { VoicePlayback(players, scope) }
    DisposableEffect(playback) { onDispose { playback.close() } }
    return playback
}
