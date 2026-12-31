package stapel.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import stapel.audio.engine.AudioPurpose
import stapel.audio.engine.MicrophoneAccess
import stapel.audio.engine.RecorderEngine
import stapel.runtime.IdGenerator
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** More than a throttled timer is late. */
private val MAX_STEP = 90.seconds

/**
 * The [AudioRecorder] over a platform [RecorderEngine]: the permission check, the session through the
 * [coordinator], the level sampling every [RecorderConfig.sampleInterval] into a bounded trace, elapsed
 * time from the injected [clock] (a change of the wall clock is not counted), and the end rules (too short, time limit, interruption, cancel).
 *
 * @param storage where recordings are written (`voice-<id>.<ext>`).
 * @param ioContext where the engine's blocking calls and file work run: `StapelDispatchers.io`.
 */
public class EngineAudioRecorder(
    private val engine: RecorderEngine,
    private val microphone: MicrophoneAccess,
    private val coordinator: AudioCoordinator,
    private val storage: AudioStorage,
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

    override suspend fun start(): StartOutcome = startIn(storage)

    override suspend fun startIn(storage: AudioStorage): StartOutcome {
        var opening: Recording? = null
        try {
            return withContext(context) { open(storage) { opening = it } }
        } catch (e: CancellationException) {
            // The caller is gone and nobody holds the recording: the microphone does not stay open for it.
            opening?.let { left -> withContext(context + NonCancellable) { if (active === left || left.begun) left.cancel() } }
            throw e
        }
    }

    /** [startIn] on the recorder's context; [onRecording] gets the recording before the microphone opens for it. */
    private suspend fun open(storage: AudioStorage, onRecording: (Recording) -> Unit): StartOutcome {
        if (active != null) return StartOutcome.Busy
        val permission = microphone.status()
        if (permission != MicPermission.Granted) return StartOutcome.NeedsPermission(permission)
        val target = withContext(ioContext + NonCancellable) { storage.create("voice-${ids.uuid()}.${engine.format.extension}") }
        val recording = Recording(target, storage)
        // Asked in front, answered in the background: nobody sees that the microphone is on. No suspension from here to the claim.
        if (coordinator.inBackground()) return StartOutcome.Started(recording.apply { endUnopened(Interruption.Background) })
        active = recording
        onRecording(recording)
        when (coordinator.claim(recording, AudioPurpose.Recording)) {
            AudioCoordinator.Claim.Granted -> Unit
            AudioCoordinator.Claim.Recording, AudioCoordinator.Claim.Refused -> {
                active = null
                return StartOutcome.Failed(AudioFailure.Busy)
            }
        }
        val failure = withContext(ioContext + NonCancellable) {
            try {
                val place = storage.located(target)
                if (place == null) AudioFailure.Io("no place for ${target.id}") else engine.start(place)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AudioFailure.Io(e.message ?: e.toString())
            }
        }
        if (failure != null) {
            withContext(ioContext + NonCancellable) {
                engine.abort()
                storage.delete(target)
            }
            coordinator.release(recording)
            active = null
            return StartOutcome.Failed(failure)
        }
        currentCoroutineContext().ensureActive()
        recording.begin(clock.now())
        return StartOutcome.Started(recording)
    }

    /** Cancels a running recording (its file is deleted) and stops the recorder's work. */
    override fun close() {
        scope.launch { active?.cancel() }.invokeOnCompletion { scope.cancel() }
    }

    private inner class Recording(private val target: AudioHandle, private val storage: AudioStorage) : ActiveRecording, AudioCoordinator.Participant {
        private val mutableState = MutableStateFlow<RecordingState>(RecordingState.Running(Duration.ZERO, 0f, 0))
        override val state: StateFlow<RecordingState> = mutableState.asStateFlow()
        private val trace = LevelTrace(config.levelCapacity, config.sampleInterval)
        private var readAt: Instant = Instant.DISTANT_PAST
        private var recorded: Duration = Duration.ZERO
        private var sampler: Job? = null
        private var ending: CompletableDeferred<RecordingOutcome>? = null
        var begun = false
            private set
        private var early: Interruption? = null

        fun begin(now: Instant) {
            readAt = now
            begun = true
            early?.let { interruption -> scope.launch { finish(EndCause.Interrupted(interruption)) } }
            sampler = scope.launch {
                while (true) {
                    delay(config.sampleInterval)
                    val level = sanitizeLevel(engine.level())
                    trace.add(level)
                    val elapsed = elapsed()
                    mutableState.value = RecordingState.Running(elapsed, level, trace.count)
                    val limit = config.maxDuration
                    if (limit != null && elapsed >= limit) {
                        scope.launch { finish(EndCause.MaxDuration) }
                        break
                    }
                }
            }
        }

        /** A step backwards or longer than [MAX_STEP] is the clock being set, or the device asleep: it counts as one sample. */
        private fun elapsed(): Duration {
            val now = clock.now()
            val step = now - readAt
            readAt = now
            recorded += if (step in Duration.ZERO..MAX_STEP) step else config.sampleInterval
            return recorded
        }

        /** Ended by [interruption] before the microphone opened: nothing was recorded. */
        fun endUnopened(interruption: Interruption) {
            ending = CompletableDeferred(RecordingOutcome.Discarded)
            mutableState.value = RecordingState.Ended(RecordingOutcome.Discarded, EndCause.Interrupted(interruption))
        }

        override suspend fun stop(): RecordingOutcome = finish(EndCause.Stopped)

        override suspend fun cancel() {
            val outcome = finish(EndCause.Cancelled)
            if (outcome is RecordingOutcome.Recorded) {
                withContext(ioContext + NonCancellable) { storage.delete(outcome.audio.handle) }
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
            val duration = elapsed()
            val outcome = withContext(ioContext + NonCancellable) { conclude(cause, duration) }
            coordinator.release(this@Recording)
            if (active === this@Recording) active = null
            mutableState.value = RecordingState.Ended(outcome, cause)
            done.complete(outcome)
            outcome
        }

        private suspend fun conclude(cause: EndCause, duration: Duration): RecordingOutcome {
            // Out of sight before it began: the person said nothing yet.
            if (cause == EndCause.Cancelled || early == Interruption.Background) {
                engine.abort()
                storage.delete(target)
                return RecordingOutcome.Discarded
            }
            if (duration < config.minDuration) {
                engine.abort()
                storage.delete(target)
                return RecordingOutcome.TooShort(duration)
            }
            val finished = engine.stop()
            val size = storage.length(target)
            if (!finished || size <= 0) {
                storage.delete(target)
                return RecordingOutcome.Failed(AudioFailure.Platform("the recorder produced no usable file"))
            }
            return RecordingOutcome.Recorded(
                RecordedAudio(
                    handle = target,
                    format = engine.format,
                    duration = duration,
                    sizeBytes = size,
                    levels = trace.values(),
                    levelInterval = trace.interval,
                    storage = storage,
                ),
            )
        }
    }
}
