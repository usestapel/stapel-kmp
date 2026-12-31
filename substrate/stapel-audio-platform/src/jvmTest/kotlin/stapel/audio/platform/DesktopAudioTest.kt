package stapel.audio.platform

import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import stapel.audio.AudioFailure
import stapel.audio.AudioFileFormat
import stapel.audio.AudioPlayers
import stapel.audio.AudioRecorder
import stapel.audio.AudioSource
import stapel.audio.MicPermission
import stapel.audio.PlaybackState
import stapel.audio.RecordingOutcome
import stapel.audio.StartOutcome
import stapel.audio.engine.AudioFetcher
import stapel.audio.engine.PlayerEngineEvents
import stapel.audio.engine.PlayerEngineOpen
import org.koin.dsl.module
import stapel.audio.platform.di.audioModule
import stapel.audio.platform.di.environmentAudioModule
import stapel.config.ServiceEndpoint
import stapel.config.StapelEnvironment
import stapel.testing.testEnvironment
import stapel.di.stapelKoin
import stapel.network.CredentialOrigins
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.di.noSessionsModule
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.di.runtimeModule
import stapel.runtime.systemClock
import stapel.session.LogoutHook
import stapel.session.SessionEnd
import stapel.testing.FakeAppLifecycle
import stapel.testing.FakeTransport
import stapel.testing.SequentialIdGenerator
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * The desktop engines on the real `javax.sound.sampled` of the test JVM. A machine with no output mixer
 * or no capture line skips the tests that need one, with the reason (JUnit assumption), instead of passing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DesktopAudioTest {
    private val noEvents = object : PlayerEngineEvents {
        override fun completed() = Unit

        override fun failed(failure: AudioFailure) = Unit
    }

    private fun hasOutput(): Boolean {
        val probe = ClipPlayerEngines().openNow(tempFile("probe.wav", sineWav(50)), noEvents)
        (probe as? PlayerEngineOpen.Opened)?.engine?.release()
        return probe is PlayerEngineOpen.Opened
    }

    private fun hasInput(): Boolean = AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, RECORDING_FORMAT))

    @Test
    fun theWavHeaderIsCanonical() {
        val fixture = sineWav(100)
        assertContentEquals(fixture.copyOf(WAV_HEADER_BYTES), wavHeader((fixture.size - WAV_HEADER_BYTES).toLong()))
    }

    @Test
    fun m4aIsUnsupportedOnTheDesktop() {
        val m4a = tempFile("voice.m4a", byteArrayOf(0, 0, 0, 24) + "ftypM4A ".encodeToByteArray() + ByteArray(64))
        val opened = ClipPlayerEngines().openNow(m4a, noEvents)
        assertEquals(AudioFailure.Unsupported("the desktop JVM cannot decode m4a"), assertIs<PlayerEngineOpen.Failed>(opened).failure)
        assertEquals(false, ClipPlayerEngines().speedSupported)
    }

    @Test
    fun aWavPlaysToTheEndOnAClip() {
        assumeTrue("no audio output mixer on this machine (AudioSystem.getClip fails)", hasOutput())
        val done = CountDownLatch(1)
        val events = object : PlayerEngineEvents {
            override fun completed() = done.countDown()

            override fun failed(failure: AudioFailure) = error("failed: $failure")
        }
        val engine = assertIs<PlayerEngineOpen.Opened>(ClipPlayerEngines().openNow(tempFile("tone.wav", sineWav(400)), events)).engine
        assertEquals(400.milliseconds, engine.duration)
        engine.play()
        assertTrue(done.await(5, TimeUnit.SECONDS), "the clip reported its end")
        assertTrue(engine.position >= 390.milliseconds, "position at the end: ${engine.position}")
        engine.seekTo(100.milliseconds)
        assertEquals(100.milliseconds, engine.position)
        engine.release()
    }

    @Test
    fun theMicrophoneRecordsAWellFormedWav() {
        assumeTrue("no capture line for 44.1 kHz 16-bit mono on this machine", hasInput())
        val engine = WavRecorderEngine()
        val path = "${tempDir()}/voice.wav"
        val failure = engine.startNow(path)
        assumeTrue("the capture line exists but could not be opened: $failure", failure == null)
        Thread.sleep(600)
        val level = engine.level()
        assertTrue(level in 0f..1f)
        assertTrue(engine.stopNow())
        val bytes = File(path).readBytes()
        val header = ByteBuffer.wrap(bytes, 0, WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 8, header.getInt(4))
        assertEquals(44_100, header.getInt(24))
        assertEquals(bytes.size - WAV_HEADER_BYTES, header.getInt(40))
        val seconds = (bytes.size - WAV_HEADER_BYTES) / 2 / 44_100.0
        assertTrue(seconds in 0.3..2.0, "about 600 ms of PCM on disk: $seconds s")
        println("desktop recording: ${bytes.size} bytes, $seconds s, last level $level (silence is possible: the OS may mute an unauthorised process)")
    }

    @Test
    fun recordThenPlayBackThroughTheSeam() {
        assumeTrue("no capture line on this machine", hasInput())
        assumeTrue("no audio output mixer on this machine", hasOutput())
        val single = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val io = Executors.newCachedThreadPool().asCoroutineDispatcher()
        val dispatchers = object : StapelDispatchers {
            override val main = single
            override val default = single
            override val io = io
        }
        val audio = PlatformAudio(object : PlatformContext {}, FakeAppLifecycle(), systemClock(), SequentialIdGenerator(), dispatchers, AudioFetcher.None, storages = AudioStorages(AudioStorage.files(tempDir()), AudioStorage.files(tempDir())))
        try {
            runBlocking {
                assertEquals(MicPermission.Granted, audio.recorder.permission())
                assertEquals(AudioFileFormat.Wav, audio.recorder.format)
                val started = audio.recorder.start()
                assumeTrue("the microphone could not be opened: $started", started is StartOutcome.Started)
                val recording = (started as StartOutcome.Started).recording
                Thread.sleep(700)
                val recorded = assertIs<RecordingOutcome.Recorded>(recording.stop()).audio
                assertTrue(recorded.levels.size in 5..8, "levels every 100 ms: ${recorded.levels}")
                val player = audio.players.create()
                player.play(AudioSource.Stored(recorded.handle))
                val ended = withTimeout(5_000) { player.state.first { it is PlaybackState.Ended || it is PlaybackState.Failed } }
                assertIs<PlaybackState.Ended>(ended, "the recorded WAV plays back on the desktop")
                player.close()
                assertTrue(recorded.delete())
            }
        } finally {
            audio.close()
            single.close()
            io.close()
        }
    }

    @Test
    fun aDownloadIsHandedToThePlayerAsItsFileFreshAndCached() = runTest {
        val transport = FakeTransport()
        val fetcher = HttpAudioFetcher(transport, null, AudioStorage.files(tempDir()), StandardTestDispatcher(testScheduler))
        transport.enqueue { stapel.network.WireOutcome.Response(200, listOf("Content-Type" to "audio/wav"), sineWav(50)) }
        repeat(2) {
            val fetched = assertIs<stapel.audio.engine.FetchResult.Fetched>(fetcher.fetch("https://files.example.test/voice/1"))
            assertContentEquals(sineWav(50), File(fetched.handle.id).readBytes())
        }
        assertEquals(1, transport.requests.size)
    }

    /** With sessions the recordings are kept apart, and asking for the storage opens no microphone. */
    @Test
    fun theModulesRecordingsAreTheSignedInAccounts() = runTest {
        var signedIn = "one-${System.nanoTime()}"
        val app = stapelKoin(
            listOf(
                runtimeModule(object : PlatformContext {}),
                org.koin.dsl.module { single<stapel.wire.ActiveAccount> { stapel.wire.ActiveAccount { stapel.wire.CallAccount(signedIn) } } },
                audioModule(),
            ),
            global = false,
        )
        try {
            val storage = app.koin.get<AudioStorage>()
            val first = storage.create("v.wav").also { storage.write(it, byteArrayOf(1)) }
            signedIn = "two-${System.nanoTime()}"
            storage.clear()
            assertEquals(1, storage.length(first), "the next account's clear() deletes it")
            assertTrue(storage.delete(first))
        } finally {
            app.close()
        }
    }

    private suspend fun TestScope.left(downloads: AudioStorage, own: AudioFetcher?): Int? {
        val app = stapelKoin(
            modules = listOf(runtimeModule(object : PlatformContext {}), noSessionsModule(), audioModule()),
            overrides = listOf(
                testOverridesModule(appScope = backgroundScope, dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)), transport = FakeTransport()),
                module {
                    single { AudioStorages(AudioStorage.memory("recordings"), downloads) }
                    if (own != null) single<AudioFetcher> { own }
                },
            ),
            global = false,
        )
        try {
            assertTrue(downloads.write(downloads.create("a.m4a"), byteArrayOf(1)))
            app.koin.getAll<LogoutHook>().forEach { it.onSessionEnd(SessionEnd.AccountChanged) }
            return downloads.items()?.size
        } finally {
            app.close()
        }
    }

    @Test
    fun downloadedVoiceGoesWhenASessionEndsAndAnAppsOwnFetcherIsLeftAlone() = runTest {
        assertEquals(0, left(AudioStorage.memory("one"), own = null), "downloads stay for the next person")
        assertEquals(1, left(AudioStorage.memory("two"), own = AudioFetcher.None))
    }

    @Test
    fun theKoinGraphResolves() = runTest {
        val app = stapelKoin(
            modules = listOf(runtimeModule(object : PlatformContext {}), noSessionsModule(), audioModule(authOrigins = CredentialOrigins(setOf("https://api.example.test")))),
            overrides = listOf(
                testOverridesModule(
                    appScope = backgroundScope,
                    dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
                    transport = FakeTransport(),
                ),
            ),
            global = false,
        )
        try {
            val koin = app.koin
            val audio = koin.get<PlatformAudio>()
            assertTrue(koin.get<AudioRecorder>() === audio.recorder)
            assertTrue(koin.get<AudioPlayers>() === audio.players)
            assertIs<HttpAudioFetcher>(koin.get<AudioFetcher>())
            assertTrue(audio.recorder.available)
            assertTrue(audio.players.available)
            assertEquals(MicPermission.Granted, audio.recorder.permission())
        } finally {
            app.close()
        }
    }

    @Test
    fun authOriginsWithoutADeclaredSessionWiringFailNamingTheFix() = runTest {
        val app = stapelKoin(
            modules = listOf(runtimeModule(object : PlatformContext {}), audioModule(authOrigins = CredentialOrigins(setOf("https://api.example.test")))),
            overrides = listOf(testOverridesModule(backgroundScope, TestDispatchers(StandardTestDispatcher(testScheduler)), transport = FakeTransport())),
            global = false,
        )
        try {
            val e = assertFailsWith<Exception> { app.koin.get<AudioFetcher>() }
            val messages = generateSequence<Throwable>(e) { it.cause }.mapNotNull { it.message }.joinToString(" | ")
            assertTrue("audioModule(authOrigins): no RequestAuthenticator is bound" in messages && "sessionModule()" in messages, messages)
        } finally {
            app.close()
        }
    }

    private val environment = testEnvironment(
        "https://Api.Example.test/",
        endpoints = mapOf("cdn" to ServiceEndpoint("https://media.example.test/v1/"), "chat" to ServiceEndpoint("https://chat.example.test/")),
    )

    @Test
    fun theEnvironmentNamesTheAuthenticatedOrigins() = runTest {
        suspend fun tokenAt(modules: Set<String>?, url: String): String? {
            val transport = FakeTransport()
            val session = object : RequestAuthenticator {
                override suspend fun accessToken(): String = "t1"

                override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.NoSession
            }
            val app = stapelKoin(
                modules = listOf(
                    runtimeModule(object : PlatformContext {}),
                    module {
                        single<StapelEnvironment> { environment }
                        single<RequestAuthenticator> { session }
                    },
                    environmentAudioModule(authModules = modules),
                ),
                overrides = listOf(testOverridesModule(backgroundScope, TestDispatchers(StandardTestDispatcher(testScheduler)), transport = transport)),
                global = false,
            )
            transport.enqueue(404)
            app.koin.get<AudioFetcher>().fetch(url)
            app.close()
            return transport.requests.single().header("Authorization")
        }
        for (own in listOf("https://api.example.test/a", "https://media.example.test/a", "https://chat.example.test/a")) assertEquals("Bearer t1", tokenAt(null, own), own)
        assertEquals(null, tokenAt(null, "https://cdn.example.test/a"))
        assertEquals("Bearer t1", tokenAt(setOf("cdn"), "https://media.example.test/a"))
        assertEquals(null, tokenAt(setOf("cdn"), "https://api.example.test/a"))
        assertEquals(null, tokenAt(emptySet(), "https://api.example.test/a"))
    }

    @Test
    fun theEnvironmentModuleResolvesHostsAndBaseUrlWhenInjectedNotWhenBuilt() = runTest {
        // Built before any environment exists; the environment is bound later, in the graph.
        val audio = environmentAudioModule(authModules = setOf("cdn"), baseUrlModule = "chat")
        val app = stapelKoin(
            modules = listOf(runtimeModule(object : PlatformContext {}), noSessionsModule(), module { single<StapelEnvironment> { environment } }, audio),
            overrides = listOf(testOverridesModule(backgroundScope, TestDispatchers(StandardTestDispatcher(testScheduler)), transport = FakeTransport())),
            global = false,
        )
        try {
            assertIs<HttpAudioFetcher>(app.koin.get<AudioFetcher>())
            assertTrue(app.koin.get<AudioRecorder>().available)
        } finally {
            app.close()
        }
    }

    @Test
    fun theEnvironmentModuleWithoutAnEnvironmentFailsNamingTheFix() = runTest {
        val app = stapelKoin(
            modules = listOf(runtimeModule(object : PlatformContext {}), noSessionsModule(), environmentAudioModule()),
            overrides = listOf(testOverridesModule(backgroundScope, TestDispatchers(StandardTestDispatcher(testScheduler)), transport = FakeTransport())),
            global = false,
        )
        try {
            val e = assertFailsWith<Exception> { app.koin.get<AudioFetcher>() }
            val messages = generateSequence<Throwable>(e) { it.cause }.mapNotNull { it.message }.joinToString(" | ")
            assertTrue("no StapelEnvironment is bound" in messages && "networkModule(environment)" in messages, messages)
        } finally {
            app.close()
        }
    }
}
