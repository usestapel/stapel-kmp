package stapel.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.audio.MicPermission
import stapel.chat.presentation.ThreadIntent
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.PromptChoice
import stapel.permissions.PromptStep
import stapel.permissions.SystemAnswer
import stapel.i18n.StringKey
import stapel.permissions.ui.StapelPermissionsHost
import stapel.ui.LocalStapelChromeTitle
import stapel.ui.StapelChromeTitle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/** A microphone the test decides: the status, what the system prompt answers, the settings opened. */
private class FakeMicPlatform(
    var status: PermissionStatus,
    var grantOnRequest: Boolean = false,
    /** The status after a system prompt that did not allow it (a prompt closed without an answer stays "can ask"). */
    var refusal: PermissionStatus = PermissionStatus.Denied,
    /** A browser has no settings page to open. */
    var settingsOpen: Boolean = true,
) : PermissionPlatform {
    var requests = 0
    var settings = 0

    override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus = status

    override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult {
        requests++
        if (status == PermissionStatus.CanAsk) status = if (grantOnRequest) PermissionStatus.Granted() else refusal
        return PermissionRequestResult(status, prompted = true)
    }

    override suspend fun openSettings(kind: PermissionKind): Boolean {
        settings++
        return settingsOpen
    }
}

private object FixedClock : Clock {
    override fun now(): Instant = NOW
}

/**
 * The voice button over the app's permissions layer ([ChatAudio.permissions]): the chat requests
 * [ChatVoicePermission] and draws nothing of its own about the permission; without the layer the
 * recorder's own flow stays (`VoiceTest`).
 */
