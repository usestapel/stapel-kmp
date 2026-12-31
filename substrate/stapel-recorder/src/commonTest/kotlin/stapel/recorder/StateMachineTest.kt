package stapel.recorder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class StateMachineTest {
    private val done = FinishedRecording("r", "a", emptyList(), 5.seconds, Instant.fromEpochMilliseconds(0), null, emptyList())
    private val call = RecordingInterruption.Call
    private val fail = RecorderFailure.Busy

    private val idle = RecorderState.Idle
    private val preparing = RecorderState.Preparing
    private val recording = RecorderState.Recording(5.seconds)
    private val paused = RecorderState.Paused(PausedBy.Person, 5.seconds)
    private val interrupted = RecorderState.Interrupted(call, 5.seconds)
    private val resumable = interrupted.copy(canResume = true)
    private val finalizing = RecorderState.Finalizing(FinalizeReason.Stopped, 5.seconds)
    private val full = RecorderState.Finalizing(FinalizeReason.DiskFull, 5.seconds)
    private val ready = RecorderState.Ready(done)
    private val failed = RecorderState.Failed(fail)
    private val broken = RecorderState.Failed(fail, kept = 5.seconds)
    private val pausedAway = interrupted.copy(pausedBy = PausedBy.Person)

    private val inputs = listOf(
        RecorderInput.Start, RecorderInput.Prepared, RecorderInput.Progress(5.seconds), RecorderInput.Pause(PausedBy.Person),
        RecorderInput.Resume, RecorderInput.Interrupt(call), RecorderInput.CanResume, RecorderInput.Stop, RecorderInput.Finish(FinalizeReason.DiskFull),
        RecorderInput.Finalized(done), RecorderInput.Fail(fail), RecorderInput.Cancel, RecorderInput.Reset,
    )

    private fun running(vararg own: Pair<RecorderInput, RecorderState>): Map<RecorderInput, RecorderState> = mapOf(
        RecorderInput.Stop to finalizing,
        RecorderInput.Finish(FinalizeReason.DiskFull) to full,
        RecorderInput.Fail(fail) to broken,
        RecorderInput.Cancel to idle,
    ) + own

    /** Every legal move; whatever a state does not list here is refused. */
    private val table: Map<RecorderState, Map<RecorderInput, RecorderState>> = mapOf(
        idle to mapOf(RecorderInput.Start to preparing),
        preparing to mapOf(
            RecorderInput.Prepared to RecorderState.Recording(Duration.ZERO),
            RecorderInput.Fail(fail) to failed,
            RecorderInput.Cancel to idle,
        ),
        recording to running(
            RecorderInput.Progress(5.seconds) to recording,
            RecorderInput.Pause(PausedBy.Person) to paused,
            RecorderInput.Interrupt(call) to interrupted,
        ),
        paused to running(RecorderInput.Resume to recording, RecorderInput.Interrupt(call) to pausedAway),
        pausedAway to running(RecorderInput.CanResume to paused, RecorderInput.Interrupt(call) to pausedAway),
        interrupted to running(RecorderInput.CanResume to resumable, RecorderInput.Interrupt(call) to interrupted),
        resumable to running(
            RecorderInput.CanResume to resumable,
            RecorderInput.Interrupt(call) to interrupted,
            RecorderInput.Resume to recording,
        ),
        finalizing to mapOf(RecorderInput.Finalized(done) to ready, RecorderInput.Fail(fail) to broken),
        ready to mapOf(RecorderInput.Reset to idle),
        failed to mapOf(RecorderInput.Reset to idle),
        broken to mapOf(RecorderInput.Reset to idle),
    )

    @Test
    fun everyStateAndInputIsEitherNamedOrRefused() {
        for ((state, legal) in table) {
            for (input in inputs) {
                val to = legal[input]
                val expected = if (to == null) RecorderTransition.Refused(state, input) else RecorderTransition.Moved(to)
                assertEquals(expected, reduceRecorder(state, input), "$state + $input")
            }
        }
    }

    @Test
    fun aFailureSaysWhatIsKept() {
        assertEquals(RecorderTransition.Moved(RecorderState.Failed(fail, 3.seconds)), reduceRecorder(recording, RecorderInput.Fail(fail, 3.seconds)))
        val deleted = RecorderFailure.Discarded
        assertEquals(RecorderTransition.Moved(RecorderState.Failed(deleted)), reduceRecorder(finalizing, RecorderInput.Fail(deleted)))
    }
}
