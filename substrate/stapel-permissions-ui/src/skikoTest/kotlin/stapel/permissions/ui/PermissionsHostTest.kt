package stapel.permissions.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.unit.width
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import stapel.i18n.StapelStrings
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionOutcome
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionScenario
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.PromptStep
import stapel.permissions.PromptTexts
import stapel.permissions.ScenarioPurpose
import stapel.permissions.SuppressReason
import stapel.permissions.SystemAnswer
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelStrings
import stapel.ui.StapelInput
import stapel.ui.StapelIcon
import stapel.ui.StapelIconIdsDrawn
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

private object FixedClock : Clock {
    override fun now(): Instant = Instant.fromEpochMilliseconds(1_800_000_000_000)
}

private class ScriptedPlatform(var status: PermissionStatus, var answer: PermissionStatus = PermissionStatus.Granted()) : PermissionPlatform {
    var requests = 0
    var settings = 0

    override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus = status

    override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult {
        requests++
        status = answer
        return PermissionRequestResult(answer, prompted = true)
    }

    override suspend fun openSettings(kind: PermissionKind): Boolean {
        settings++
        return true
    }
}

/** The host under the foundation skin, driven through its semantics on the skiko targets (desktop, iOS simulator). */
@OptIn(ExperimentalTestApi::class)
class PermissionsHostTest {
    private val voice = PermissionScenario("chat.voice", PermissionKind.Microphone, ScenarioPurpose.Essential)
    private val nudge = PermissionScenario("notify.message_sent", PermissionKind.Notifications, ScenarioPurpose.Opportunistic)