@OptIn(ExperimentalTestApi::class)
class VoicePermissionsTest {
    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.says(key: StringKey, locale: String = "en") =
        onAllNodes(hasText(ChatUiBundle.locales.getValue(locale)().getValue(key.key)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private class Setup(val platform: FakeMicPlatform, val permissions: Permissions, val recorder: FakeRecorder, val intents: Events<ThreadIntent>) {
        var state by mutableStateOf(thread().copy(canRecord = true))

        /** The title of a chrome around the screen; a page changes how it hosts its content when one comes or goes. */
        var chrome by mutableStateOf<StapelChromeTitle?>(null)
        lateinit var harness: Harness
    }

    /** The thread with a recorder whose own permission is never asked (the layer decides), and a host attached. */
    private fun ComposeUiTest.screen(
        status: PermissionStatus,
        grantOnRequest: Boolean = false,
        drawHost: Boolean = false,
        attachHost: Boolean = !drawHost,
        refusal: PermissionStatus = PermissionStatus.Denied,
        loaded: Boolean = true,
    ): Setup {
        val platform = FakeMicPlatform(status, grantOnRequest, refusal)
        val permissions = Permissions(platform, InMemoryPermissionPromptStore(), FixedClock)
        // The recorder can start: with the layer only the layer decides (its own permission API is never asked).
        val recorder = FakeRecorder(MicPermission.Granted)
        val intents = Events<ThreadIntent>()
        val audio = ChatAudio(recorder = recorder, permissions = permissions)
        if (attachHost) permissions.attachHost()
        val s = Setup(platform, permissions, recorder, intents)
        if (!loaded) s.state = s.state.copy(thread = s.state.thread.copy(shown = false))
        s.harness = harness {
            CompositionLocalProvider(LocalChatAudio provides audio, LocalStapelChromeTitle provides s.chrome) {
                ThreadScreen(s.state, intents.sink, {})
                if (drawHost) StapelPermissionsHost(permissions)
            }
        }
        waitForIdle()
        return s
    }

    private fun ComposeUiTest.press() {
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { down(center) }
        waitForIdle()
    }

    private fun ComposeUiTest.lift() {
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { up() }
        waitForIdle()
    }

    private fun ComposeUiTest.answer(s: Setup, expected: PromptStep, choice: PromptChoice) {
        val prompt = assertNotNull(s.permissions.prompt.value, "the layer shows its $expected step")
        assertEquals(expected, prompt.step)
        assertEquals(ChatVoicePermission.id, prompt.scenario.id, "the chat's own scenario")
        prompt.answer(choice)
        waitForIdle()
    }

    @Test
    fun alreadyAllowedRecordsUnderTheFingerWithoutAPrompt() = runComposeUiTest {
        val s = screen(PermissionStatus.Granted())
        press()
        assertNull(s.permissions.prompt.value)
        assertTrue(exists(ChatTestTags.RECORDING), "recording starts on touch down")
        lift()
        assertEquals(1, s.intents.all.filterIsInstance<ThreadIntent.SendVoice>().size)
        assertEquals(0, s.recorder.requests, "the recorder's own permission API is not used with the layer")
    }

    @Test
    fun theScenarioIsRequestedAndAGrantStartsALockedRecording() = runComposeUiTest {
        val s = screen(PermissionStatus.CanAsk, grantOnRequest = true)
        press()
        lift() // the finger leaves the button for the prompt
        assertFalse(exists(ChatTestTags.RECORDING), "nothing records while the prompt is up")
        answer(s, PromptStep.Ask, PromptChoice.Primary)
        assertEquals(1, s.platform.requests, "continue asks the system")
        assertEquals(1, s.recorder.recordings.size, "the grant starts recording")
        assertTrue(exists(ChatTestTags.RECORDING_CANCEL), "hands-free: the finger is no longer on the button")
        assertEquals(0, s.intents.all.filterIsInstance<ThreadIntent.SendVoice>().size, "nothing sent unseen")
        assertEquals(0, s.recorder.requests)
    }

    @Test
    fun aRefusalShowsTheLayersStepAndStartsNothing() = runComposeUiTest {
        val s = screen(PermissionStatus.CanAsk, grantOnRequest = false)
        press()
        lift()
        answer(s, PromptStep.Ask, PromptChoice.Primary)
        // Refused for good in this request: the layer continues with its refusal step at once.
        answer(s, PromptStep.DeniedSoft, PromptChoice.Primary)
        assertEquals(1, s.platform.settings, "open settings goes through the layer")
        assertTrue(s.recorder.recordings.isEmpty())
        assertFalse(exists(ChatTestTags.RECORDING))
        assertFalse(exists(ChatTestTags.VOICE_HINT), "the chat draws no permission line of its own")
    }

    @Test
    fun anEssentialScenarioIsAskedOnEveryPress() = runComposeUiTest {
        val s = screen(PermissionStatus.Denied)
        repeat(3) { i ->
            press()
            lift()
            answer(s, PromptStep.DeniedSoft, PromptChoice.Secondary)
            assertNull(s.permissions.prompt.value, "press ${i + 1} answered")
        }
        assertTrue(s.recorder.recordings.isEmpty())
        assertEquals(0, s.platform.requests, "a refusal for good is not asked of the system again")
    }

    @Test
    fun aPressRecordsInAThreadThatWasLoadedAndWhoseChromeChangedMeanwhile() = runComposeUiTest {
        val s = screen(PermissionStatus.Granted(), loaded = false)
        assertFalse(exists(ChatTestTags.MIC), "still loading")
        s.state = thread().copy(canRecord = true)
        waitForIdle()
        for (chrome in listOf(StapelChromeTitle(), null)) {
            s.chrome = chrome
            waitForIdle()
            val before = s.recorder.recordings.size
            press()
            assertEquals(before + 1, s.recorder.recordings.size, "the recorder is asked, chrome title: ${chrome != null}")
            lift()
            assertEquals(before + 1, s.intents.all.filterIsInstance<ThreadIntent.SendVoice>().size)
        }
    }

    @Test
    fun aRecordingEndsWithTheComposerThatStartedItAndTheNextPressRecords() = runComposeUiTest {
        val s = screen(PermissionStatus.Granted())
        press()
        s.chrome = StapelChromeTitle()
        waitForIdle()
        assertEquals(1, s.recorder.last.cancels, "its composer left the screen")
        assertFalse(exists(ChatTestTags.RECORDING))
        assertEquals(0, s.intents.all.filterIsInstance<ThreadIntent.SendVoice>().size, "never sent unseen")
        lift()
        press()
        assertTrue(exists(ChatTestTags.RECORDING))
        assertEquals(2, s.recorder.recordings.size)
    }

    @Test
    fun aRefusalOfTheSystemPromptIsSaid() = runComposeUiTest {
        // No host draws the layer's steps: the system is asked directly.
        val s = screen(PermissionStatus.CanAsk, attachHost = false)
        press()
        lift()
        assertEquals(1, s.platform.requests)
        assertTrue(says(ChatUiStrings.VoicePermission), "refused for good: the settings are the way")
        press()
        lift()
        assertEquals(1, s.platform.requests)
        assertTrue(says(ChatUiStrings.VoicePermission), "and again on every press")
    }

    @Test
    fun aSystemPromptClosedWithoutAnAnswerAsksToPressAgain() = runComposeUiTest {
        val s = screen(PermissionStatus.CanAsk, refusal = PermissionStatus.CanAsk)
        press()
        lift()
        answer(s, PromptStep.Ask, PromptChoice.Primary)
        assertTrue(says(ChatUiStrings.VoiceNotAllowed))
        assertTrue(s.recorder.recordings.isEmpty())
    }

    @Test
    fun notNowStaysSilent() = runComposeUiTest {
        val s = screen(PermissionStatus.CanAsk)
        press()
        lift()
        answer(s, PromptStep.Ask, PromptChoice.Secondary)
        assertFalse(exists(ChatTestTags.VOICE_HINT))
    }

    @Test
    fun settingsThatCannotBeOpenedNameTheWayByHand() = runComposeUiTest {
        val s = screen(PermissionStatus.Denied)
        s.platform.settingsOpen = false
        for (locale in listOf("en", "ru")) {
            s.harness.locale = locale
            press()
            lift()
            answer(s, PromptStep.DeniedSoft, PromptChoice.Primary)
            assertTrue(says(ChatUiStrings.VoiceSettingsByHand, locale), locale)
            assertFalse(exists(ChatTestTags.VOICE_SETTINGS), "nothing to open")
        }
    }

    @Test
    fun allowedByTheLayerButNotByTheRecorderIsUnavailable() = runComposeUiTest {
        val s = screen(PermissionStatus.Granted())
        s.recorder.permission = MicPermission.CanAsk
        press()
        lift()
        assertTrue(says(ChatUiStrings.VoiceUnavailable))
    }

    @Test
    fun aHintStaysLongEnoughToReadAndIsInALiveRegionThatWasThereBefore() = runComposeUiTest {
        screen(PermissionStatus.Misconfigured(listOf("NSMicrophoneUsageDescription")))
        fun live() = onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and hasTestTag(ChatTestTags.VOICE_NOTICE), useUnmergedTree = true)
            .fetchSemanticsNodes().single()
        val before = live().id
        mainClock.autoAdvance = false
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput {
            down(center)
            up()
        }
        mainClock.advanceTimeBy(1_000)
        assertTrue(exists(ChatTestTags.VOICE_HINT))
        assertEquals(before, live().id, "the same region, so its new content is announced")
        mainClock.advanceTimeBy(5_500)
        assertTrue(exists(ChatTestTags.VOICE_HINT), "still there after 6 seconds")
        mainClock.advanceTimeBy(6_000)
        assertFalse(exists(ChatTestTags.VOICE_HINT))
    }

    @Test
    fun aSystemSilentAfterItsPromptHasWordsAndTheNextPressRecords() = runComposeUiTest {
        val s = screen(PermissionStatus.CanAsk, refusal = PermissionStatus.Unknown)
        press()
        lift()
        answer(s, PromptStep.Ask, PromptChoice.Primary)
        assertTrue(says(ChatUiStrings.VoiceUnavailable))
        assertTrue(s.recorder.recordings.isEmpty())
        s.platform.status = PermissionStatus.Granted()
        press()
        assertTrue(exists(ChatTestTags.RECORDING), "the button is stuck after a silence")
        lift()
    }

    @Test
    fun aMisconfiguredMicrophoneSaysItIsUnavailable() = runComposeUiTest {
        val s = screen(PermissionStatus.Misconfigured(listOf("NSMicrophoneUsageDescription")))
        press()
        lift()
        assertNull(s.permissions.prompt.value, "nothing can be asked")
        assertTrue(exists(ChatTestTags.VOICE_HINT))
        assertTrue(s.recorder.recordings.isEmpty())
    }

    @Test
    fun aSystemThatDoesNotSayEndsThePressAndTheNextOneAsksAgain() = runComposeUiTest {
        val s = screen(PermissionStatus.Unknown)
        press()
        lift()
        assertNull(s.permissions.prompt.value, "prompted on a guess")
        assertTrue(exists(ChatTestTags.VOICE_HINT), "the press ends with a word, not in silence")
        assertTrue(s.recorder.recordings.isEmpty())
        assertEquals(0, s.platform.requests)
        s.platform.status = PermissionStatus.Granted()
        press()
        assertTrue(exists(ChatTestTags.RECORDING), "the button is stuck after a silence")
        lift()
    }

    @Test
    fun theHostDrawsTheChatsOwnCopy() = runComposeUiTest {
        val s = screen(PermissionStatus.CanAsk, grantOnRequest = true, drawHost = true)
        press()
        lift()
        val prompt = assertNotNull(s.permissions.prompt.value)
        assertEquals(PromptStep.Ask, prompt.step)
        val en = ChatUiBundle.locales.getValue("en")()
        assertTrue(onAllNodes(hasText(en.getValue("stapel.permissions.chat.voice.ask.title")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(), "the scenario's title")
        assertTrue(onAllNodes(hasText(en.getValue("stapel.permissions.chat.voice.ask.rationale")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(), "the scenario's rationale")
        prompt.answer(PromptChoice.Primary)
        waitForIdle()
        assertEquals(1, s.recorder.recordings.size)
    }

    @Test
    fun theVoiceCopyExistsInBothLanguagesForTheStepsAnEssentialScenarioShows() {
        for (locale in listOf("en", "ru")) {
            val dict = ChatUiBundle.locales.getValue(locale)()
            for (step in listOf(ChatVoicePermission.texts.ask, ChatVoicePermission.texts.deniedSoft)) {
                assertTrue(step.title in dict && step.rationale in dict, "$locale: ${step.title}")
            }
        }
        assertEquals(ChatPermissionKeys, ChatPermissionKeys.filter { it.startsWith("stapel.permissions.chat.voice.") }.toSet())
    }
}
