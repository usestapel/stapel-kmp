package stapel.recorder.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.recorder.RecorderInput
import stapel.recorder.RecorderState
import stapel.recorder.RecordingInterruption
import stapel.recorder.UnavailableRecorder
import stapel.recorder.testing.FakeRecorder
import stapel.runtime.EventCatalog
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

private object AppEvents : EventCatalog("app") {
    val Upload = event("app.upload.pressed", "Upload pressed")
}

@OptIn(ExperimentalTestApi::class)
class RecorderScreenTest {
    @Composable
    private fun Themed(content: @Composable () -> Unit) {
        StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = true) {
            content()
        }
    }

    private fun ComposeUiTest.click(tag: String) {
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    @Test
    fun withoutARecorderItSaysSoAndOffersTheAppsAction() = runComposeUiTest {
        var uploads = 0
        setContent { Themed { StapelRecorderScreen(UnavailableRecorder, fallback = ButtonSpec("Upload a file", { uploads++ }, event = AppEvents.Upload)) } }
        waitForIdle()
        onNodeWithText("Recording is not available yet").assertIsDisplayed()
        click(RecorderTags.FALLBACK)
        assertEquals(1, uploads)
    }

    @Test
    fun theScreenFollowsTheSession() = runComposeUiTest {
        val recorder = FakeRecorder()
        setContent { Themed { StapelRecorderScreen(recorder) } }
        waitForIdle()
        click(RecorderTags.RECORD)
        onNodeWithText("Getting ready…").assertExists()
        recorder.session.send(RecorderInput.Prepared)
        recorder.session.send(RecorderInput.Progress(65.seconds))
        waitForIdle()
        onNodeWithText("1:05").assertIsDisplayed()
        click(RecorderTags.PAUSE)
        onNodeWithText("Paused").assertIsDisplayed()
        click(RecorderTags.RESUME)
        recorder.session.send(RecorderInput.Interrupt(RecordingInterruption.Call))
        waitForIdle()
        onNodeWithText("Interrupted by a call").assertIsDisplayed()
        onNodeWithTag(RecorderTags.RESUME).assertIsNotEnabled()
        click(RecorderTags.STOP)
        assertEquals(RecorderState.Finalizing::class, recorder.session.state.value::class)
    }
}
