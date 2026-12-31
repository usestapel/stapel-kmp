package stapel.audio.platform

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioSource
import stapel.audio.AudioStorage
import stapel.audio.MicPermission
import stapel.audio.PlaybackSpeed
import stapel.audio.PlaybackState
import stapel.audio.RecordingOutcome
import stapel.audio.RecordingState
import stapel.audio.StartOutcome
import stapel.audio.engine.FetchResult
import stapel.network.CredentialOrigins
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.network.platformTransport
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.systemClock
import stapel.testing.FakeAppLifecycle
import stapel.testing.SequentialIdGenerator
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The browser audio on Chrome's synthetic microphone (`--use-fake-device-for-media-stream`, a periodic
 * beep; `--use-fake-ui-for-media-stream` answers the prompt): real `MediaRecorder` bytes, levels from the
 * analyser, the origin-private file system, and playback through an `<audio>` element. A reload is
 * modelled by a fresh storage instance reading the persisted handle id: a page reload cannot be driven
 * inside a Karma run.
 */
class BrowserAudioTest {
    private val real = object : StapelDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Default
        override val default: CoroutineDispatcher = Dispatchers.Default
        override val io: CoroutineDispatcher = Dispatchers.Default
    }

    private suspend fun wait(ms: Long) = withContext(Dispatchers.Default) { delay(ms) }

    /** A timeout on the clock: the engines answer from browser events, not from the test scheduler. */
    private suspend fun <T> realTimeout(ms: Long, block: suspend () -> T): T =
        withContext(Dispatchers.Default) { withTimeout(ms) { block() } }

    @Test
    fun theRecordingFormatIsNegotiatedAndReported() {
        val type = negotiatedRecordingType()
        println("stapel-audio browser matrix: ${formatMatrix()}; recording as '$type' -> ${formatOf(type)}")
        assertTrue(type.isNotEmpty(), "Chromium records audio")
        assertEquals(formatOf(type).mimeType, type.substringBefore(';').let { if (it == "audio/mp4") "audio/mp4" else it })
    }

    @Test
    fun theOriginPrivateFileSystemKeepsItemsForAnotherInstance() = runTest {
        val storage = assertIs<OpfsAudioStorage>(audioStorages(PlatformContext()).recordings, "a secure page has OPFS")
        val handle = storage.create("probe-${kotlin.random.Random.nextInt()}.webm")
        assertEquals(-1, storage.length(handle))
        assertNull(storage.opener(handle))
        assertTrue(storage.write(handle, byteArrayOf(1, 2, 3, 4)))
        val again = OpfsAudioStorage("stapel-audio/recordings")
        assertEquals(4, again.length(AudioHandle(handle.id)), "the id alone finds it")
        assertContentEquals(byteArrayOf(1, 2, 3, 4), again.opener(AudioHandle(handle.id))!!().buffered().use { it.readByteArray() })
        assertTrue(again.delete(handle))
        assertEquals(-1, storage.length(handle))
        assertTrue(storage.delete(handle), "deleting what is gone is fine")
        val other = OpfsAudioStorage("stapel-audio/clear-probe")
        val kept = other.create("a.webm").also { other.write(it, byteArrayOf(9)) }
        other.clear()
        assertEquals(-1, other.length(kept))
    }

    @Test
    fun anAccountsFolderIsClearedAloneAndTheWholeStorageWithIt() = runTest {
        val base = OpfsAudioStorage("stapel-audio-test-accounts")
        var signedIn = "a"
        val storage = stapel.audio.AccountAudioStorage(base) { stapel.wire.CallAccount(signedIn) }
        val first = storage.create("v.webm").also { assertTrue(storage.write(it, byteArrayOf(1))) }
        signedIn = "b"
        val second = storage.create("v.webm").also { assertTrue(storage.write(it, byteArrayOf(1, 2))) }
        storage.clear()
        assertEquals(1, storage.length(first), "one account's clear() deletes another's recording")
        assertEquals(-1, storage.length(second))
        base.clear()
        assertEquals(-1, base.length(first))
    }

    @Test
    fun aPartOfTheOriginPrivateFileSystemListsItsItemsAndItsFolders() = runTest {
        val base = OpfsAudioStorage("stapel-audio-test-lists")
        base.clear()
        assertEquals(emptyList(), OpfsAudioStorage("stapel-audio-test-lists/nowhere").items(), "nothing is stored there")
        val flat = base.create("a.webm").also { assertTrue(base.write(it, byteArrayOf(1))) }
        val part = base.folder("x").folder("y")
        val deep = part.create("b.webm").also { assertTrue(part.write(it, byteArrayOf(2, 2))) }
        assertEquals(listOf(flat), base.items())
        assertEquals(listOf("x"), base.folders())
        assertEquals(emptyList(), base.folder("x").items())
        assertEquals(listOf("y"), base.folder("x").folders())
        assertEquals(listOf(deep), part.items())
        assertEquals(2, base.length(deep))
        base.clear()
        assertEquals(emptyList(), base.items())
        assertEquals(emptyList(), base.folders())
    }

    @Test
    fun recordStoreReopenAndPlayBackWithSeekAndSpeed() = runTest(timeout = 60.seconds) {
        val audio = PlatformAudio(PlatformContext(), FakeAppLifecycle(), systemClock(), SequentialIdGenerator(), real)
        try {
            val permission = audio.recorder.requestPermission()
            assertEquals(MicPermission.Granted, permission, "the fake prompt allows the microphone")
            val started = assertIs<StartOutcome.Started>(audio.recorder.start())
            wait(2_500)
            val running = started.recording.state.value
            assertIs<RecordingState.Running>(running)
            val recorded = assertIs<RecordingOutcome.Recorded>(started.recording.stop()).audio
            println("stapel-audio browser recording: $recorded, levels ${recorded.levels.take(12)}")
            assertEquals(formatOf(negotiatedRecordingType()), recorded.format)
            assertTrue(recorded.sizeBytes > 1_000, "real encoded audio: ${recorded.sizeBytes} bytes")
            assertTrue(recorded.levels.size >= 15, "a level every 100 ms: ${recorded.levels.size}")
            assertTrue(recorded.levels.any { it > 0.05f }, "the fake microphone's beep reaches the analyser: ${recorded.levels}")
            assertTrue(recorded.handle.id.startsWith("stapel-audio/recordings/voice-"))
            assertTrue(recorded.handle.id.endsWith("." + recorded.format.extension))

            // What an outbox persists is the id: a fresh storage finds the same bytes.
            val reloaded = AudioHandle(recorded.handle.id)
            val stored = OpfsAudioStorage("stapel-audio/recordings")
            assertEquals(recorded.sizeBytes, stored.length(reloaded))
            val part = assertNotNull(recorded.asFilePart())
            assertEquals(recorded.format.mimeType, part.contentType)
            assertEquals(recorded.sizeBytes, part.open().buffered().use { it.readByteArray() }.size.toLong())

            val player = audio.players.create()
            player.play(AudioSource.Stored(reloaded))
            val playing = realTimeout(10_000) { player.state.first { it is PlaybackState.Playing || it is PlaybackState.Failed } }
            assertIs<PlaybackState.Playing>(playing, "the browser plays what it recorded")
            val length = assertNotNull(playing.duration, "the duration is known (WebM's is computed by a seek)")
            assertTrue(length in 2.seconds..4.seconds, "about the recorded time: $length")
            player.setSpeed(PlaybackSpeed.Twice)
            realTimeout(2_000) { player.speed.first { it == PlaybackSpeed.Twice } }
            player.seekTo(1_000.milliseconds)
            val moved = realTimeout(5_000) {
                player.state.first { (it as? PlaybackState.Playing)?.position?.let { p -> p >= 1_000.milliseconds } == true }
            }
            assertIs<PlaybackState.Playing>(moved)
            val ended = realTimeout(10_000) { player.state.first { it is PlaybackState.Ended || it is PlaybackState.Failed } }
            assertIs<PlaybackState.Ended>(ended, "played to the end")
            player.close()

            assertTrue(recorded.delete())
            assertEquals(-1, stored.length(reloaded))
        } finally {
            audio.close()
        }
    }

    @Test
    fun aWebmRecordingHasADurationOnceOpened() = runTest(timeout = 30.seconds) {
        // What Firefox (and Chromium without AAC) records: MediaRecorder's WebM carries no duration.
        val storage = AudioStorage.memory("webm-probe")
        val engine = MediaRecorderEngine(storage, "audio/webm;codecs=opus")
        assertEquals(AudioFileFormat.WebmOpus, engine.format)
        val handle = storage.create("probe.webm")
        assertNull(engine.start(handle))
        wait(1_500)
        assertTrue(engine.stop())
        assertTrue(storage.length(handle) > 500)
        val opened = AudioElementEngines(listOf(storage)).open(handle, object : stapel.audio.engine.PlayerEngineEvents {
            override fun completed() = Unit

            override fun failed(failure: stapel.audio.AudioFailure) = Unit
        })
        val player = assertIs<stapel.audio.engine.PlayerEngineOpen.Opened>(opened).engine
        val length = assertNotNull(player.duration, "the seek past the end made the browser compute it")
        assertTrue(length in 1.seconds..3.seconds, "about 1.5 s: $length")
        player.release()
    }

    @Test
    fun aRecorderThatCannotStartTurnsTheMicrophoneOff() = runTest(timeout = 30.seconds) {
        val storage = AudioStorage.memory("broken-probe")
        val engine = MediaRecorderEngine(storage, negotiatedRecordingType())
        breakMediaRecorder()
        try {
            assertIs<stapel.audio.AudioFailure.Platform>(engine.start(storage.create("probe.webm")))
            assertEquals("ended", brokenTracks(), "the microphone stays on for nobody")
        } finally {
            mendMediaRecorder()
        }
    }

    @Test
    fun aRecordingBehindARedirectIsDownloadedWithTheBearerForItsOwnOriginOnly() = runTest {
        // The Karma server's media route (gradle/karma.config.d/stapel.js), over the real browser transport.
        val origin = pageOrigin()
        val auth = AudioAuth(
            object : RequestAuthenticator {
                override suspend fun accessToken(): String = "t0ken"

                override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.SessionEnded
            },
            CredentialOrigins(setOf(origin), allowCleartext = true),
        )
        val storage = AudioStorage.memory("redirect-probe")
        platformTransport().use { transport ->
            val fetcher = HttpAudioFetcher(transport, auth, storage, Dispatchers.Default, baseUrl = origin)
            suspend fun get(path: String): String =
                assertIs<WireOutcome.Response>(transport.send(WireRequest("GET", origin + path, emptyList()))).body.decodeToString()

            val fetched = assertIs<FetchResult.Fetched>(fetcher.fetch("/stapel-test/media/a-link/link"), "the redirect was followed")
            assertTrue(fetched.handle.id.endsWith(".webm"), fetched.handle.id)
            assertEquals(8, storage.length(fetched.handle))
            assertTrue("Bearer t0ken" in get("/stapel-test/media/a-link/seen"))

            // Another origin: reached by a redirect, and asked directly.
            assertIs<FetchResult.Fetched>(fetcher.fetch("/stapel-test/media/a-away/away"))
            val second = "http://localhost:" + Regex("\"http\":(\\d+)").find(get("/stapel-test/ports"))!!.groupValues[1]
            assertIs<FetchResult.Fetched>(fetcher.fetch("$second/media/a-direct/file"))
            for (case in listOf("a-away", "a-direct")) {
                val seen = get("/stapel-test/media/$case/seen")
                assertTrue("\"origin\":\"second\"" in seen, seen)
                assertFalse("t0ken" in seen || "authorization\":\"" in seen, "$case: the bearer reached another origin: $seen")
            }
        }
    }

    @Test
    fun aMissingItemFailsToOpenWithoutThrowing() = runTest {
        val audio = PlatformAudio(PlatformContext(), FakeAppLifecycle(), systemClock(), SequentialIdGenerator(), real)
        try {
            val player = audio.players.create()
            player.play(AudioSource.Stored(AudioHandle("stapel-audio/recordings/nowhere.webm")))
            assertIs<PlaybackState.Failed>(realTimeout(5_000) { player.state.first { it is PlaybackState.Failed } })
            player.close()
        } finally {
            audio.close()
        }
    }

    @Test
    fun formatsMapToTheirStoredKind() {
        assertEquals(AudioFileFormat.M4aAac, formatOf("audio/mp4;codecs=mp4a.40.2"))
        assertEquals(AudioFileFormat.WebmOpus, formatOf("audio/webm;codecs=opus"))
        assertEquals(AudioFileFormat.OggOpus, formatOf("audio/ogg;codecs=opus"))
        assertEquals("audio/webm", mimeOfName("voice-1.webm"))
        assertEquals("audio/mp4", mimeOfName("x.m4a"))
    }
}

