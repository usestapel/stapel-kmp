package stapel.audio

import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.audio.engine.AudioFetcher
import stapel.audio.engine.AudioFocus
import stapel.audio.engine.AudioFocusLease
import stapel.audio.engine.AudioPurpose
import stapel.audio.engine.FetchResult
import stapel.audio.engine.MicrophoneAccess
import stapel.audio.engine.PlayerEngine
import stapel.audio.engine.PlayerEngineEvents
import stapel.audio.engine.PlayerEngineFactory
import stapel.audio.engine.PlayerEngineOpen
import stapel.audio.engine.RecorderEngine
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What a test builds; closed after the test, also a failed one (players and samplers stop ticking). */
interface TestRig {
    fun close()
}

/** [runTest] with [rig] closed afterwards, so a failing assertion cannot leave a ticking loop behind. */
fun <R : TestRig> audioTest(rig: (TestScope) -> R, body: suspend TestScope.(R) -> Unit): TestResult = runTest(timeout = 30.seconds) {
    val built = rig(this)
    try {
        body(built)
    } finally {
        built.close()
    }
}

/** An in-memory storage the fixtures write into without suspending. */
internal fun testStorage(namespace: String = "rec"): MemoryAudioStorage = MemoryAudioStorage(namespace)

/** [handle] in [this] storage, holding [bytes]. */
internal fun MemoryAudioStorage.seeded(name: String, bytes: ByteArray): AudioHandle = AudioHandle("rec/$name").also { put(it, bytes) }

/** Whether [handle] is stored. */
suspend fun AudioStorage.exists(handle: AudioHandle): Boolean = length(handle) >= 0

/** Writes a small file on start (as a platform encoder would) and hands out queued levels. */
internal class FakeRecorderEngine(
    override val format: AudioFileFormat = AudioFileFormat.M4aAac,
    private val startFailure: AudioFailure? = null,
    private val stopSucceeds: Boolean = true,
) : RecorderEngine {
    val levels = ArrayDeque<Float>()
    val calls = mutableListOf<String>()
    var path: AudioHandle? = null
        private set

    /** Where [start] writes (the recorder's storage; the rig sets it). */
    lateinit var storage: MemoryAudioStorage

    /** While set, [start] has the microphone and has not answered yet. */
    var opening: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    val content = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())

    override suspend fun start(target: AudioHandle): AudioFailure? {
        calls += "start"
        this.path = target
        storage.put(target, if (startFailure == null) content else byteArrayOf(1))
        opening?.await()
        return startFailure
    }

    override fun level(): Float = levels.removeFirstOrNull() ?: 0f

    override suspend fun stop(): Boolean {
        calls += "stop"
        return stopSucceeds
    }

    override suspend fun abort() {
        calls += "abort"
    }
}

class FakeMicrophone(var permission: MicPermission = MicPermission.Granted, var answer: MicPermission = MicPermission.Granted) : MicrophoneAccess {
    var requests = 0

    override suspend fun status(): MicPermission = permission

    override suspend fun request(): MicPermission {
        requests++
        permission = answer
        return permission
    }
}

/** Records acquisitions and releases; [refuse] makes the next acquisitions fail; [lose] takes the session away. */
class FakeFocus : AudioFocus {
    val log = mutableListOf<String>()
    var refuse = false
    var held: AudioPurpose? = null
        private set
    private var onLost: ((Interruption) -> Unit)? = null

    override fun acquire(purpose: AudioPurpose, onLost: (Interruption) -> Unit): AudioFocusLease? {
        if (refuse) {
            log += "refused $purpose"
            return null
        }
        check(held == null) { "acquired $purpose while $held is held" }
        log += "acquire $purpose"
        held = purpose
        this.onLost = onLost
        return AudioFocusLease {
            log += "release $purpose"
            held = null
            this.onLost = null
        }
    }

    fun lose(interruption: Interruption = Interruption.FocusLost) {
        onLost?.invoke(interruption) ?: error("no lease held")
    }
}

/** Opens fake engines for existing files; the test moves positions and completes them. */
class FakePlayerFactory(override val speedSupported: Boolean = true, private val fileDuration: Duration = 10.seconds) : PlayerEngineFactory {
    val opened = mutableListOf<FakePlayerEngine>()
    val live: List<FakePlayerEngine> get() = opened.filter { !it.released }
    var failWith: AudioFailure? = null

    override suspend fun open(handle: AudioHandle, events: PlayerEngineEvents): PlayerEngineOpen {
        failWith?.let { return PlayerEngineOpen.Failed(it) }
        val engine = FakePlayerEngine(handle, fileDuration, events)
        opened += engine
        return PlayerEngineOpen.Opened(engine)
    }
}

class FakePlayerEngine(val path: AudioHandle, override val duration: Duration?, private val events: PlayerEngineEvents) : PlayerEngine {
    override var position: Duration = Duration.ZERO
    var playing = false
        private set
    var released = false
        private set
    var speed = 1f
        private set
    val seeks = mutableListOf<Duration>()

    override fun play() {
        check(!released) { "play after release" }
        playing = true
    }

    override fun pause() {
        playing = false
    }

    override fun seekTo(position: Duration) {
        seeks += position
        this.position = position
    }

    override fun setSpeed(factor: Float): Boolean {
        speed = factor
        return true
    }

    override fun release() {
        playing = false
        released = true
    }

    fun complete() {
        playing = false
        events.completed()
    }

    fun fail(failure: AudioFailure) = events.failed(failure)
}

class FakeFetcher(private val files: Map<String, AudioHandle>) : AudioFetcher {
    val fetched = mutableListOf<String>()

    override suspend fun fetch(url: String): FetchResult {
        fetched += url
        val path = files[url] ?: return FetchResult.Failed(AudioFailure.Http(404))
        return FetchResult.Fetched(path)
    }
}
