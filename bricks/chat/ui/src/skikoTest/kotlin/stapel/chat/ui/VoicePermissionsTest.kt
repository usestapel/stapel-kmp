package stapel.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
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
import stapel.permissions.ui.StapelPermissionsHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/** A microphone the test decides: the status, what the system prompt answers, the settings opened. */
private class FakeMicPlatform(var status: PermissionStatus, var grantOnRequest: Boolean = false) : PermissionPlatform {
    var requests = 0
    var settings = 0

    override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus = status

    override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult {
        requests++
        if (status == PermissionStatus.CanAsk) status = if (grantOnRequest) PermissionStatus.Granted() else PermissionStatus.Denied
        return PermissionRequestResult(status, prompted = true)
    }

    override suspend fun openSettings(kind: PermissionKind): Boolean {
        settings++
        return true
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

    private class Setup(val platform: FakeMicPlatform, val permissions: Permissions, val recorder: FakeRecorder, val intents: Events<ThreadIntent>)

    /** The thread with a recorder whose own permission is never asked (the layer decides), and a host attached. */
    private fun ComposeUiTest.screen(status: PermissionStatus, grantOnRequest: Boolean = false, drawHost: Boolean = false): Setup {
        val platform = FakeMicPlatform(status, grantOnRequest)
        val permissions = Permissions(platform, InMemoryPermissionPromptStore(), FixedClock)
        // The recorder can start: with the layer only the layer decides (its own permission API is never asked).
        val recorder = FakeRecorder(MicPermission.Granted)
        val intents = Events<ThreadIntent>()
        val audio = ChatAudio(recorder = recorder, permissions = permissions)
        if (!drawHost) permissions.attachHost()
        harness {
            CompositionLocalProvider(LocalChatAudio provides audio) {
                ThreadScreen(thread().copy(canRecord = true), intents.sink, {})
                if (drawHost) StapelPermissionsHost(permissions)
            }
        }
        waitForIdle()
        return Setup(platform, permissions, recorder, intents)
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
