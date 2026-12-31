package stapel.audio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import stapel.audio.engine.AudioPurpose
import stapel.runtime.AppPhase
import stapel.testing.FakeAppLifecycle
import stapel.testing.SequentialIdGenerator
import stapel.testing.virtualTimeClock
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class RecorderTest {
    private class Rig(scope: TestScope, config: RecorderConfig = RecorderConfig(), engine: FakeRecorderEngine = FakeRecorderEngine(), ioApart: Boolean = false, phase: AppPhase = AppPhase.Foreground) : TestRig {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        private val io = if (ioApart) StandardTestDispatcher(scope.testScheduler) else dispatcher
        val engine = engine
        val microphone = FakeMicrophone()
        val focus = FakeFocus()
        val lifecycle = FakeAppLifecycle(phase)
        val storage = testStorage().also { engine.storage = it }
        val coordinator = AudioCoordinator(focus, lifecycle, dispatcher)
        private val virtual = scope.virtualTimeClock()

        /** How far the wall clock was set ahead of the timers. */
        var ahead: Duration = Duration.ZERO
        private val clock = object : Clock {
            override fun now(): Instant = virtual.now() + ahead
        }
        val recorder = EngineAudioRecorder(engine, microphone, coordinator, storage, clock, SequentialIdGenerator(), io, config)
        val players = EngineAudioPlayers(FakePlayerFactory(), FakeFetcher(emptyMap()), coordinator, dispatcher, storage)
        private val created = mutableListOf<AudioPlayer>()

        fun player(): AudioPlayer = players.create().also { created += it }

        override fun close() {
            created.forEach { it.close() }
            recorder.close()
            coordinator.close()
        }
    }

    private suspend fun Rig.started(): ActiveRecording = assertIs<StartOutcome.Started>(recorder.start()).recording

    @Test
    fun withoutPermissionNothingOpens() = audioTest({ Rig(it) }) { rig ->
        rig.microphone.permission = MicPermission.DeniedPermanently
        assertEquals(StartOutcome.NeedsPermission(MicPermission.DeniedPermanently), rig.recorder.start())
        rig.microphone.permission = MicPermission.CanAsk
        assertEquals(StartOutcome.NeedsPermission(MicPermission.CanAsk), rig.recorder.start())
        assertEquals(0, rig.microphone.requests, "start never prompts")
        assertTrue(rig.engine.calls.isEmpty())
        assertTrue(rig.focus.log.isEmpty())
    }

    @Test
    fun theLevelIsSampledEveryHundredMillisecondsOnTheInjectedClock() = audioTest({ Rig(it) }) { rig ->
        rig.engine.levels.addAll(listOf(0.1f, 0.5f, 2f, Float.NaN, -1f, 0.3f, 0.3f, 0.2f, 0.9f, 0.4f))
        val recording = rig.started()
        assertEquals(AudioPurpose.Recording, rig.focus.held)
        advanceTimeBy(99.milliseconds)
        runCurrent()
        assertEquals(RecordingState.Running(0.milliseconds, 0f, 0), recording.state.value, "no sample before 100 ms")
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(RecordingState.Running(100.milliseconds, 0.1f, 1), recording.state.value)
        advanceTimeBy(900.milliseconds)
        runCurrent()
        assertEquals(RecordingState.Running(1.seconds, 0.4f, 10), recording.state.value)
        val audio = assertIs<RecordingOutcome.Recorded>(recording.stop()).audio
        assertEquals(listOf(0.1f, 0.5f, 1f, 0f, 0f, 0.3f, 0.3f, 0.2f, 0.9f, 0.4f), audio.levels, "levels clamped to 0..1, NaN as 0")
        assertEquals(100.milliseconds, audio.levelInterval)
        assertEquals(1.seconds, audio.duration)
    }

    @Test
    fun aStoppedRecordingIsAnUploadableFile() = audioTest({ Rig(it) }) { rig ->
        val recording = rig.started()
        advanceTimeBy(1500.milliseconds)
        val outcome = recording.stop()
        val audio = assertIs<RecordingOutcome.Recorded>(outcome).audio
        assertEquals(RecordingState.Ended(outcome, EndCause.Stopped), recording.state.value)
        assertEquals(listOf("start", "stop"), rig.engine.calls)
        assertTrue(rig.storage.exists(audio.handle))
        assertEquals(AudioHandle("rec/voice-00000000-0000-4000-8000-000000000001.m4a"), audio.handle)
        assertEquals(1500.milliseconds, audio.duration)
        val part = assertNotNull(audio.asFilePart())
        assertEquals("voice-00000000-0000-4000-8000-000000000001.m4a", part.fileName)
        assertEquals("audio/mp4", part.contentType)
        assertEquals(rig.engine.content.size.toLong(), part.size)
        assertContentEquals(rig.engine.content, part.open().buffered().use { it.readByteArray() }, "the part streams the recorded file")
        assertNull(rig.focus.held, "the session is given back")
        assertEquals(listOf("acquire Recording", "release Recording"), rig.focus.log)
        assertTrue(audio.delete())
        assertFalse(rig.storage.exists(audio.handle))
    }

    /** The storage given to startIn makes the item, says where it is, and is the one the recording is deleted through. */
    @Test
    fun aRecordingStartedInAPartLiesThereAndIsDeletedThroughIt() = audioTest({ Rig(it) }) { rig ->
        val deleted = mutableListOf<AudioHandle>()
        val inner = rig.storage.folder("part")
        val part = object : AudioStorage by inner {
            override suspend fun delete(handle: AudioHandle): Boolean {
                deleted += handle
                return inner.delete(handle)
            }
        }
        val recording = assertIs<StartOutcome.Started>(rig.recorder.startIn(part)).recording
        advanceTimeBy(1.seconds)
        val audio = assertIs<RecordingOutcome.Recorded>(recording.stop()).audio
        assertEquals(listOf(audio.handle), inner.items(), "recorded outside the part")
        assertEquals(emptyList(), rig.storage.items())
        assertEquals(listOf("part"), rig.storage.folders())
        assertTrue(audio.delete())
        assertEquals(listOf(audio.handle), deleted)
        val next = assertIs<StartOutcome.Started>(rig.recorder.start()).recording
        advanceTimeBy(1.seconds)
        val plain = assertIs<RecordingOutcome.Recorded>(next.stop()).audio
        assertEquals(listOf(plain.handle), rig.storage.items(), "start() records into the recorder's own storage")
    }

    @Test
    fun underThreeHundredMillisecondsIsTooShortAndLeavesNoFile() = audioTest({ Rig(it) }) { rig ->
        val recording = rig.started()
        advanceTimeBy(299.milliseconds)
        assertEquals(RecordingOutcome.TooShort(299.milliseconds), recording.stop())
        assertEquals(listOf("start", "abort"), rig.engine.calls)
        assertFalse(rig.storage.exists(rig.engine.path!!), "the too-short file is deleted")
        assertNull(rig.focus.held)
    }

    @Test
    fun exactlyThreeHundredMillisecondsIsKept() = audioTest({ Rig(it) }) { rig ->
        val recording = rig.started()
        advanceTimeBy(300.milliseconds)
        assertIs<RecordingOutcome.Recorded>(recording.stop())
    }

    @Test
    fun cancelDeletesTheFile() = audioTest({ Rig(it) }) { rig ->
        val recording = rig.started()
        advanceTimeBy(2.seconds)
        val path = rig.engine.path!!
        assertTrue(rig.storage.exists(path))
        recording.cancel()
        assertFalse(rig.storage.exists(path))
        assertEquals(RecordingState.Ended(RecordingOutcome.Discarded, EndCause.Cancelled), recording.state.value)
        assertEquals(listOf("start", "abort"), rig.engine.calls)
        assertNull(rig.focus.held)
    }

    @Test
    fun anInterruptionFinishesAndKeepsTheRecording() = audioTest({ Rig(it) }) { rig ->
        val recording = rig.started()
        advanceTimeBy(800.milliseconds)
        rig.focus.lose(Interruption.FocusLost)
        runCurrent()
        val ended = assertIs<RecordingState.Ended>(recording.state.value)
        assertEquals(EndCause.Interrupted(Interruption.FocusLost), ended.cause)
        val audio = assertIs<RecordingOutcome.Recorded>(ended.outcome).audio
        assertEquals(800.milliseconds, audio.duration)
        assertTrue(rig.storage.exists(audio.handle))
        assertEquals(ended.outcome, recording.stop(), "a later stop answers the same outcome")
        recording.cancel()
        assertFalse(rig.storage.exists(audio.handle), "cancel after an interruption still deletes the file")
        assertEquals(RecordingState.Ended(RecordingOutcome.Discarded, EndCause.Cancelled), recording.state.value)
    }

    @Test
    fun goingToTheBackgroundFinishesTheRecording() = audioTest({ Rig(it) }) { rig ->
        runCurrent()
        val recording = rig.started()
        advanceTimeBy(100.milliseconds)
        runCurrent()
        rig.lifecycle.set(AppPhase.Background)
        runCurrent()
        val ended = assertIs<RecordingState.Ended>(recording.state.value)
        assertEquals(EndCause.Interrupted(Interruption.Background), ended.cause)
        assertEquals(RecordingOutcome.TooShort(100.milliseconds), ended.outcome, "too short stays too short")
    }

    private val leftBeforeItBegan = RecordingState.Ended(RecordingOutcome.Discarded, EndCause.Interrupted(Interruption.Background))

    @Test
    fun aStartAnsweredInTheBackgroundOpensNoMicrophone() = audioTest({ Rig(it) }) { rig ->
        runCurrent()
        rig.lifecycle.set(AppPhase.Background)
        runCurrent()
        val left = rig.started()
        assertEquals(emptyList(), rig.engine.calls, "the microphone opens out of sight")
        assertEquals(emptyList(), rig.focus.log)
        assertEquals(leftBeforeItBegan, left.state.value)
        assertEquals(RecordingOutcome.Discarded, left.stop())
        left.cancel()
        rig.lifecycle.set(AppPhase.Foreground)
        val next = rig.started()
        assertEquals(listOf("start"), rig.engine.calls, "back in the app the next one records at once")
        next.cancel()
    }

    @Test
    fun anAppLeftWhileTheMicrophoneOpensKeepsNothing() = audioTest({ Rig(it, ioApart = true) }) { rig ->
        runCurrent()
        val opened = CompletableDeferred<Unit>()
        rig.engine.opening = opened
        val answer = async { rig.recorder.start() }
        runCurrent()
        rig.lifecycle.set(AppPhase.Background)
        runCurrent()
        opened.complete(Unit)
        runCurrent()
        val left = assertIs<StartOutcome.Started>(answer.await()).recording
        assertEquals(listOf("start", "abort"), rig.engine.calls, "the microphone is closed")
        assertEquals(leftBeforeItBegan, left.state.value, "nothing was said yet")
        assertNull(rig.focus.held)
    }

    @Test
    fun aBackgroundNobodyReportedRefusesNothing() = audioTest({ Rig(it, phase = AppPhase.Background) }) { rig ->
        runCurrent()
        val recording = rig.started()
        runCurrent()
        assertEquals(listOf("start"), rig.engine.calls, "a phase nobody reported refuses the start")
        assertIs<RecordingState.Running>(recording.state.value)
        advanceTimeBy(1.seconds)
        rig.lifecycle.set(AppPhase.Foreground)
        runCurrent()
        assertIs<RecordingState.Running>(recording.state.value)
        rig.lifecycle.set(AppPhase.Background)
        runCurrent()
        assertEquals(EndCause.Interrupted(Interruption.Background), assertIs<RecordingState.Ended>(recording.state.value).cause)
    }

    @Test
    fun theTimeLimitEndsTheRecording() = audioTest({ Rig(it, RecorderConfig(maxDuration = 2.seconds)) }) { rig ->
        val recording = rig.started()
        advanceTimeBy(2.seconds)
        runCurrent()
        val ended = assertIs<RecordingState.Ended>(recording.state.value)
        assertEquals(EndCause.MaxDuration, ended.cause)
        assertEquals(2.seconds, assertIs<RecordingOutcome.Recorded>(ended.outcome).audio.duration)
    }

    @Test
    fun aClockSetWhileRecordingNeitherEndsItNorChangesItsLength() = audioTest({ Rig(it) }) { rig ->
        for (by in listOf(2.days, -(2.days))) {
            val recording = rig.started()
            advanceTimeBy(1.seconds)
            rig.ahead += by
            advanceTimeBy(1.seconds)
            runCurrent()
            assertIs<RecordingState.Running>(recording.state.value, "a changed clock ended the recording")
            val audio = assertIs<RecordingOutcome.Recorded>(recording.stop(), "a changed clock made it too short").audio
            assertEquals(2.seconds, audio.duration)
        }
    }

    @Test
    fun theLevelTraceStaysBoundedOverALongRecording() = audioTest({ Rig(it, RecorderConfig(levelCapacity = 8, maxDuration = null)) }) { rig ->
        val recording = rig.started()
        advanceTimeBy(60.seconds)
        runCurrent()
        val audio = assertIs<RecordingOutcome.Recorded>(recording.stop()).audio
        assertTrue(audio.levels.size in 4..8, "600 samples held in ${audio.levels.size} values")
        assertEquals(12_800.milliseconds, audio.levelInterval, "100 ms doubled seven times: 600 samples over 8 slots")
        assertTrue(audio.levelInterval * audio.levels.size >= 60.seconds, "the trace covers the whole recording")
    }

    @Test
    fun oneRecordingAtATime() = audioTest({ Rig(it) }) { rig ->
        val recording = rig.started()
        assertEquals(StartOutcome.Busy, rig.recorder.start())
        advanceTimeBy(1.seconds)
        assertIs<RecordingOutcome.Recorded>(recording.stop())
        val second = rig.started()
        second.cancel()
    }

    @Test
    fun aFailedStartLeavesNothingBehind() = audioTest({ Rig(it, engine = FakeRecorderEngine(startFailure = AudioFailure.NoInput)) }) { rig ->
        assertEquals(StartOutcome.Failed(AudioFailure.NoInput), rig.recorder.start())
        assertEquals(listOf("start", "abort"), rig.engine.calls)
        assertFalse(rig.storage.exists(rig.engine.path!!))
        assertNull(rig.focus.held)
    }

    @Test
    fun aRefusedSessionIsBusy() = audioTest({ Rig(it) }) { rig ->
        rig.focus.refuse = true
        assertEquals(StartOutcome.Failed(AudioFailure.Busy), rig.recorder.start())
        assertTrue(rig.engine.calls.isEmpty())
    }

    @Test
    fun anUnusableFileIsAFailureAndDeleted() = audioTest({ Rig(it, engine = FakeRecorderEngine(stopSucceeds = false)) }) { rig ->
        val recording = rig.started()
        advanceTimeBy(1.seconds)
        assertIs<RecordingOutcome.Failed>(recording.stop())
        assertFalse(rig.storage.exists(rig.engine.path!!))
    }

    @Test
    fun recordingPausesThePlayerAndHoldsPlaybackOff() = audioTest({ Rig(it) }) { rig ->
        val file = rig.storage.seeded("message.m4a", byteArrayOf(1, 2, 3))
        val player = rig.player()
        player.play(AudioSource.Stored(file))
        runCurrent()
        assertIs<PlaybackState.Playing>(player.state.value)
        val recording = rig.started()
        assertIs<PlaybackState.Paused>(player.state.value, "a recording pauses the sounding player")
        player.play(AudioSource.Stored(file))
        runCurrent()
        assertIs<PlaybackState.Paused>(player.state.value, "no playback while recording")
        assertEquals(AudioPurpose.Recording, rig.focus.held)
        advanceTimeBy(1.seconds)
        recording.cancel()
        player.play(AudioSource.Stored(file))
        runCurrent()
        assertIs<PlaybackState.Playing>(player.state.value)
        player.close()
        runCurrent()
    }

    @Test
    fun noneIsNotAvailable() = runTest {
        assertFalse(AudioRecorder.None.available)
        assertNull(AudioRecorder.None.format)
        assertEquals(MicPermission.Unsupported, AudioRecorder.None.permission())
        assertEquals(MicPermission.Unsupported, AudioRecorder.None.requestPermission())
        assertIs<StartOutcome.Failed>(AudioRecorder.None.start())
    }

    @Test
    fun aCallerGoneWhileTheMicrophoneOpensLeavesNoRecording() = audioTest({ Rig(it, ioApart = true) }) { rig ->
        val opened = CompletableDeferred<Unit>()
        rig.engine.opening = opened
        val caller = launch { rig.recorder.start() }
        runCurrent()
        assertEquals(listOf("start"), rig.engine.calls)
        caller.cancel()
        runCurrent()
        opened.complete(Unit)
        runCurrent()
        assertTrue(caller.isCompleted)
        assertEquals(listOf("start", "abort"), rig.engine.calls, "the microphone is closed")
        assertFalse(rig.storage.exists(rig.engine.path!!))
        assertNull(rig.focus.held)
        rig.engine.opening = null
        rig.started()
    }

    @Test
    fun aCallerGoneWhileTheMicrophoneOpensOnTheSameThreadLeavesNoRecordingEither() = audioTest({ Rig(it, ioApart = false) }) { rig ->
        val opened = CompletableDeferred<Unit>()
        rig.engine.opening = opened
        val caller = launch { rig.recorder.start() }
        runCurrent()
        assertEquals(listOf("start"), rig.engine.calls)
        caller.cancel()
        runCurrent()
        opened.complete(Unit)
        runCurrent()
        assertTrue(caller.isCompleted)
        assertEquals(listOf("start", "abort"), rig.engine.calls, "the microphone is closed")
        assertFalse(rig.storage.exists(rig.engine.path!!))
        assertNull(rig.focus.held)
        rig.engine.opening = null
        rig.started()
    }
}
