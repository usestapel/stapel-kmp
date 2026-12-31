package stapel.audio.platform

import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSRunLoop
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import stapel.audio.AudioFailure
import stapel.audio.AudioSource
import stapel.audio.MicPermission
import stapel.audio.PlaybackSpeed
import stapel.audio.PlaybackState
import stapel.audio.RecordingOutcome
import stapel.audio.StartOutcome
import stapel.audio.engine.AudioPurpose
import stapel.audio.engine.PlayerEngineEvents
import stapel.audio.engine.PlayerEngineOpen
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.systemClock
import stapel.testing.FakeAppLifecycle
import stapel.testing.SequentialIdGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * The iOS engines on the simulator's real AVFoundation: AVAudioPlayer decodes and plays generated WAV
 * fixtures (the simulator routes output to the host), AVAudioSession takes the categories. Recording
 * needs a microphone and `NSMicrophoneUsageDescription`, which a test executable does not carry: it runs
 * only with `STAPEL_AUDIO_LIVE_MIC=1` in the simulator's environment and otherwise prints why it skipped.
 */
private val NO_OUTPUT = AudioFailure.Platform("AVAudioPlayer could not start (no audio output?)")

private const val NO_OUTPUT_REASON: String =
    "AVAudioPlayer.play() returns false in the simulator's standalone test process (no output route for a non-app process); decoding, duration, seek and rate are asserted, sounding is not"

@OptIn(ExperimentalForeignApi::class)
class IosAudioTest {
    /** Spins the current run loop (where AVFoundation may deliver callbacks) until [done] or [millis] pass. */
    private fun spinUntil(millis: Long, done: () -> Boolean): Boolean {
        val start = TimeSource.Monotonic.markNow()
        while (!done()) {
            if (start.elapsedNow().inWholeMilliseconds > millis) return false
            NSRunLoop.currentRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
        }
        return true
    }

    @Test
    fun aWavPlaysToTheEndAtTheRequestedRate() {
        var completed = false
        val failures = mutableListOf<AudioFailure>()
        val events = object : PlayerEngineEvents {
            override fun completed() {
                completed = true
            }

            override fun failed(failure: AudioFailure) {
                failures += failure
            }
        }
        val opened = AvPlayerEngines().openNow(tempFile("tone.wav", sineWav(600)), events)
        val engine = assertIs<PlayerEngineOpen.Opened>(opened, "opened: ${(opened as? PlayerEngineOpen.Failed)?.failure}").engine
        val duration = assertNotNull(engine.duration)
        assertTrue(duration in 590.milliseconds..610.milliseconds, "duration $duration")
        assertTrue(engine.setSpeed(2f))
        engine.seekTo(200.milliseconds)
        assertEquals(200.milliseconds, engine.position, "seek moves AVAudioPlayer.currentTime")
        engine.play()
        if (failures.singleOrNull() == NO_OUTPUT) {
            println("SKIPPED sounding: $NO_OUTPUT_REASON")
            engine.release()
            return
        }
        val started = TimeSource.Monotonic.markNow()
        assertTrue(spinUntil(5_000) { completed || failures.isNotEmpty() }, "AVAudioPlayer reported the end (main thread: ${NSThread.isMainThread})")
        assertTrue(failures.isEmpty(), "failures: $failures")
        println("iOS playback: 400 ms left at 2x ended after ${started.elapsedNow()}")
        engine.release()
    }

    @Test
    fun anUndecodableFileIsUnsupportedNotACrash() {
        val garbage = tempFile("voice.m4a", ByteArray(256) { it.toByte() })
        val opened = AvPlayerEngines().openNow(garbage, object : PlayerEngineEvents {
            override fun completed() = Unit

            override fun failed(failure: AudioFailure) = Unit
        })
        assertIs<AudioFailure.Unsupported>(assertIs<PlayerEngineOpen.Failed>(opened).failure)
    }

    @Test
    fun theSessionTakesBothCategoriesAndGivesThemBack() {
        val focus = IosAudioFocus()
        val playback = assertNotNull(focus.acquire(AudioPurpose.Playback) { }, "Playback category activated")
        playback.release()
        val recording = focus.acquire(AudioPurpose.Recording) { }
        println("iOS PlayAndRecord activation on this simulator: ${if (recording != null) "granted" else "refused"}")
        recording?.release()
    }

    @Test
    fun withoutAUsageStringTheMicrophoneIsNeverAsked() = runBlocking {
        // The test executable has no NSMicrophoneUsageDescription: iOS would terminate an app that asks,
        // so the permissions layer answers Misconfigured and the recorder reads Unsupported, prompt-free.
        val access = PermissionsMicrophoneAccess(microphonePermissions(object : PlatformContext {}, stapel.runtime.defaultDispatchers()))
        assertEquals(MicPermission.Unsupported, access.status())
        assertEquals(MicPermission.Unsupported, access.request())
    }

