package stapel.chat.ui

import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import stapel.audio.ActiveRecording
import stapel.audio.AudioFailure
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.audio.AudioPlayer
import stapel.audio.AudioPlayers
import stapel.audio.AudioRecorder
import stapel.audio.AudioSource
import stapel.audio.EndCause
import stapel.audio.Interruption
import stapel.audio.MicPermission
import stapel.audio.PlaybackSpeed
import stapel.audio.PlaybackState
import stapel.audio.RecordedAudio
import stapel.audio.RecordingOutcome
import stapel.audio.RecordingState
import stapel.audio.StartOutcome
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private var recorded = 0

/** A recording result with no bytes behind it (deleting it is a no-op). */
fun fakeAudio(duration: Duration = 3.seconds): RecordedAudio =
    RecordedAudio(AudioHandle("fake/voice-${recorded++}.m4a"), AudioFileFormat.M4aAac, duration, 36_000, listOf(0.2f, 0.8f, 0.5f, 1f, 0.3f), 100.milliseconds, fakeStorage)

internal val fakeStorage = AudioStorage.memory("fake")

/** One recording the test ends: [stop] answers [outcome]; [interrupt] ends it by itself. */
class FakeRecording(private val outcome: RecordingOutcome) : ActiveRecording {
    private val mutable = MutableStateFlow<RecordingState>(RecordingState.Running(Duration.ZERO, 0f, 0))
    private var samples = 0
    private var ended: RecordingOutcome? = null
    var stops = 0
    var cancels = 0

    /** While set, the recorder is closing the file: [stop] and [cancel] answer once it is done. */
    var closing: CompletableDeferred<Unit>? = null

    /** The microphone is on. */
    val running: Boolean get() = ended == null

    override val state: StateFlow<RecordingState> = mutable

    fun tick(elapsed: Duration) {
        mutable.value = RecordingState.Running(elapsed, 0.5f, ++samples)
    }

    fun interrupt(cause: Interruption = Interruption.FocusLost) {
        ended = outcome
        mutable.value = RecordingState.Ended(outcome, EndCause.Interrupted(cause))
    }

    override suspend fun stop(): RecordingOutcome {
        stops++
        closing?.await()
        val result = ended ?: outcome
        ended = result
        mutable.value = RecordingState.Ended(result, EndCause.Stopped)
        return result
    }

    override suspend fun cancel() {
        cancels++
        closing?.await()
        ended = RecordingOutcome.Discarded
        mutable.value = RecordingState.Ended(RecordingOutcome.Discarded, EndCause.Cancelled)
    }
}

/** A recorder with a settable permission; each start hands out a [FakeRecording] that stops with [outcome]. */
class FakeRecorder(
    var permission: MicPermission = MicPermission.Granted,
    var outcome: () -> RecordingOutcome = { RecordingOutcome.Recorded(fakeAudio()) },
    /** The person allows the microphone in the system prompt. */
    var grantOnRequest: Boolean = false,
) : AudioRecorder {
    val recordings = mutableListOf<FakeRecording>()
    var requests = 0

    /** While set, [start] is opening the microphone. */
    var opening: CompletableDeferred<Unit>? = null
    override val available: Boolean get() = true
    override val format: AudioFileFormat get() = AudioFileFormat.M4aAac

    val last: FakeRecording get() = recordings.last()

    override suspend fun permission(): MicPermission = permission

    override suspend fun requestPermission(): MicPermission {
        requests++
        if (grantOnRequest && permission == MicPermission.CanAsk) permission = MicPermission.Granted
        return permission
    }

    override suspend fun start(): StartOutcome {
        if (permission != MicPermission.Granted) return StartOutcome.NeedsPermission(permission)
        // A platform microphone opens to its end, whoever still waits for it.
        opening?.let { withContext(NonCancellable) { it.await() } }
        // One recording at a time, as the real one.
        if (recordings.any { it.running }) return StartOutcome.Busy
        return StartOutcome.Started(FakeRecording(outcome()).also { recordings += it })
    }
}

/** Players sharing one "coordinator": starting one pauses the one that sounded. */
class FakePlayers(
    override val speedSupported: Boolean = true,
    private val duration: Duration = 10.seconds,
    private val failing: Map<String, AudioFailure> = emptyMap(),
) : AudioPlayers {
    val created = mutableListOf<FakePlayer>()
    override val available: Boolean get() = true

    override fun create(): AudioPlayer = FakePlayer(this).also { created += it }

    internal fun failureOf(source: AudioSource): AudioFailure? = failing[(source as? AudioSource.Url)?.url ?: (source as AudioSource.Stored).handle.id]

    internal fun duration(): Duration = duration

    internal fun othersPause(except: FakePlayer) = created.filter { it !== except }.forEach { it.pausedByOther() }
}

class FakePlayer(private val owner: FakePlayers) : AudioPlayer {
    private val mutable = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    private val speedFlow = MutableStateFlow(PlaybackSpeed.Normal)
    val seeks = mutableListOf<Duration>()
    var closed = false

    override val state: StateFlow<PlaybackState> = mutable
    override val speed: StateFlow<PlaybackSpeed> = speedFlow

    override fun play(source: AudioSource) {
        owner.failureOf(source)?.let {
            mutable.value = PlaybackState.Failed(source, it)
            return
        }
        owner.othersPause(this)
        val from = (mutable.value as? PlaybackState.Paused)?.takeIf { it.source == source }?.position ?: Duration.ZERO
        mutable.value = PlaybackState.Playing(source, from, owner.duration())
    }

    internal fun pausedByOther() {
        val s = mutable.value
        if (s is PlaybackState.Playing) mutable.value = PlaybackState.Paused(s.source, s.position, s.duration)
    }

    override fun pause() = pausedByOther()

    override fun seekTo(position: Duration) {
        seeks += position
        mutable.value = when (val s = mutable.value) {
            is PlaybackState.Playing -> s.copy(position = position)
            is PlaybackState.Paused -> s.copy(position = position)
            is PlaybackState.Ended -> PlaybackState.Paused(s.source, position, s.duration)
            else -> s
        }
    }

    override fun setSpeed(speed: PlaybackSpeed) {
        speedFlow.value = speed
    }

    override fun stop() {
        mutable.value = PlaybackState.Idle
    }

    override fun close() {
        closed = true
        stop()
    }
}
