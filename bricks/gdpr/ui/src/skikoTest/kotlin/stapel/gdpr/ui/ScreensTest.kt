package stapel.gdpr.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import stapel.gdpr.ClosingFailure
import stapel.gdpr.ClosingState
import stapel.gdpr.ClosureAvailability
import stapel.gdpr.SignInClosure
import stapel.gdpr.error.GdprError
import stapel.gdpr.presentation.CloseAccountIntent
import stapel.gdpr.presentation.CloseAccountState
import stapel.gdpr.presentation.SignInClosureIntent
import stapel.i18n.CoreUiBundle
import stapel.i18n.CoreUiStrings
import stapel.i18n.StapelStrings
import stapel.i18n.StringKey
import stapel.result.TransportFailure
import stapel.result.text.ErrorTextResolver
import stapel.runtime.Analytics
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelErrorText
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.material3.StapelMaterialTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The default screens under both skins and locales: what they say, emit and record. */
@OptIn(ExperimentalTestApi::class)
class ScreensTest {
    private val tracked = mutableListOf<Pair<String, Map<String, String>>>()
    private val recorder = object : Analytics {
        override fun track(event: String, props: Map<String, String>) {
            tracked += event to props
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }
    private var material by mutableStateOf(false)
    private var locale by mutableStateOf("en")
    private var fontScale by mutableStateOf(1f)
    private val intents = mutableListOf<Any>()
    private val open = CloseAccountState(ClosureAvailability.Available())
    private val end = Instant.parse("2027-03-08T22:30:00Z")

    private fun ComposeUiTest.show(zone: TimeZone = TimeZone.UTC, content: @Composable () -> Unit) = setContent {
        key(material, locale, fontScale) {
            val strings = remember { StapelStrings { initialLocale = locale; register(CoreUiBundle); register(GdprUiBundle) } }
            val layout = stapelLayout(StapelDefaultTokens, 360.dp, input = StapelInput.Touch, platformTouchFloor = 48.dp)
            CompositionLocalProvider(
                LocalStapelErrorText provides ErrorTextResolver(gdprErrorCatalogs()), LocalStapelAnalytics provides recorder, LocalGdprTimeZone provides zone,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                val body: @Composable () -> Unit = { Box(Modifier.size(360.dp, 720.dp)) { content() } }
                if (material) StapelMaterialTheme(mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
                else StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
            }
        }
    }

    private fun ComposeUiTest.eachVariant(block: (String) -> Unit) {
        for (m in listOf(false, true)) for (l in listOf("en", "ru")) for (scale in listOf(1f, 2f)) {
            material = m
            locale = l
            fontScale = scale
            waitForIdle()
            intents.clear()
            tracked.clear()
            block("material=$m $l x$scale")
        }
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun text(key: StringKey) = StapelStrings { initialLocale = locale; register(CoreUiBundle); register(GdprUiBundle) }.t(key)

    private fun ComposeUiTest.tap(tag: String) {
        if (onAllNodes(hasTestTag(tag) and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty()) onNodeWithTag(tag).performScrollTo()
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    @Test
    fun theClosingIsConfirmedOnlyAfterTheBoxIsTicked() = runComposeUiTest {
        show { ConfirmCloseDialog(open) { intents += it } }
        eachVariant { v ->
            tap(GdprTestTags.CONFIRM_OK)
            assertEquals(emptyList(), intents, "$v: closed without the tick")
            assertTrue(shows(text(GdprStrings.ConfirmUnderstoodFirst)), v)
            tap(GdprTestTags.CONFIRM_UNDERSTOOD)
            tap(GdprTestTags.CONFIRM_OK)
            assertEquals<List<Any>>(listOf(CloseAccountIntent.Confirm), intents, v)
            tap(GdprTestTags.CONFIRM_CANCEL)
            assertEquals(CloseAccountIntent.Decline, intents.last(), v)
            assertEquals(listOf("gdpr.closure.confirmed", "gdpr.closure.declined"), tracked.map { it.first }, v)
        }
    }

    /** The largest text on a short screen: the box is reached by scrolling, and the buttons stay. */
    @Test
    fun aQuestionTallerThanTheScreenScrollsToTheBox() = runComposeUiTest {
        show { ConfirmCloseDialog(open.copy(availability = ClosureAvailability.Available(cancelOnlyWhileOpen = true))) { intents += it } }
        for (m in listOf(false, true)) {
            material = m
            locale = "ru"
            fontScale = 2f
            waitForIdle()
            intents.clear()
            assertTrue(onAllNodes(hasTestTag(GdprTestTags.CONFIRM_UNDERSTOOD) and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty(), "material=$m: the content does not scroll")
            tap(GdprTestTags.CONFIRM_UNDERSTOOD)
            tap(GdprTestTags.CONFIRM_OK)
            assertEquals<List<Any>>(listOf(CloseAccountIntent.Confirm), intents, "material=$m")
        }
    }

    @Test
    fun aBrowserIsToldHowLongCancellingWorks() = runComposeUiTest {
        var state by mutableStateOf(open)
        show { ConfirmCloseDialog(state) {} }
        assertFalse(shows(text(GdprStrings.ConfirmWhileOpen)))
        state = open.copy(availability = ClosureAvailability.Available(cancelOnlyWhileOpen = true))
        waitForIdle()
        assertTrue(shows(text(GdprStrings.ConfirmWhileOpen)))
    }

    @Test
    fun everyFailureHasItsOwnTextAndTheWayBack() = runComposeUiTest {
        var state by mutableStateOf(open)
        show { PrivacyScreen(state, { intents += it }) }
        val seen = mutableMapOf<String, ClosingFailure>()
        eachVariant { v ->
            seen.clear()
            for ((reason, key) in FAILURES) {
                state = open.copy(closing = ClosingState.Failed(reason))
                waitForIdle()
                assertTrue(shows(text(key)), "$v $reason")
                assertEquals(null, seen.put(text(key), reason), "$v: two failures read the same")
                assertTrue(exists(GdprTestTags.CLOSE), "$v $reason")
            }
            tap(GdprTestTags.CLOSE)
            assertEquals<List<Any>>(listOf(CloseAccountIntent.Ask), intents, v)
            assertEquals(listOf("gdpr.closure.asked"), tracked.map { it.first }, v)
        }
        assertEquals(ClosingFailure.entries.toSet(), FAILURES.keys)
    }

    @Test
    fun theDateIsTheServersInThePersonsZoneAndLanguage() = runComposeUiTest {
        show(TimeZone.of("Asia/Tokyo")) {
            PrivacyScreen(open.copy(closing = ClosingState.Failed(ClosingFailure.AlreadyRunning, graceEndsAt = end)), {})
        }
        assertTrue(shows("March 9, 2027"))
        locale = "ru"
        waitForIdle()
        assertTrue(shows("9 марта 2027"))
    }

    @Test
    fun whileAClosingRunsAnotherIsNotOffered() = runComposeUiTest {
        var state by mutableStateOf(open)
        show { PrivacyScreen(state, { intents += it }) }
        eachVariant { v ->
            for (closing in listOf(ClosingState.Confirming, ClosingState.Closing, ClosingState.Requested(end))) {
                state = open.copy(closing = closing)
                waitForIdle()
                assertFalse(exists(GdprTestTags.CLOSE), "$v $closing")
                if (closing == ClosingState.Confirming) assertTrue(shows(text(GdprStrings.Confirming)), v)
                if (closing == ClosingState.Closing) assertTrue(shows(text(GdprStrings.Closing)), v)
            }
            state = open.copy(closing = ClosingState.Unconfirmed)
            waitForIdle()
            assertFalse(exists(GdprTestTags.CLOSE), v)
            tap(GdprTestTags.RECHECK)
            assertEquals<List<Any>>(listOf(CloseAccountIntent.Recheck), intents, v)
            state = CloseAccountState(ClosureAvailability.CrossOriginPage)
            waitForIdle()
            assertFalse(exists(GdprTestTags.CLOSE), v)
            assertTrue(shows(text(GdprStrings.CrossOrigin)), v)
        }
    }

    @Test
    fun theSignInScreenSaysWhenTheAccountClosesAndOffersToCancelOnlyWhatCanBe() = runComposeUiTest {
        var state by mutableStateOf<SignInClosure>(SignInClosure.None)
        show { SignInClosurePanel(state, { intents += it }) }
        eachVariant { v ->
            state = SignInClosure.None
            waitForIdle()
            assertFalse(exists(GdprTestTags.ON_SIGN_IN), v)
            state = SignInClosure.Pending(end, canCancel = true)
            waitForIdle()
            assertTrue(shows("2027"), v)
            tap(GdprTestTags.CANCEL)
            assertEquals<List<Any>>(listOf(SignInClosureIntent.Cancel), intents, v)
            assertEquals(listOf("gdpr.closure.cancel_requested"), tracked.map { it.first }, v)
            val dismiss = hasContentDescription(text(CoreUiStrings.Dismiss))
            onNode(dismiss).performClick()
            waitForIdle()
            assertEquals<Any>(SignInClosureIntent.Dismiss, intents.removeLast(), v)
            state = SignInClosure.Pending(end, canCancel = true, cancelling = true)
            waitForIdle()
            onNode(dismiss).assertDoesNotExist()
            tap(GdprTestTags.CANCEL)
            assertEquals(1, intents.size, "$v: cancelled twice")
            state = SignInClosure.Pending(end, canCancel = true, error = GdprError.of(TransportFailure.Offline("test")), failed = true)
            waitForIdle()
            assertTrue(exists(GdprTestTags.CANCEL_ERROR) && exists(GdprTestTags.CANCEL), v)
            state = SignInClosure.Pending(end, canCancel = true, failed = true)
            waitForIdle()
            assertTrue(shows(text(GdprStrings.CancelFailed)), v)
            state = SignInClosure.Pending(null, canCancel = false)
            waitForIdle()
            assertTrue(shows(text(GdprStrings.NotFromHere)) && shows(text(GdprStrings.ClosesUndated)), v)
            assertFalse(exists(GdprTestTags.CANCEL), v)
            for ((ended, key) in listOf(
                SignInClosure.Cancelled to GdprStrings.Cancelled, SignInClosure.TooLate to GdprStrings.TooLate, SignInClosure.NothingToCancel to GdprStrings.NothingToCancel,
            )) {
                state = ended
                waitForIdle()
                assertTrue(shows(text(key)), "$v $ended")
                assertFalse(exists(GdprTestTags.CANCEL), "$v $ended")
            }
            assertTrue(tracked.all { it.second.isEmpty() }, "$v: an event carries data: $tracked")
        }
    }

    /** The server's erasure state may be wrong for files: no text says that anything is gone, and none states a period. */
    @Test
    fun noTextClaimsAnErasureOrStatesAPeriod() {
        val claims = Regex("delet|eras|remov|удал(?!ось)|стёр|стер(?!е)|уничтож", RegexOption.IGNORE_CASE)
        val period = Regex("\\d+\\s*(day|дн|ден)", RegexOption.IGNORE_CASE)
        for ((locale, texts) in GdprUiBundle.locales) for ((key, text) in texts()) {
            assertFalse(claims.containsMatchIn(text), "$locale $key: $text")
            assertFalse(period.containsMatchIn(text), "$locale $key: $text")
        }
    }

    private companion object {
        val FAILURES = mapOf(
            ClosingFailure.AlreadyRunning to GdprStrings.AlreadyRunning, ClosingFailure.LegalHold to GdprStrings.LegalHold,
            ClosingFailure.RateLimited to GdprStrings.RateLimited, ClosingFailure.Unavailable to GdprStrings.Unavailable,
            ClosingFailure.NotConfirmed to GdprStrings.NotConfirmed, ClosingFailure.CannotKeepToken to GdprStrings.CannotKeep,
            ClosingFailure.CrossOriginPage to GdprStrings.CrossOrigin, ClosingFailure.Network to GdprStrings.Network,
            ClosingFailure.Other to GdprStrings.Failed,
        )
    }
}
