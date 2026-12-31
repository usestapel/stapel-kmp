package stapel.recorder.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.SystemAnswer
import stapel.recorder.FinishedRecording
import stapel.recorder.RecorderAccount
import stapel.recorder.RecorderFailure
import stapel.recorder.RecorderInput
import stapel.recorder.RecorderState
import stapel.recorder.RecordingInterruption
import stapel.recorder.SourceAvailability
import stapel.recorder.SourceKind
import stapel.recorder.UnavailableRecorder
import stapel.recorder.testing.FakeCapabilities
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
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private object AppEvents : EventCatalog("app") {
    val Upload = event("app.upload.pressed", "Upload pressed")
}

private val me = RecorderAccount.SignedIn("fake")
private val microphone = PermissionKind("microphone")

/** A system that can ask and then answers [answer]. */
private class Phone(private val answer: PermissionStatus = PermissionStatus.Denied) : PermissionPlatform {
    var requests = 0
    var settings = 0
    val permissions = Permissions(this, InMemoryPermissionPromptStore(), Clock.System)

    override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus =
        if (requests == 0) PermissionStatus.CanAsk else answer

    override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult {
        requests++
        return PermissionRequestResult(answer, prompted = true)
    }

    override suspend fun openSettings(kind: PermissionKind): Boolean {
        settings++
        return true
    }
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
        setContent { Themed { StapelRecorderScreen(UnavailableRecorder, me, fallback = ButtonSpec("Upload a file", { uploads++ }, event = AppEvents.Upload)) } }
        waitForIdle()
        onNodeWithText("Recording is not available yet").assertIsDisplayed()
        click(RecorderTags.FALLBACK)
        assertEquals(1, uploads)
    }

    @Test
    fun theScreenFollowsTheSession() = runComposeUiTest {
        val recorder = FakeRecorder()
        setContent { Themed { StapelRecorderScreen(recorder, me) } }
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

    @Test
    fun aScreenMadeAgainCanStopTheRunningRecording() = runComposeUiTest {
        val recorder = FakeRecorder()
        var turn by mutableStateOf(0)
        var ending by mutableStateOf(false)
        setContent {
            LaunchedEffect(ending) { if (ending) recorder.session.finalized() }
            Themed { key(turn) { StapelRecorderScreen(recorder, me) } }
        }
        waitForIdle()
        click(RecorderTags.RECORD)
        recorder.session.send(RecorderInput.Prepared)
        turn++
        waitForIdle()
        onNodeWithText("Recording").assertIsDisplayed()
        click(RecorderTags.STOP)
        assertEquals(RecorderState.Finalizing::class, recorder.session.state.value::class)
        ending = true
        waitForIdle()
        turn++
        waitForIdle()
        onNodeWithText("Recording saved").assertIsDisplayed()
        click(RecorderTags.DONE)
        assertEquals(null, recorder.active.value)
        onNodeWithTag(RecorderTags.RECORD).assertIsDisplayed()
    }

    @Test
    fun aRunningRecordingKeepsItsStopWhateverIsAvailable() = runComposeUiTest {
        var available by mutableStateOf<SourceAvailability?>(null)
        setContent { Themed { RecorderScreen(available, RecorderState.Recording(65.seconds)) {} } }
        for (now in listOf(null, SourceAvailability.NotBuiltYet, SourceAvailability.PermissionRefused(microphone))) {
            available = now
            waitForIdle()
            onNodeWithTag(RecorderTags.STOP).assertIsDisplayed()
        }
    }

    @Test
    fun anotherAccountsRecordingIsNotShown() = runComposeUiTest {
        val recorder = FakeRecorder()
        var who by mutableStateOf<RecorderAccount>(me)
        setContent { Themed { StapelRecorderScreen(recorder, who) } }
        waitForIdle()
        click(RecorderTags.RECORD)
        recorder.session.send(RecorderInput.Prepared)
        waitForIdle()
        for (other in listOf(RecorderAccount.SignedIn("bob"), RecorderAccount.SignedOut, RecorderAccount.Unknown)) {
            who = other
            waitForIdle()
            onNodeWithTag(RecorderTags.STOP).assertDoesNotExist()
        }
        who = me
        waitForIdle()
        onNodeWithTag(RecorderTags.STOP).assertIsDisplayed()
    }

    @Test
    fun aFailureSaysThatWhatWasRecordedIsKept() = runComposeUiTest {
        setContent { Themed { RecorderScreen(SourceAvailability.Available, RecorderState.Failed(RecorderFailure.StorageFull, 3_725.seconds)) {} } }
        onNodeWithText("There is not enough space on the device. What was recorded before that is kept: 1:02:05").assertIsDisplayed()
    }

    @Test
    fun aRefusedPermissionLeadsToTheSettings() = runComposeUiTest {
        val platform = Phone()
        val recorder = FakeRecorder()
        recorder.answer = FakeCapabilities.copy(sources = mapOf(SourceKind.Microphone to SourceAvailability.PermissionRefused(microphone)))
        setContent { Themed { StapelRecorderScreen(recorder, me, permissions = platform.permissions) } }
        waitForIdle()
        onNodeWithText("Access to the microphone is off").assertIsDisplayed()
        click(RecorderTags.SETTINGS)
        assertEquals(1, platform.settings)
        recorder.answer = FakeCapabilities
        click(RecorderTags.CHECK)
        onNodeWithTag(RecorderTags.RECORD).assertIsDisplayed()
    }

    private fun ComposeUiTest.startWith(answer: PermissionStatus): Pair<Phone, FakeRecorder> {
        val phone = Phone(answer)
        val recorder = FakeRecorder()
        recorder.answer = FakeCapabilities.copy(sources = mapOf(SourceKind.Microphone to SourceAvailability.NeedsPermission(microphone)))
        setContent { Themed { StapelRecorderScreen(recorder, me, permissions = phone.permissions) } }
        waitForIdle()
        click(RecorderTags.RECORD)
        return phone to recorder
    }

    @Test
    fun theSystemIsAskedBeforeAStart() = runComposeUiTest {
        val (phone, recorder) = startWith(PermissionStatus.Granted())
        assertEquals(1 to 1, phone.requests to recorder.sessions.size)
    }

    @Test
    fun aRefusalStartsNothing() = runComposeUiTest {
        val (phone, recorder) = startWith(PermissionStatus.Denied)
        assertEquals(1 to 0, phone.requests to recorder.sessions.size)
    }

    @Test
    fun theStatusIsAnnouncedAndTheLevelsAreSilent() = runComposeUiTest {
        setContent { Themed { RecorderScreen(SourceAvailability.Available, RecorderState.Recording(65.seconds, mapOf(SourceKind.Microphone to 0.5f))) {} } }
        onNodeWithTag(RecorderTags.STATUS).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        onNodeWithTag(RecorderTags.ELAPSED).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertCountEquals(0)
    }

    @Test
    fun theEndIsAnnounced() = runComposeUiTest {
        val saved = FinishedRecording("one", "alice", emptyList(), 65.seconds, Instant.fromEpochMilliseconds(0), null, emptyList())
        var state by mutableStateOf<RecorderState>(RecorderState.Ready(saved))
        setContent { Themed { RecorderScreen(SourceAvailability.Available, state) {} } }
        val announced = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        onNodeWithText("Recording saved").assert(announced)
        state = RecorderState.Failed(RecorderFailure.StorageFull)
        waitForIdle()
        onNodeWithText("There is not enough space on the device.").assert(announced)
    }

    @Test
    fun aStartWithoutAPermissionLeadsToTheSettingsAndBack() = runComposeUiTest {
        val platform = Phone()
        val recorder = FakeRecorder()
        recorder.refusal = RecorderFailure.Permission(microphone, PermissionStatus.Denied)
        setContent { Themed { StapelRecorderScreen(recorder, me, permissions = platform.permissions) } }
        waitForIdle()
        click(RecorderTags.RECORD)
        click(RecorderTags.SETTINGS)
        assertEquals(1, platform.settings)
        click(RecorderTags.DONE)
        onNodeWithTag(RecorderTags.RECORD).assertIsDisplayed()
    }

    @Test
    fun aPermissionThatCanStillBeAskedIsNotCalledOff() = runComposeUiTest {
        val failure = RecorderFailure.Permission(microphone, PermissionStatus.CanAsk)
        setContent { Themed { RecorderScreen(SourceAvailability.Available, RecorderState.Failed(failure), offerSettings = true) {} } }
        onNodeWithText("You will be asked for access to the microphone.").assertIsDisplayed()
        onNodeWithTag(RecorderTags.SETTINGS).assertDoesNotExist()
        onNodeWithTag(RecorderTags.DONE).assertIsDisplayed()
    }

    @Test
    fun twoSentencesStayTwo() = runComposeUiTest {
        val failure = RecorderFailure.Permission(microphone, PermissionStatus.Denied)
        setContent { Themed { RecorderScreen(SourceAvailability.Available, RecorderState.Failed(failure, 65.seconds)) {} } }
        onNodeWithText("Access to the microphone is off. What was recorded before that is kept: 1:05").assertIsDisplayed()
    }

    @Test
    fun everyLanguageHasEveryText() {
        for (dictionary in DICTIONARIES) assertEquals(DICTIONARIES.first().keys, dictionary.keys)
    }
}
