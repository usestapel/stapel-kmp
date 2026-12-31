package stapel.recorder.testing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import stapel.audio.AudioStorage
import stapel.recorder.FinalizeReason
import stapel.recorder.RecorderAccount
import stapel.recorder.RecorderFailure
import stapel.recorder.RecorderFiles
import stapel.recorder.RecorderInput
import stapel.recorder.RecorderLedger
import stapel.recorder.RecorderSpec
import stapel.recorder.RecorderStart
import stapel.recorder.RecorderState
import stapel.recorder.SourceAvailability
import stapel.recorder.SourceKind
import stapel.recorder.UnavailableRecorder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class FakeRecorderTest {
    private val account = MutableStateFlow<RecorderAccount>(RecorderAccount.SignedIn("alice"))
    private val ledger = RecorderLedger(InMemoryRecorderStore(), RecorderFiles(AudioStorage.memory()) { it }, account)

    @Test
    fun aScriptedSessionEndsInTheOutbox() = runTest {
        val recorder = FakeRecorder(ledger)
        assertIs<RecorderStart.Started>(recorder.start())
        assertEquals(RecorderStart.Refused(RecorderFailure.Busy), recorder.start())
        recorder.session.send(RecorderInput.Prepared)
        recorder.session.stop()
        recorder.session.finalized()
        assertIs<RecorderState.Ready>(recorder.session.state.value)
        assertEquals(listOf("fake-1"), ledger.pending.first().map { it.id })
    }

    @Test
    fun itDoesNotStartForNobody() = runTest {
        account.value = RecorderAccount.SignedOut
        assertEquals(RecorderStart.Refused(RecorderFailure.NoAccount), FakeRecorder(ledger).start(RecorderSpec()))
    }

    @Test
    fun theDefaultRecorderRefusesEverything() = runTest {
        assertEquals(SourceAvailability.NotBuiltYet, UnavailableRecorder.capabilities().availability(SourceKind.Microphone))
        assertEquals(RecorderStart.Refused(RecorderFailure.NotBuiltYet), UnavailableRecorder.start())
    }

    @Test
    fun anUnknownAccountHidesARecordingAndAnotherOneEndsIt() = runTest {
        for (next in listOf(RecorderAccount.SignedOut, RecorderAccount.SignedIn("bob"))) {
            val recorder = FakeRecorder().apply { owner = "alice" }
            recorder.start()
            recorder.session.send(RecorderInput.Prepared)
            recorder.follow(RecorderAccount.Unknown)
            assertEquals(null, recorder.active.value)
            assertIs<RecorderState.Recording>(recorder.session.state.value)
            recorder.follow(RecorderAccount.SignedIn("ALICE"))
            assertEquals(recorder.session, recorder.active.value)
            recorder.follow(RecorderAccount.Unknown)
            recorder.follow(next)
            assertEquals(null, recorder.active.value)
            assertEquals(FinalizeReason.AccountChanged, assertIs<RecorderState.Finalizing>(recorder.session.state.value).reason)
        }
    }
}