/** `new MediaRecorder` throws from here on, and the streams the page is given are remembered. */
@JsFun(
    """() => {
        const devices = navigator.mediaDevices;
        const real = { recorder: globalThis.MediaRecorder, get: devices.getUserMedia, streams: [] };
        globalThis.stapelBroken = real;
        devices.getUserMedia = async (what) => { const s = await real.get.call(devices, what); real.streams.push(s); return s; };
        globalThis.MediaRecorder = class { constructor() { throw new Error('broken'); } };
    }""",
)
private external fun breakMediaRecorder()

@JsFun(
    """() => {
        globalThis.MediaRecorder = globalThis.stapelBroken.recorder;
        delete navigator.mediaDevices.getUserMedia;
        globalThis.stapelBroken.streams.forEach((s) => s.getTracks().forEach((t) => t.stop()));
    }""",
)
private external fun mendMediaRecorder()

/** The states of the microphone's tracks, joined by a comma. */
@JsFun("() => globalThis.stapelBroken.streams.flatMap((s) => s.getTracks().map((t) => t.readyState)).join(',')")
private external fun brokenTracks(): String

@JsFun("() => window.location.origin")
private external fun pageOrigin(): String

/** What this browser can record and play, for the report: `isTypeSupported` / `canPlayType` per type. */
@JsFun(
    """() => ['audio/mp4;codecs=mp4a.40.2', 'audio/mp4;codecs=opus', 'audio/mp4', 'audio/webm;codecs=opus', 'audio/ogg;codecs=opus']
        .map((t) => t + ' record=' + (typeof MediaRecorder !== 'undefined' && MediaRecorder.isTypeSupported(t))
            + ' play=' + (new Audio().canPlayType(t) || 'no')).join('; ')""",
)
private external fun formatMatrix(): String