    @Test
    fun theDirectoriesAreInTheAppContainer() {
        val dirs = audioDirectories(object : PlatformContext {})
        assertTrue(dirs.recordings.endsWith("/Application Support/stapel-audio"), dirs.recordings)
        assertTrue(dirs.downloads.endsWith("/Caches/stapel-audio"), dirs.downloads)
    }

    /** False for what a backup leaves out: an item marked itself or inside a marked directory, up to [root]. */
    private fun inBackup(path: String, root: String): Boolean = generateSequence(path) { it.substringBeforeLast('/') }.takeWhile { it.startsWith(root) }.none {
        NSURL.fileURLWithPath(it).resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)?.get(NSURLIsExcludedFromBackupKey) == true
    }

    @Test
    fun recordingsStayOutOfTheBackupThoseMadeBeforeAndThoseMadeLater() = runBlocking {
        val manager = NSFileManager.defaultManager
        val root = "${NSHomeDirectory()}/Library/Application Support/stapel-audio"
        manager.removeItemAtPath(root, null)
        try {
            // What an earlier build left: an unmarked root with an account's unsent recording.
            val before = AudioStorage.files(root).folder("account-alice").run { create("voice-1.m4a").also { write(it, byteArrayOf(1)) } }
            assertTrue(inBackup("$root/${before.id}", root), "the test's own premise")
            val recordings = audioStorages(object : PlatformContext {}).recordings
            assertFalse(inBackup(root, root), "the root is in the backup")
            assertFalse(inBackup("$root/${before.id}", root), "a recording made before is in the backup")
            assertEquals(1, recordings.length(before), "the recording is still there")
            val later = recordings.folder("account-bob").run { create("voice-2.m4a").also { write(it, byteArrayOf(1, 2)) } }
            assertFalse(inBackup("$root/${later.id}".substringBeforeLast('/'), root), "an account's folder made later is in the backup")
            assertFalse(inBackup("$root/${later.id}", root), "a recording made later is in the backup")
        } finally {
            manager.removeItemAtPath(root, null)
        }
        Unit
    }

    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    @Test
    fun theSeamPlaysAndOptionallyRecordsOnTheSimulator() {
        val main = newSingleThreadContext("audio-main")
        val io = newSingleThreadContext("audio-io")
        val dispatchers = object : StapelDispatchers {
            override val main = main
            override val default = main
            override val io = io
        }
        val toneFile = tempFile("tone.wav", sineWav(500))
        val recordings = toneFile.substringBeforeLast('/')
        val audio = PlatformAudio(object : PlatformContext {}, FakeAppLifecycle(), systemClock(), SequentialIdGenerator(), dispatchers, storages = AudioStorages(AudioStorage.files(recordings), AudioStorage.files(tempDir())))
        try {
            val player = audio.players.create()
            val tone = AudioSource.Stored(AudioHandle("tone.wav"))
            player.setSpeed(PlaybackSpeed.OneAndHalf)
            player.play(tone)
            assertTrue(spinUntil(5_000) { player.state.value.let { it is PlaybackState.Ended || it is PlaybackState.Failed } }, "state ${player.state.value}")
            if (player.state.value == PlaybackState.Failed(tone, NO_OUTPUT)) {
                println("SKIPPED seam playback: $NO_OUTPUT_REASON")
            } else {
                assertEquals(PlaybackState.Ended(tone, 500.milliseconds), player.state.value)
            }
            player.close()

            if (NSProcessInfo.processInfo.environment["STAPEL_AUDIO_LIVE_MIC"] != "1") {
                println("SKIPPED live recording: set STAPEL_AUDIO_LIVE_MIC=1 (SIMCTL_CHILD_STAPEL_AUDIO_LIVE_MIC=1); a test executable has no NSMicrophoneUsageDescription")
                return
            }
            runBlocking {
                println("iOS live mic: permission ${audio.recorder.permission()}")
                when (val started = audio.recorder.start()) {
                    is StartOutcome.Started -> {
                        spinUntil(800) { false }
                        val outcome = started.recording.stop()
                        println("iOS live mic: $outcome")
                        val recorded = assertIs<RecordingOutcome.Recorded>(outcome).audio
                        val replay = audio.players.create()
                        replay.play(AudioSource.Stored(recorded.handle))
                        spinUntil(5_000) { replay.state.value.let { it is PlaybackState.Ended || it is PlaybackState.Failed } }
                        println("iOS live mic replay: ${replay.state.value}")
                        assertIs<PlaybackState.Ended>(replay.state.value)
                        replay.close()
                    }
                    else -> println("iOS live mic: start answered $started")
                }
            }
        } finally {
            audio.close()
            // The recorder and coordinator close on their context: let it run before the test closes it.
            spinUntil(300) { false }
            main.close()
            io.close()
        }
    }
}
