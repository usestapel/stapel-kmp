package stapel.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import stapel.audio.engine.AudioFetcher
import stapel.audio.engine.AudioPurpose
import stapel.audio.engine.FetchResult
import stapel.audio.engine.PlayerEngine
import stapel.audio.engine.PlayerEngineEvents
import stapel.audio.engine.PlayerEngineFactory
import stapel.audio.engine.PlayerEngineOpen
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * [AudioPlayers] over a platform [PlayerEngineFactory]: URLs go through [fetcher] to a stored item,
 * every player shares [coordinator] (one sounds at a time; at most one platform player is open — the
 * one that played last), positions tick every [tick] while playing, and the platform player is
 * released when a player ends, fails, stops, is closed or another player takes over.
 *
 * @param ioContext where items are opened: `StapelDispatchers.io`.
 * @param storage holds [AudioSource.Stored] items (the recorder's storage).
 */
public class EngineAudioPlayers(
    private val factory: PlayerEngineFactory,
    private val fetcher: AudioFetcher,
    private val coordinator: AudioCoordinator,
    private val ioContext: CoroutineContext,
    private val storage: AudioStorage,
    private val tick: Duration = 100.milliseconds,
) : AudioPlayers {
    override val available: Boolean get() = true
    override val speedSupported: Boolean get() = factory.speedSupported

    override fun create(): AudioPlayer = EnginePlayer()

    private inner class EnginePlayer : AudioPlayer, AudioCoordinator.Participant {
        private val scope = CoroutineScope(SupervisorJob() + coordinator.context)
        private val mutableState = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        override val state: StateFlow<PlaybackState> = mutableState.asStateFlow()
        private val mutableSpeed = MutableStateFlow(PlaybackSpeed.Normal)
        override val speed: StateFlow<PlaybackSpeed> = mutableSpeed.asStateFlow()

        private var source: AudioSource? = null
        private var path: AudioHandle? = null
        private var engine: PlayerEngine? = null
        private var generation = 0
        private var duration: Duration = Duration.ZERO
        private var resumeAt: Duration = Duration.ZERO
        private var loading: Job? = null
        private var ticker: Job? = null
        private var closed = false

        override fun play(source: AudioSource) {
            act {
                val current = state.value
                if (source == this.source) {
                    when (current) {
                        is PlaybackState.Playing, is PlaybackState.Loading -> return@act
                        is PlaybackState.Ended -> resumeAt = Duration.ZERO
                        else -> Unit
                    }
                    if (path != null) {
                        sound()
                        return@act
                    }
                }
                reset()
                this.source = source
                mutableState.value = PlaybackState.Loading(source)
                val myGeneration = generation
                loading = scope.launch {
                    val resolved = resolve(source)
                    if (generation != myGeneration) return@launch
                    when (resolved) {
                        is FetchResult.Fetched -> {
                            path = resolved.handle
                            sound()
                        }
                        is FetchResult.Failed -> mutableState.value = PlaybackState.Failed(source, resolved.failure)
                    }
                }
            }
        }

        override fun pause() {
            act { pauseHere() }
        }

        override fun seekTo(position: Duration) {
            act {
                val src = source ?: return@act
                val target = if (duration.isPositive()) position.coerceIn(Duration.ZERO, duration) else position.coerceAtLeast(Duration.ZERO)
                resumeAt = target
                engine?.seekTo(target)
                mutableState.value = when (val current = state.value) {
                    is PlaybackState.Playing -> current.copy(position = target)
                    is PlaybackState.Paused -> current.copy(position = target)
                    is PlaybackState.Ended -> PlaybackState.Paused(src, target, duration)
                    else -> current
                }
            }
        }

        override fun setSpeed(speed: PlaybackSpeed) {
            act {
                mutableSpeed.value = speed
                if (state.value is PlaybackState.Playing) engine?.setSpeed(speed.factor)
            }
        }

        override fun stop() {
            act {
                reset()
                mutableState.value = PlaybackState.Idle
            }
        }

        override fun close() {
            act {
                reset()
                coordinator.forget(this)
                mutableState.value = PlaybackState.Idle
                closed = true
            }.invokeOnCompletion { scope.cancel() }
        }

        override fun interrupted(interruption: Interruption) = pauseHere()

        override fun yielded() {
            when (state.value) {
                is PlaybackState.Loading -> {
                    reset()
                    mutableState.value = PlaybackState.Idle
                }
                else -> {
                    if (state.value is PlaybackState.Playing) pauseHere()
                    releaseEngine()
                }
            }
        }

        /** Runs [block] on the player's context, in call order; nothing after [close]. */
        private fun act(block: suspend () -> Unit): Job = scope.launch {
            if (!closed) block()
        }

        private suspend fun resolve(source: AudioSource): FetchResult = when (source) {
            is AudioSource.Stored ->
                withContext(ioContext) { if (storage.length(source.handle) > 0) storage.located(source.handle) else null }
                    ?.let { FetchResult.Fetched(it) }
                    ?: FetchResult.Failed(AudioFailure.Io("nothing stored at ${source.handle.id}"))
            is AudioSource.Url -> try {
                fetcher.fetch(source.url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FetchResult.Failed(AudioFailure.Io(e.message ?: e.toString()))
            }
        }

        /** Takes the session, opens the engine when needed, and plays from [resumeAt]. */
        private suspend fun sound() {
            val src = source ?: return
            when (coordinator.claim(this, AudioPurpose.Playback)) {
                AudioCoordinator.Claim.Granted -> Unit
                AudioCoordinator.Claim.Recording -> {
                    mutableState.value = PlaybackState.Paused(src, resumeAt, duration)
                    return
                }
                AudioCoordinator.Claim.Refused -> {
                    mutableState.value = PlaybackState.Failed(src, AudioFailure.Busy)
                    return
                }
            }
            val opened = engine ?: open(src) ?: return
            opened.setSpeed(speed.value.factor)
            if (resumeAt.isPositive()) opened.seekTo(resumeAt)
            opened.play()
            mutableState.value = PlaybackState.Playing(src, resumeAt, duration)
            ticker?.cancel()
            ticker = scope.launch {
                while (isActive) {
                    delay(tick)
                    val e = engine ?: break
                    if (state.value !is PlaybackState.Playing) break
                    val position = if (duration.isPositive()) e.position.coerceAtMost(duration) else e.position
                    mutableState.value = PlaybackState.Playing(src, position, duration)
                }
            }
        }

        private suspend fun open(src: AudioSource): PlayerEngine? {
            val file = path ?: return null
            val myGeneration = ++generation
            val events = object : PlayerEngineEvents {
                override fun completed() {
                    scope.launch { if (generation == myGeneration) ended(src) }
                }

                override fun failed(failure: AudioFailure) {
                    scope.launch { if (generation == myGeneration) fail(src, failure) }
                }
            }
            val result = withContext(ioContext + NonCancellable) { factory.open(file, events) }
            if (generation != myGeneration) {
                if (result is PlayerEngineOpen.Opened) withContext(ioContext + NonCancellable) { result.engine.release() }
                return null
            }
            return when (result) {
                is PlayerEngineOpen.Opened -> {
                    engine = result.engine
                    result.engine.duration?.let { duration = it }
                    result.engine
                }
                is PlayerEngineOpen.Failed -> {
                    fail(src, result.failure)
                    null
                }
            }
        }

        private fun pauseHere() {
            val src = source ?: return
            when (state.value) {
                is PlaybackState.Playing -> {
                    ticker?.cancel()
                    val e = engine
                    e?.pause()
                    if (e != null) resumeAt = e.position
                    mutableState.value = PlaybackState.Paused(src, resumeAt, duration)
                }
                is PlaybackState.Loading -> {
                    reset()
                    mutableState.value = PlaybackState.Idle
                }
                else -> Unit
            }
            coordinator.release(this)
        }

        private fun ended(src: AudioSource) {
            ticker?.cancel()
            releaseEngine()
            resumeAt = Duration.ZERO
            coordinator.release(this)
            mutableState.value = PlaybackState.Ended(src, duration)
        }

        private fun fail(src: AudioSource, failure: AudioFailure) {
            ticker?.cancel()
            releaseEngine()
            coordinator.release(this)
            mutableState.value = PlaybackState.Failed(src, failure)
        }

        private fun releaseEngine() {
            generation++
            val e = engine ?: return
            engine = null
            e.release()
        }

        /** Back to nothing loaded: cancels loading, releases the engine and the session. */
        private fun reset() {
            loading?.cancel()
            loading = null
            ticker?.cancel()
            releaseEngine()
            coordinator.release(this)
            source = null
            path = null
            duration = Duration.ZERO
            resumeAt = Duration.ZERO
        }
    }
}
