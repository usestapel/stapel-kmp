package stapel.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.chat.model.Activity
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadViewState
import stapel.realtime.RealtimeDegradation
import stapel.realtime.RealtimeState
import stapel.realtime.StreamState
import stapel.realtime.StreamStatus
import stapel.ui.skin.AvatarSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** What the header says changes; what the person is doing below it goes on. */
@OptIn(ExperimentalTestApi::class)
class ThreadStaysComposedTest {
    private val open = thread().copy(canRecord = true)
    private val silent = RealtimeState(degradation = RealtimeDegradation(RealtimeDegradation.Kind.NeverConnected, NOW, 3))

    private fun ThreadViewState.stream(state: StreamState, realtime: RealtimeState = RealtimeState()) =
        copy(thread = thread.copy(stream = StreamStatus("s", state)), realtime = realtime)

    /** Every line the header has, each reached from another one and left again. */
    private val said: List<Pair<String, ThreadViewState>> = listOf(
        "reconnecting" to open.stream(StreamState.Reconnecting),
        "live updates do not work" to open.stream(StreamState.Reconnecting, silent),
        "connecting" to open.stream(StreamState.Connecting),
        "live updates do not work, again" to open.stream(StreamState.Connecting, silent),
        "present" to open,
        "typing" to open.copy(thread = open.thread.copy(activity = listOf(Activity(ANA, "typing", NOW + 1.minutes)))),
        "present, after typing" to open,
        "catching up" to open.stream(StreamState.Replaying),
        "live" to open,
    )

    private class Screen(val recorder: FakeRecorder) {
        var state by mutableStateOf(thread().copy(canRecord = true))
    }

    private fun ComposeUiTest.screen(): Screen {
        val screen = Screen(FakeRecorder())
        val intents = Events<ThreadIntent>()
        harness {
            CompositionLocalProvider(LocalChatAudio provides ChatAudio(recorder = screen.recorder)) { ThreadScreen(screen.state, intents.sink, {}) }
        }
        waitForIdle()
        return screen
    }

    @Test
    fun aRecordingGoesOnWhateverTheHeaderSays() = runComposeUiTest {
        val screen = screen()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { down(center) }
        waitForIdle()
        for ((line, state) in said) {
            screen.state = state
            waitForIdle()
            assertEquals(0, screen.recorder.last.cancels, "cancelled at \"$line\"")
            assertTrue(onAllNodes(hasTestTag(ChatTestTags.RECORDING), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(), "still recording at \"$line\"")
        }
    }

    @Test
    fun theFieldKeepsTheFocusWhateverTheHeaderSays() = runComposeUiTest {
        val screen = screen()
        onNodeWithTag(ChatTestTags.COMPOSER, useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag(ChatTestTags.COMPOSER, useUnmergedTree = true).assertIsFocused()
        for ((_, state) in said) {
            screen.state = state
            waitForIdle()
            onNodeWithTag(ChatTestTags.COMPOSER, useUnmergedTree = true).assertIsFocused()
        }
    }

    @Test
    fun aRecordingGoesOnWhenTheConversationIsReadLate() = runComposeUiTest {
        val screen = screen()
        screen.state = open.copy(thread = open.thread.copy(conversation = null))
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { down(center) }
        waitForIdle()
        screen.state = open
        waitForIdle()
        assertEquals(0, screen.recorder.last.cancels)
    }

    @Test
    fun aLockedRecordingGoesOnWhateverTheHeaderSays() = runComposeUiTest {
        val screen = screen()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(0f, -90.dp.toPx()))
            up()
        }
        waitForIdle()
        for ((line, state) in said) {
            screen.state = state
            waitForIdle()
            assertEquals(0, screen.recorder.last.cancels, "cancelled at \"$line\"")
            assertTrue(onAllNodes(hasTestTag(ChatTestTags.RECORDING_CANCEL), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(), "still locked at \"$line\"")
        }
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(1, screen.recorder.last.stops, "and is sent by its button")
    }

    @Test
    fun aRecordingGoesOnWhenTheAppsAvatarArrives() = runComposeUiTest {
        val recorder = FakeRecorder()
        var own by mutableStateOf<AvatarSpec?>(null)
        val slots = ChatThreadSlots(headerAvatar = { own })
        harness {
            CompositionLocalProvider(LocalChatAudio provides ChatAudio(recorder = recorder), LocalChatThreadSlots provides slots) { ThreadScreen(open, {}, {}) }
        }
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { down(center) }
        waitForIdle()
        for (next in listOf(AvatarSpec(initials = "AL", contentDescription = "Ana", testTag = "own"), null)) {
            own = next
            waitForIdle()
            assertEquals(next != null, onAllNodes(hasTestTag("own"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
            assertEquals(0, recorder.last.cancels)
        }
    }
}
