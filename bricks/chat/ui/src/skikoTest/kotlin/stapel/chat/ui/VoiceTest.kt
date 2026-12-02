package stapel.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import stapel.audio.AudioFailure
import stapel.audio.AudioRecorder
import stapel.audio.Interruption
import stapel.audio.MicPermission
import stapel.audio.RecordingOutcome
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadViewState
import stapel.ui.StapelInput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class VoiceTest {
    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.node(tag: String): SemanticsNodeInteraction = onNodeWithTag(tag, useUnmergedTree = true)

    private class Screen(val intents: Events<ThreadIntent>, audio: ChatAudio) {
        lateinit var harness: Harness
        var state by mutableStateOf(thread().copy(canRecord = true))
        var audio by mutableStateOf(audio)
        var direction by mutableStateOf(LayoutDirection.Ltr)

        fun sent() = intents.all.filterIsInstance<ThreadIntent.SendVoice>()

        fun staged() = intents.all.filterIsInstance<ThreadIntent.StageVoice>()
    }

    private fun ComposeUiTest.screen(audio: ChatAudio, state: ThreadViewState? = null): Screen {
        val intents = Events<ThreadIntent>()
        val screen = Screen(intents, audio)
        if (state != null) screen.state = state
        screen.harness = harness {
            CompositionLocalProvider(LocalChatAudio provides screen.audio, LocalLayoutDirection provides screen.direction) {
                ThreadScreen(screen.state, intents.sink, {})
            }
        }
        waitForIdle()
        return screen
    }

    private fun ComposeUiTest.press() {
        node(ChatTestTags.MIC).performTouchInput { down(center) }
        waitForIdle()
    }

    private fun ComposeUiTest.drag(dxDp: Float, dyDp: Float) {
        node(ChatTestTags.MIC).performTouchInput { moveBy(Offset(dxDp.dp.toPx(), dyDp.dp.toPx())) }
        waitForIdle()
    }

    private fun ComposeUiTest.lift() {
        node(ChatTestTags.MIC).performTouchInput { up() }
        waitForIdle()
    }

    @Test
    fun theVoiceButtonNeedsARecorderAPresenterThatCanSendAndAnEmptyComposer() = runComposeUiTest {
        val s = screen(ChatAudio.None)
        assertFalse(exists(ChatTestTags.MIC), "no recorder, no voice button")
        val withRecorder = s
        s.audio = ChatAudio(recorder = FakeRecorder())
        s.state = thread().copy(canRecord = false)
        waitForIdle()
        assertFalse(exists(ChatTestTags.MIC), "a presenter that cannot send voice: no voice button")
        withRecorder.state = thread().copy(canRecord = true)
        waitForIdle()
        assertTrue(exists(ChatTestTags.MIC))
        withRecorder.state = thread().copy(canRecord = true, composer = "typing")
        waitForIdle()
        assertFalse(exists(ChatTestTags.MIC), "the send button takes the place while there is text")
        assertTrue(exists(ChatTestTags.SEND))
        assertTrue(s.intents.all.none { it is ThreadIntent.SendVoice || it is ThreadIntent.StageVoice })
    }

    @Test
    fun aRecorderThatIsNotAvailableOffersNoVoiceButton() = runComposeUiTest {
        screen(ChatAudio(recorder = AudioRecorder.None))
        assertFalse(exists(ChatTestTags.MIC))
    }

    @Test
    fun pressAndReleaseSends() = runComposeUiTest {
        val recorder = FakeRecorder()
        val s = screen(ChatAudio(recorder = recorder))
        press()
        assertTrue(exists(ChatTestTags.RECORDING), "recording starts on touch down, no hold delay")
        assertTrue(exists(ChatTestTags.LOCK_BADGE))
        recorder.last.tick(4_210.milliseconds)
        waitForIdle()
        assertTrue(onAllNodes(hasText("0:04,21"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(), "the timer runs from the recording's elapsed time")
        lift()
        assertEquals(1, s.sent().size)
        assertEquals(1, recorder.last.stops)
        assertFalse(exists(ChatTestTags.RECORDING))
    }

    @Test
    fun aSlideTowardTheStartCancelsAndStaysCancelled() = runComposeUiTest {
        val recorder = FakeRecorder()
        val s = screen(ChatAudio(recorder = recorder))
        press()
        drag(-100f, 0f)
        drag(100f, 0f)
        lift()
        assertEquals(0, s.sent().size, "returning the finger does not undo the cancel")
        assertEquals(1, recorder.last.cancels)
        assertEquals(0, recorder.last.stops)
    }

    @Test
    fun aShortSlideStillSends() = runComposeUiTest {
        val recorder = FakeRecorder()
        val s = screen(ChatAudio(recorder = recorder))
        press()
        drag(-60f, 0f)
        lift()
        assertEquals(1, s.sent().size)
    }

    @Test
    fun inRightToLeftTheCancelSlideIsMirrored() = runComposeUiTest {
        val recorder = FakeRecorder()
        val s = screen(ChatAudio(recorder = recorder))
        s.direction = LayoutDirection.Rtl
        waitForIdle()
        press()
        drag(-100f, 0f)
        lift()
        assertEquals(1, s.sent().size, "toward the end (left in right to left) does not cancel")
        press()
        drag(100f, 0f)
        lift()
        assertEquals(1, s.sent().size, "toward the start (right in right to left) cancels")
        assertEquals(1, recorder.last.cancels)
    }

    @Test
    fun aSlideUpLocksAndTheButtonThenSends() = runComposeUiTest {
        val recorder = FakeRecorder()
        val s = screen(ChatAudio(recorder = recorder))
        press()
        drag(0f, -90f)
        assertTrue(exists(ChatTestTags.RECORDING_CANCEL), "locked: Cancel replaces the hint")
        assertFalse(exists(ChatTestTags.LOCK_BADGE))
        lift()
        assertEquals(0, s.sent().size, "lifting the finger of a locked recording does not send")
        assertTrue(exists(ChatTestTags.RECORDING))
        node(ChatTestTags.MIC).performClick()
        waitForIdle()
        assertEquals(1, s.sent().size)
        assertFalse(exists(ChatTestTags.RECORDING))
    }

    @Test
    fun aLockedRecordingIsDiscardedByCancel() = runComposeUiTest {
        val recorder = FakeRecorder()
        val s = screen(ChatAudio(recorder = recorder))
        press()
        drag(0f, -90f)
        lift()
        node(ChatTestTags.RECORDING_CANCEL).performClick()
        waitForIdle()
        assertEquals(0, s.sent().size)
        assertEquals(1, recorder.last.cancels)
        assertFalse(exists(ChatTestTags.RECORDING))
    }

    @Test
    fun aTooShortPressSendsNothingAndSaysHoldToRecord() = runComposeUiTest {
        val recorder = FakeRecorder(outcome = { RecordingOutcome.TooShort(120.milliseconds) })
        val s = screen(ChatAudio(recorder = recorder))
        press()
        lift()
        assertEquals(0, s.sent().size)
        assertTrue(exists(ChatTestTags.VOICE_HINT))
        assertTrue(onAllNodes(hasText("Hold to record"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun aPermissionThatCanBeAskedIsAskedAndNothingStarts() = runComposeUiTest {
        val recorder = FakeRecorder(MicPermission.CanAsk, grantOnRequest = true)
        val s = screen(ChatAudio(recorder = recorder))
        press()
        lift()
        assertEquals(1, recorder.requests, "the system prompt is shown")
        assertTrue(recorder.recordings.isEmpty(), "and nothing records even when allowed: the person presses again")
        assertFalse(exists(ChatTestTags.RECORDING))
        assertEquals(0, s.sent().size)
        press()
        lift()
        assertEquals(1, recorder.requests, "allowed now: no second prompt")
        assertEquals(1, s.sent().size, "the second press records")
    }

    @Test
    fun aPermanentRefusalExplainsAndOffersTheSettings() = runComposeUiTest {
        var opened = 0
        val recorder = FakeRecorder(MicPermission.DeniedPermanently)
        screen(ChatAudio(recorder = recorder, onOpenSettings = { opened++ }))
        press()
        lift()
        assertEquals(0, recorder.requests)
        assertTrue(exists(ChatTestTags.VOICE_HINT))
        node(ChatTestTags.VOICE_SETTINGS).performClick()
        waitForIdle()
        assertEquals(1, opened)
    }

    @Test
    fun theComposerRowKeepsItsHeightIdleRecordingAndLocked() = runComposeUiTest {
        screen(ChatAudio(recorder = FakeRecorder()))
        fun height() = node(ChatTestTags.COMPOSER_ROW).getBoundsInRoot().let { it.bottom - it.top }
        val idle = height()
        press()
        val recording = height()
        drag(-40f, 0f)
        val sliding = height()
        drag(40f, -90f)
        val locked = height()
        assertEquals(listOf(idle, idle, idle), listOf(recording, sliding, locked))
        assertTrue(idle >= ComposerMetrics.Height, "the row is at least the pill's height")
    }

    @Test
    fun anInterruptedRecordingBecomesADraftAndIsNeverSent() = runComposeUiTest {
        val recorder = FakeRecorder()
        val s = screen(ChatAudio(recorder = recorder))
        press()
        recorder.last.interrupt(Interruption.Background)
        waitForIdle()
        lift()
        assertEquals(0, s.sent().size)
        assertEquals(1, s.staged().size)
        assertFalse(exists(ChatTestTags.RECORDING))
    }

    @Test
    fun theChatsLimitEndsTheRecordingAsADraft() = runComposeUiTest {
        val recorder = FakeRecorder()
        val s = screen(ChatAudio(recorder = recorder, maxDuration = 2.seconds))
        press()
        drag(0f, -90f)
        lift()
        recorder.last.tick(2.seconds)
        waitForIdle()
        assertEquals(1, recorder.last.stops)
        assertEquals(1, s.staged().size)
        assertEquals(0, s.sent().size)
    }

    @Test
    fun aDraftCoversTheComposerAndIsSentOrDiscarded() = runComposeUiTest {
        val s = screen(ChatAudio(recorder = FakeRecorder(), players = FakePlayers()))
        val draft = fakeAudio()
        s.state = s.state.copy(voiceDraft = draft)
        waitForIdle()
        assertTrue(exists(ChatTestTags.VOICE_DRAFT))
        assertTrue(exists(ChatTestTags.voice(DRAFT_VOICE_ID)), "the draft plays like a message")
        node(ChatTestTags.VOICE_DRAFT_DISCARD).performClick()
        node(ChatTestTags.MIC).performClick()
        waitForIdle()
        assertEquals(listOf<ThreadIntent>(ThreadIntent.DiscardVoiceDraft, ThreadIntent.SendVoiceDraft), s.intents.all.filter { it !is ThreadIntent.Viewed })
    }

    @Test
    fun underAPointerAClickStartsALockedRecording() = runComposeUiTest {
        val recorder = FakeRecorder()
        val s = screen(ChatAudio(recorder = recorder))
        s.harness.input = StapelInput.Pointer
        waitForIdle()
        node(ChatTestTags.MIC).performClick()
        waitForIdle()
        assertTrue(exists(ChatTestTags.RECORDING_CANCEL), "locked: no press-and-hold under a pointer")
        assertEquals(0, s.sent().size)
        node(ChatTestTags.MIC).performClick()
        waitForIdle()
        assertEquals(1, s.sent().size)
    }

    private fun voice(n: Int) = AttachmentResponse(key = "audio/h$n", type = "audio", href = "https://cdn.test/v$n.m4a", durationMs = 10_000)

    private fun twoVoices(): ThreadViewState = thread(
        messages = listOf(message(1, ANA, "").copy(attachments = listOf(voice(1))), message(2, ME, "").copy(attachments = listOf(voice(2)))),
    )

    @Test
    fun oneVoiceAtATimeShowsTheOtherPaused() = runComposeUiTest {
        val s = screen(ChatAudio(players = FakePlayers()), twoVoices())
        val a = ChatTestTags.voicePlay("m:m1#0")
        val b = ChatTestTags.voicePlay("m:m2#0")
        node(a).performClick()
        waitForIdle()
        node(a).assert(hasContentDescription("Pause"))
        node(b).performClick()
        waitForIdle()
        node(b).assert(hasContentDescription("Pause"))
        node(a).assert(hasContentDescription("Play voice message"))
        assertTrue(s.intents.all.none { it is ThreadIntent.SendVoice })
    }

    @Test
    fun theServerDurationShowsBeforeAnythingPlaysAndFailuresSayWhy() = runComposeUiTest {
        val players = FakePlayers(
            failing = mapOf(
                "https://cdn.test/v1.m4a" to AudioFailure.Unsupported("m4a on the desktop"),
                "https://cdn.test/v2.m4a" to AudioFailure.Http(404),
            ),
        )
        screen(ChatAudio(players = players), twoVoices())
        node(ChatTestTags.voiceTime("m:m1#0")).assert(androidx.compose.ui.test.hasText("0:10"))
        node(ChatTestTags.voicePlay("m:m1#0")).performClick()
        node(ChatTestTags.voicePlay("m:m2#0")).performClick()
        waitForIdle()
        assertTrue(onAllNodes(hasText("This device cannot play this format"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        node(ChatTestTags.voicePlay("m:m2#0")).assert(hasContentDescription("Load again"))
        assertTrue(onAllNodes(hasText("Could not load"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun theSpeedStepIsOfferedOnlyWhereThePlatformCanChangeIt() = runComposeUiTest {
        val slow = FakePlayers(speedSupported = false)
        val s = screen(ChatAudio(players = slow), twoVoices())
        node(ChatTestTags.voicePlay("m:m1#0")).performClick()
        waitForIdle()
        assertFalse(exists(ChatTestTags.voiceSpeed("m:m1#0")))
        val fast = FakePlayers(speedSupported = true)
        s.audio = ChatAudio(players = fast)
        waitForIdle()
        node(ChatTestTags.voicePlay("m:m1#0")).performClick()
        waitForIdle()
        node(ChatTestTags.voiceSpeed("m:m1#0")).performClick()
        waitForIdle()
        node(ChatTestTags.voiceSpeed("m:m1#0")).assert(hasText("1.5×"))
        assertTrue(s.intents.all.none { it is ThreadIntent.SendVoice || it is ThreadIntent.StageVoice })
        val progress = node(ChatTestTags.voiceWave("m:m1#0")).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0f, progress.current)
    }
}
