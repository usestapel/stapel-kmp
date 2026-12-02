package stapel.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import stapel.audio.engine.AudioPurpose
import stapel.audio.engine.MicrophoneAccess
import stapel.audio.engine.RecorderEngine
import stapel.runtime.IdGenerator
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * The [AudioRecorder] over a platform [RecorderEngine]: the permission check, the session through the
 * [coordinator], the level sampling every [RecorderConfig.sampleInterval] into a bounded trace, elapsed
 * time from the injected [clock], and the end rules (too short, time limit, interruption, cancel).
 *
 * @param directory where recordings are written (`voice-<id>.<ext>`); created when missing.
 * @param ioContext where the engine's blocking calls and file work run: `StapelDispatchers.io`.
 */
public class EngineAudioRecorder(
    private val engine: RecorderEngine,
    private val microphone: MicrophoneAccess,
    private val coordinator: AudioCoordinator,
    private val directory: String,
    private val clock: Clock,
    private val ids: IdGenerator,
    private val ioContext: CoroutineContext,
    private val config: RecorderConfig = RecorderConfig(),
) : AudioRecorder, AutoCloseable {
    private val context: CoroutineContext = coordinator.context
    private val scope = CoroutineScope(SupervisorJob() + context)
    private var active: Recording? = null

    override val available: Boolean get() = true
    override val format: AudioFileFormat get() = engine.format

    override suspend fun permission(): MicPermission = microphone.status()

    override suspend fun requestPermission(): MicPermission = microphone.request()

    override suspend fun start(): StartOutcome = withContext(context) {
        if (active != null) return@withContext StartOutcome.Busy
        val permission = microphone.status()
        if (permission != MicPermission.Granted) return@withContext StartOutcome.NeedsPermission(permission)
        val path = "$directory/voice-${ids.uuid()}.${engine.format.extension}"
        val recording = Recording(path)
        active = recording
        when (coordinator.claim(recording, AudioPurpose.Recording)) {
            AudioCoordinator.Claim.Granted -> Unit
            AudioCoordinator.Claim.Recording, AudioCoordinator.Claim.Refused -> {
                active = null
                return@withContext StartOutcome.Failed(AudioFailure.Busy)
            }
        }
        val failure = withContext(ioContext + NonCancellable) {
            try {
                SystemFileSystem.createDirectories(Path(directory))
                engine.start(path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AudioFailure.Io(e.message ?: e.toString())
            }
        }
        if (failure != null) {
            withContext(ioContext + NonCancellable) {
                engine.abort()
                deleteQuietly(path)
            }
            coordinator.release(recording)
            active = null
            return@withContext StartOutcome.Failed(failure)
        }
        recording.begin(clock.now())
        StartOutcome.Started(recording)
    }

    /** Cancels a running recording (its file is deleted) and stops the recorder's work. */
    override fun close() {
        scope.launch { active?.cancel() }.invokeOnCompletion { scope.cancel() }
    }

    private inner class Recording(private val path: String) : ActiveRecording, AudioCoordinator.Participant {
        private val mutableState = MutableStateFlow<RecordingState>(RecordingState.Running(Duration.ZERO, 0f, 0))
        override val state: StateFlow<RecordingState> = mutableState.asStateFlow()
        private val trace = LevelTrace(config.levelCapacity, config.sampleInterval)
        private var startedAt: Instant = Instant.DISTANT_PAST
        private var sampler: Job? = null
        private var ending: CompletableDeferred<RecordingOutcome>? = null
        private var begun = false
        private var early: Interruption? = null

        fun begin(now: Instant) {
            startedAt = now
            begun = true
            early?.let { interruption -> scope.launch { finish(EndCause.Interrupted(interruption)) } }
            sampler = scope.launch {
                while (true) {
                    delay(config.sampleInterval)
                    val level = sanitizeLevel(engine.level())
                    trace.add(level)
                    val elapsed = clock.now() - startedAt
                    mutableState.value = RecordingState.Running(elapsed, level, trace.count)
                    val limit = config.maxDuration
                    if (limit != null && elapsed >= limit) {
                        scope.launch { finish(EndCause.MaxDuration) }
                        break
                    }
                }
            }
        }

        override suspend fun stop(): RecordingOutcome = finish(EndCause.Stopped)

        override suspend fun cancel() {
            val outcome = finish(EndCause.Cancelled)
            if (outcome is RecordingOutcome.Recorded) {
                withContext(ioContext + NonCancellable) { deleteQuietly(outcome.audio.path) }
                withContext(context) { mutableState.value = RecordingState.Ended(RecordingOutcome.Discarded, EndCause.Cancelled) }
            }
        }

        override fun interrupted(interruption: Interruption) {
            // Lost while the microphone was still opening: ends right after it opened.
            if (!begun) {
                early = early ?: interruption
                return
            }
            scope.launch { finish(EndCause.Interrupted(interruption)) }
        }

        override fun yielded() = interrupted(Interruption.FocusLost)

        private suspend fun finish(cause: EndCause): RecordingOutcome = withContext(context) {
            ending?.let { return@withContext it.await() }
            val done = CompletableDeferred<RecordingOutcome>()
            ending = done
            sampler?.cancel()
            val duration = clock.now() - startedAt
            val outcome = withContext(ioContext + NonCancellable) { conclude(cause, duration) }
            coordinator.release(this@Recording)
            if (active === this@Recording) active = null
            mutableState.value = RecordingState.Ended(outcome, cause)
            done.complete(outcome)
            outcome
        }

        private fun conclude(cause: EndCause, duration: Duration): RecordingOutcome {
            if (cause == EndCause.Cancelled) {
                engine.abort()
                deleteQuietly(path)
                return RecordingOutcome.Discarded
            }
            if (duration < config.minDuration) {
                engine.abort()
                deleteQuietly(path)
                return RecordingOutcome.TooShort(duration)
            }
            val finished = engine.stop()
            val size = fileSize(path)
            if (!finished || size <= 0) {
                deleteQuietly(path)
                return RecordingOutcome.Failed(AudioFailure.Platform("the recorder produced no usable file"))
            }
            return RecordingOutcome.Recorded(
                RecordedAudio(
                    path = path,
                    format = engine.format,
                    duration = duration,
                    sizeBytes = size,
                    levels = trace.values(),
                    levelInterval = trace.interval,
                ),
            )
        }
    }
}
