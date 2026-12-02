package stapel.audio

import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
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
import kotlin.random.Random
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

/** A fresh empty directory under the system temporary directory. */
fun tempDirectory(): String {
    val dir = Path(SystemTemporaryDirectory, "stapel-audio-test-${Random.nextLong().toULong()}")
    SystemFileSystem.createDirectories(dir)
    return dir.toString()
}

fun exists(path: String): Boolean = SystemFileSystem.exists(Path(path))

fun writeFile(path: String, bytes: ByteArray) {
    SystemFileSystem.sink(Path(path)).buffered().use { it.write(bytes) }
}

fun readFile(path: String): ByteArray = SystemFileSystem.source(Path(path)).buffered().use { it.readByteArray() }

/** Writes a small file on start (as a platform encoder would) and hands out queued levels. */
class FakeRecorderEngine(
    override val format: AudioFileFormat = AudioFileFormat.M4aAac,
    private val startFailure: AudioFailure? = null,
    private val stopSucceeds: Boolean = true,
) : RecorderEngine {
    val levels = ArrayDeque<Float>()
    val calls = mutableListOf<String>()
    var path: String? = null
        private set
    val content = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())

    override fun start(path: String): AudioFailure? {
        calls += "start"
        this.path = path
        writeFile(path, if (startFailure == null) content else byteArrayOf(1))
        return startFailure
    }

    override fun level(): Float = levels.removeFirstOrNull() ?: 0f

    override fun stop(): Boolean {
        calls += "stop"
        return stopSucceeds
    }

    override fun abort() {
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

    override fun open(path: String, events: PlayerEngineEvents): PlayerEngineOpen {
        failWith?.let { return PlayerEngineOpen.Failed(it) }
        val engine = FakePlayerEngine(path, fileDuration, events)
        opened += engine
        return PlayerEngineOpen.Opened(engine)
    }
}

class FakePlayerEngine(val path: String, override val duration: Duration?, private val events: PlayerEngineEvents) : PlayerEngine {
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

class FakeFetcher(private val files: Map<String, String>) : AudioFetcher {
    val fetched = mutableListOf<String>()

    override suspend fun fetch(url: String): FetchResult {
        fetched += url
        val path = files[url] ?: return FetchResult.Failed(AudioFailure.Http(404))
        return FetchResult.Fetched(path)
    }
}