    @Composable
    private fun Themed(width: Dp = 390.dp, rtl: Boolean = false, content: @Composable () -> Unit) {
        StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, width, StapelInput.Touch, 44.dp), reduceMotion = true) {
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr, content = content)
        }
    }

    private fun ComposeUiTest.host(platform: PermissionPlatform, width: Dp = 390.dp, rtl: Boolean = false): Permissions {
        val permissions = Permissions(platform, InMemoryPermissionPromptStore(), FixedClock)
        setContent { Themed(width, rtl) { StapelPermissionsHost(permissions) } }
        waitForIdle()
        return permissions
    }

    private suspend fun ComposeUiTest.launch(block: suspend () -> PermissionOutcome): Deferred<PermissionOutcome> {
        val deferred = CoroutineScope(Dispatchers.Default).async { block() }
        awaitUntil(5_000) { onAllNodesWithTag(PermissionPromptTags.PROMPT).fetchSemanticsNodes().isNotEmpty() }
        return deferred
    }

    private suspend fun ComposeUiTest.outcome(deferred: Deferred<PermissionOutcome>): PermissionOutcome {
        awaitUntil(5_000) { deferred.isCompleted }
        return deferred.await()
    }

    @Test
    fun theAskStepShowsItsCopyAndContinueAsksTheSystem() = runComposeUiTest {
        val platform = ScriptedPlatform(PermissionStatus.CanAsk)
        val permissions = host(platform)
        val pending = launch { permissions.request(voice) }
        onNodeWithText("Allow the microphone?").assertIsDisplayed()
        onNodeWithText("The microphone is needed to record voice messages.").assertIsDisplayed()
        onNodeWithTag(PermissionPromptTags.ICON).assertIsDisplayed()
        onNodeWithText("Not now").assertIsDisplayed()
        onNodeWithTag(PermissionPromptTags.PRIMARY).assertIsDisplayed().performClick()
        assertEquals(PermissionOutcome.Granted(PermissionStatus.Granted()), outcome(pending))
        assertEquals(1, platform.requests)
        waitForIdle()
        assertTrue(onAllNodesWithTag(PermissionPromptTags.PROMPT).fetchSemanticsNodes().isEmpty(), "closed after the answer")
    }

    @Test
    fun aSystemThatNeverAnswersEndsTheRequestAndShowsNothing() = runComposeUiTest {
        val silent = object : PermissionPlatform by ScriptedPlatform(PermissionStatus.CanAsk) {
            override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus = awaitCancellation()
        }
        val permissions = Permissions(silent, InMemoryPermissionPromptStore(), FixedClock, statusTimeout = 100.milliseconds)
        setContent { Themed { StapelPermissionsHost(permissions) } }
        waitForIdle()
        val pending = CoroutineScope(Dispatchers.Default).async { permissions.request(voice) }
        assertEquals(PermissionOutcome.Suppressed(SuppressReason.NoAnswer), outcome(pending))
        waitForIdle()
        assertTrue(onAllNodesWithTag(PermissionPromptTags.PROMPT).fetchSemanticsNodes().isEmpty(), "a sheet over a silence")
    }

    @Test
    fun thePromptUsesTheDialogSlotsHeroTitleAndActions() = runComposeUiTest {
        val permissions = host(ScriptedPlatform(PermissionStatus.CanAsk))
        launch { permissions.request(voice) }
        // The title is the dialog's own title: the pane is named by it and it is the heading.
        onNodeWithTag(PermissionPromptTags.PROMPT).assert(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Allow the microphone?"))
        onNode(hasText("Allow the microphone?") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
        val pane = onNodeWithTag(PermissionPromptTags.PROMPT).getUnclippedBoundsInRoot()
        val icon = onNodeWithTag(PermissionPromptTags.ICON).getUnclippedBoundsInRoot()
        val title = onNodeWithText("Allow the microphone?").getUnclippedBoundsInRoot()
        val close = onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        assertTrue(icon.bottom <= title.top, "the icon is the hero above the title")
        assertTrue(close.top < icon.bottom, "the dismiss affordance shares the header with the hero, not a row of its own")
        val paneCentre = (pane.left + pane.right) / 2
        assertTrue(kotlin.math.abs(((icon.left + icon.right) / 2 - paneCentre).value) < 1f, "the hero is centred")
        // A phone's sheet: the two actions are full width, the main one on top.
        val primary = onNodeWithTag(PermissionPromptTags.PRIMARY).getUnclippedBoundsInRoot()
        val secondary = onNodeWithTag(PermissionPromptTags.SECONDARY).getUnclippedBoundsInRoot()
        assertTrue(primary.bottom <= secondary.top, "the main action is on top")
        assertEquals(primary.width, secondary.width, "both actions share the width")
        assertTrue(primary.width >= pane.width * 0.8f, "the actions fill the sheet's width (${primary.width} of ${pane.width})")
    }

    @Test
    fun notNowAndTheDismissAffordanceAreDismissals() = runComposeUiTest {
        val platform = ScriptedPlatform(PermissionStatus.CanAsk)
        val permissions = host(platform)
        val first = launch { permissions.request(voice) }
        onNodeWithTag(PermissionPromptTags.SECONDARY).performClick()
        assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), outcome(first))
        val second = launch { permissions.request(voice) }
        onNodeWithTag(PermissionPromptTags.PROMPT).performSemanticsAction(SemanticsActions.Dismiss)
        assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), outcome(second))
        assertEquals(0, platform.requests)
    }

    @Test
    fun theSoftRefusalStepOpensTheSettings() = runComposeUiTest {
        val platform = ScriptedPlatform(PermissionStatus.Denied)
        val permissions = host(platform)
        val pending = launch { permissions.request(voice) }
        onNodeWithText("The microphone is off").assertIsDisplayed()
        onNodeWithText("Open settings").performClick()
        assertEquals(PermissionOutcome.SettingsOpened(true), outcome(pending))
        assertEquals(1, platform.settings)
    }

    @Test
    fun theDestructiveStepOffersDontShowAgain() = runComposeUiTest {
        val platform = ScriptedPlatform(PermissionStatus.Denied)
        val store = InMemoryPermissionPromptStore()
        val permissions = Permissions(platform, store, FixedClock)
        store.save(store.load().with(nudge, stapel.permissions.ScenarioRecord(deniedShown = 1)))
        setContent { Themed { StapelPermissionsHost(permissions) } }
        val pending = launch { permissions.nudge(nudge) }
        onNodeWithText("Don't show again").performClick()
        assertEquals(PermissionOutcome.Dismissed(PromptStep.DeniedDestructive, never = true), outcome(pending))
        assertTrue(store.state.of(nudge).never)
    }

    @Test
    fun aWideWindowShowsAModalWithFooterButtonsAndRussianCopy() = runComposeUiTest {
        val platform = ScriptedPlatform(PermissionStatus.CanAsk)
        val permissions = Permissions(platform, InMemoryPermissionPromptStore(), FixedClock)
        val strings = StapelStrings { initialLocale = "ru"; register(PermissionsUiBundle) }
        setContent {
            CompositionLocalProvider(LocalStapelStrings provides strings) { Themed(width = 1024.dp) { StapelPermissionsHost(permissions) } }
        }
        val pending = launch { permissions.request(voice) }
        onNodeWithText("Разрешить микрофон?").assertIsDisplayed()
        onNodeWithText("Продолжить").performClick()
        assertTrue(outcome(pending) is PermissionOutcome.Granted)
    }

    @Test
    fun aScenarioKeyFromTheAppWinsOverTheKindsCopy() = runComposeUiTest {
        val platform = ScriptedPlatform(PermissionStatus.CanAsk)
        val custom = PermissionScenario("chat.voice", PermissionKind.Microphone, ScenarioPurpose.Essential, texts = PromptTexts.keys("chat.voice"))
        val permissions = Permissions(platform, InMemoryPermissionPromptStore(), FixedClock)
        val strings = StapelStrings { override("en", mapOf("stapel.permissions.chat.voice.ask.title" to "Record a voice message?")) }
        setContent { CompositionLocalProvider(LocalStapelStrings provides strings) { Themed { StapelPermissionsHost(permissions) } } }
        val pending = launch { permissions.request(custom) }
        onNodeWithText("Record a voice message?").assertIsDisplayed()
        onNodeWithText("The microphone is needed to record voice messages.").assertIsDisplayed()
        onNodeWithTag(PermissionPromptTags.SECONDARY).performClick()
        outcome(pending)
    }

    @Test
    fun aTransientMessageHoldsThePromptUntilItIsGone() = runComposeUiTest {
        val platform = ScriptedPlatform(PermissionStatus.CanAsk)
        val permissions = Permissions(platform, InMemoryPermissionPromptStore(), FixedClock)
        var toast by mutableStateOf(true)
        setContent {
            Themed {
                HoldPermissionPrompts(permissions, toast)
                StapelPermissionsHost(permissions)
            }
        }
        waitForIdle()
        val pending = CoroutineScope(Dispatchers.Default).async { permissions.nudge(nudge) }
        waitForIdle()
        assertTrue(onAllNodesWithTag(PermissionPromptTags.PROMPT).fetchSemanticsNodes().isEmpty(), "held while the toast is up")
        toast = false
        awaitUntil(5_000) { onAllNodesWithTag(PermissionPromptTags.PROMPT).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(PermissionPromptTags.SECONDARY).performClick()
        assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), outcome(pending))
    }

    @Test
    fun rightToLeftDrawsTheSamePrompt() = runComposeUiTest {
        val permissions = host(ScriptedPlatform(PermissionStatus.Denied), rtl = true)
        val pending = launch { permissions.request(voice) }
        onNodeWithTag(PermissionPromptTags.PRIMARY).assertIsDisplayed()
        onNodeWithTag(PermissionPromptTags.SECONDARY).performClick()
        assertEquals(PermissionOutcome.Dismissed(PromptStep.DeniedSoft), outcome(pending))
    }

    @Test
    fun everyPredefinedKindHasCopyInBothLanguagesAndAGlyph() = runComposeUiTest {
        assertEquals(predefinedIds(), KINDS_WITH_COPY)
        assertEquals(DEFAULT_KEYS_EN, DEFAULT_KEYS_RU)
        for (id in predefinedIds() + GENERIC) {
            for (step in PromptStep.entries) {
                val keys = PromptTexts.keys(id).of(step)
                for (key in listOf(keys.title, keys.rationale, keys.primary, keys.secondary)) assertTrue(key in DEFAULT_KEYS_EN, key)
            }
        }
        val resolved = mutableMapOf<String, StapelIcon>()
        setContent {
            Themed { for (id in predefinedIds()) resolved[id] = promptIcon(id) }
        }
        waitForIdle()
        assertEquals(predefinedIds(), PermissionKindIcons.keys, "every predefined kind maps to a default-set icon")
        for ((id, icon) in resolved) {
            assertTrue(icon.id in StapelIconIdsDrawn, "'$id' shows '${icon.id}', a glyph of the default set (never the unknown square)")
            assertTrue(icon != GENERIC_ICON, "'$id' has its own glyph, not the generic shield")
        }
    }
}
