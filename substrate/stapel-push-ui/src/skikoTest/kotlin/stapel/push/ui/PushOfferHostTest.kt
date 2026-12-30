package stapel.push.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import stapel.i18n.StapelStrings
import stapel.network.SessionMode
import stapel.push.InMemoryPushOfferStore
import stapel.push.InMemoryPushStore
import stapel.push.ProviderAvailability
import stapel.push.PushController
import stapel.push.PushEvent
import stapel.push.PushLinkOpener
import stapel.push.PushPermission
import stapel.push.PushState
import stapel.push.Registration
import stapel.pwa.InstallOutcome
import stapel.pwa.PushSubscribeResult
import stapel.pwa.PwaInstall
import stapel.pwa.PwaUpdate
import stapel.pwa.StapelPwa
import stapel.pwa.WebPushSubscription
import stapel.runtime.Analytics
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelStrings
import stapel.ui.StapelIconIdsDrawn
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

private object FixedClock : Clock {
    override fun now(): Instant = Instant.fromEpochMilliseconds(1_800_000_000_000)
}

/** A controller whose `enable()` waits on [gate] (the rationale sheet open, waiting for the person's tap). */
private class GatedController(permission: PushPermission) : PushController {
    var started = 0
    var cancelled = 0
    val gate = CompletableDeferred<Unit>()
    private val mutable = MutableStateFlow(PushState(ProviderAvailability.Ready, permission, Registration.Off, false))
    override val state: StateFlow<PushState> = mutable

    override suspend fun enable(): PushState {
        started++
        try {
            gate.await()
        } catch (e: CancellationException) {
            cancelled++
            throw e
        }
        mutable.value = mutable.value.copy(permission = PushPermission.Granted, registration = Registration.Registered, enabled = true)
        return state.value
    }

    override suspend fun disable(): PushState = state.value
    override suspend fun resume(): PushState = state.value
    override val events: Flow<PushEvent> = emptyFlow()
    override fun attach(opener: PushLinkOpener): AutoCloseable = AutoCloseable { }
}

private class FakePwa(install: PwaInstall) : StapelPwa {
    var prompts = 0
    override val install: StateFlow<PwaInstall> = MutableStateFlow(install)
    override val update: StateFlow<PwaUpdate> = MutableStateFlow(PwaUpdate.Current)
    override suspend fun requestInstall(): InstallOutcome {
        prompts++
        return InstallOutcome.Dismissed
    }
    override fun applyUpdate(): Boolean = false
    override suspend fun checkForUpdate(): Boolean = false
    override suspend fun subscribePush(applicationServerKey: String): PushSubscribeResult = PushSubscribeResult.Unsupported
    override suspend fun currentPushSubscription(): WebPushSubscription? = null
    override suspend fun unsubscribePush(): Boolean = true
}

private class Recorder : Analytics {
    val tracked = mutableListOf<Pair<String, Map<String, String>>>()
    override fun track(event: String, props: Map<String, String>) {
        tracked += event to props
    }
    override fun page(name: String, props: Map<String, String>) {}
    override fun identify(userHash: String?) {}
}

/** The host under the foundation skin, driven through its semantics on the skiko targets (desktop, iOS simulator, browser). */
@OptIn(ExperimentalTestApi::class)
class PushOfferHostTest {
    private class Fixture(install: PwaInstall, permission: PushPermission = PushPermission.NotDetermined) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = GatedController(permission)
        val pwa = FakePwa(install)
        val store = InMemoryPushOfferStore()
        val recorder = Recorder()
        val sessions = SessionManager(
            SessionDependencies(InMemoryTokenVault(StoredSession(tokensOf("alice"), SessionKind.Authenticated)), scope, FixedClock),
            { RefreshOutcome.Transient("offline") },
            SessionConfig(mode = SessionMode.BearerTokens),
        )
        lateinit var offers: PushOffers

        suspend fun start(): Fixture {
            sessions.restore()
            offers = PushOffers(controller, pwa, sessions, store, InMemoryPushStore(), FixedClock, scope, rationaleBound = true, installFirst = true)
            offers.meaningfulAction()
            return this
        }
    }

    @Composable
    private fun Themed(width: Dp = 390.dp, content: @Composable () -> Unit) {
        StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, width, StapelInput.Touch, 44.dp), reduceMotion = true) {
            content()
        }
    }

    private suspend fun ComposeUiTest.host(f: Fixture, due: PushOffer, content: @Composable (@Composable () -> Unit) -> Unit = { it() }) {
        awaitUntil { f.offers.due.value == due }
        setContent {
            CompositionLocalProvider(LocalStapelAnalytics provides f.recorder) {
                content { Themed { StapelPushOfferHost(f.offers) } }
            }
        }
    }

    private fun ComposeUiTest.shown(tag: String): Boolean = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theHostKeepsThePushStepAliveWhileTheRationaleIsOpen() = runComposeUiTest {
        val f = Fixture(PwaInstall.Installed).start()
        host(f, PushOffer.Push)
        awaitUntil { f.controller.started == 1 }
        repeat(10) { awaitIdle() }
        assertEquals(0, f.controller.cancelled, "the host cancelled PushController.enable() while the rationale was open")
        assertEquals(PushOffer.Push, f.offers.due.value, "the offer was dropped while its step runs")
        f.controller.gate.complete(Unit)
        awaitUntil { f.offers.due.value == null }
        assertEquals(1, f.controller.started, "the push step ran twice")
        assertTrue(f.controller.state.value.enabled)
    }

    @Test
    fun installRunsTheBrowsersDialogAndIsRecorded() = runComposeUiTest {
        val f = Fixture(PwaInstall.Prompt).start()
        host(f, PushOffer.Install)
        onNodeWithText("Install the app").assertIsDisplayed()
        onNodeWithText("Not now").assertIsDisplayed()
        onNodeWithText("Don't ask again").assertIsDisplayed()
        onNodeWithTag(PushOfferTags.PRIMARY).performClick()
        awaitUntil { f.pwa.prompts == 1 }
        assertEquals(listOf("push.offer.answered" to mapOf("offer" to "install", "choice" to "accept")), f.recorder.tracked)
        // Declined in the browser: quiet for a week, then the push offer.
        awaitUntil { f.offers.due.value == PushOffer.Push }
        assertTrue(f.store.answers.keys.contains("Install:alice"))
    }

    @Test
    fun notNowAndDontAskAgainAreRecordedAndKept() = runComposeUiTest {
        val later = Fixture(PwaInstall.Prompt).start()
        host(later, PushOffer.Install)
        onNodeWithTag(PushOfferTags.LATER).performClick()
        awaitUntil { later.store.answers.containsKey("Install:alice") }
        assertEquals(listOf("push.offer.answered" to mapOf("offer" to "install", "choice" to "later")), later.recorder.tracked)
        assertEquals(0, later.pwa.prompts)
    }

    @Test
    fun dontAskAgainIsKeptForGood() = runComposeUiTest {
        val f = Fixture(PwaInstall.Prompt).start()
        host(f, PushOffer.Install)
        onNodeWithTag(PushOfferTags.NEVER).performClick()
        awaitUntil { f.store.answers.containsKey("Install:alice") }
        assertEquals(Instant.DISTANT_FUTURE.toEpochMilliseconds(), f.store.answers.getValue("Install:alice"))
        assertEquals(listOf("push.offer.answered" to mapOf("offer" to "install", "choice" to "never")), f.recorder.tracked)
    }

    @Test
    fun dismissingTheSheetIsNotNow() = runComposeUiTest {
        val f = Fixture(PwaInstall.Prompt).start()
        host(f, PushOffer.Install)
        onNodeWithTag(PushOfferTags.INSTALL).performSemanticsAction(SemanticsActions.Dismiss)
        awaitUntil { f.store.answers.containsKey("Install:alice") }
        assertEquals(0, f.pwa.prompts)
        awaitUntil { !shown(PushOfferTags.INSTALL) }
    }

    @Test
    fun theIosStepsAreClosedByGotItRecordedAsItsOwnChoice() = runComposeUiTest {
        val f = Fixture(PwaInstall.IosManual).start()
        host(f, PushOffer.InstallManual)
        onNodeWithText("Tap Share, then \"Add to Home Screen\". Open the app from there to get notifications.").assertIsDisplayed()
        assertTrue(!shown(PushOfferTags.LATER), "the steps sheet has no separate \"not now\"")
        onNodeWithText("Got it").performClick()
        awaitUntil { f.store.answers.containsKey("InstallManual:alice") }
        assertEquals(listOf("push.offer.answered" to mapOf("offer" to "install_manual", "choice" to "got_it")), f.recorder.tracked)
        assertEquals(null, f.offers.due.value, "a tab without web push was offered push")
    }

    @Test
    fun withThePermissionGrantedNothingTurnsOnBeforeTheTurnOnTap() = runComposeUiTest {
        val f = Fixture(PwaInstall.Installed, PushPermission.Granted).start()
        f.controller.gate.complete(Unit)
        host(f, PushOffer.TurnOn)
        onNodeWithText("Turn on notifications?").assertIsDisplayed()
        repeat(10) { awaitIdle() }
        assertEquals(0, f.controller.started, "push turned on without the person's tap")
        onNodeWithTag(PushOfferTags.PRIMARY).performClick()
        awaitUntil { f.controller.started == 1 && f.offers.due.value == null }
        assertEquals(listOf("push.offer.answered" to mapOf("offer" to "push", "choice" to "accept")), f.recorder.tracked)
    }

    @Test
    fun theTurnOnSheetClosesOnItsTapNotAtTheEndOfTheRegistration() = runComposeUiTest {
        val f = Fixture(PwaInstall.Installed, PushPermission.Granted).start()
        host(f, PushOffer.TurnOn)
        onNodeWithTag(PushOfferTags.PRIMARY).performClick()
        awaitUntil { f.controller.started == 1 }
        awaitUntil { !shown(PushOfferTags.TURN_ON) }
        repeat(10) {
            f.offers.meaningfulAction()
            awaitIdle()
        }
        assertTrue(!shown(PushOfferTags.TURN_ON), "asked again while the registration runs")
        f.controller.gate.complete(Unit)
        awaitUntil { f.controller.state.value.enabled }
        repeat(10) { awaitIdle() }
        assertTrue(!shown(PushOfferTags.TURN_ON))
        assertEquals(1, f.controller.started)
    }

    @Test
    fun russianCopyAtDoubleTextSizeKeepsEveryButtonOnScreen() = runComposeUiTest {
        val f = Fixture(PwaInstall.Prompt).start()
        val strings = StapelStrings { initialLocale = "ru" }
        host(f, PushOffer.Install) { content ->
            val density = LocalDensity.current
            CompositionLocalProvider(LocalStapelStrings provides strings, LocalDensity provides Density(density.density, fontScale = 2f)) { content() }
        }
        onNodeWithText("Установите приложение").assertIsDisplayed()
        onNodeWithText("Добавьте его на главный экран: оно будет открываться как обычное приложение и сможет присылать уведомления.")
            .assertIsDisplayed()
        onNodeWithTag(PushOfferTags.PRIMARY).assertIsDisplayed()
        onNodeWithText("Установить").assertIsDisplayed()
        onNodeWithText("Не сейчас").assertIsDisplayed()
        onNodeWithText("Больше не спрашивать").assertIsDisplayed()
    }

    @Test
    fun theSheetsUseGlyphsOfTheDefaultSetAndBothLanguagesHaveEveryKey() {
        assertTrue("device" in StapelIconIdsDrawn && "bell" in StapelIconIdsDrawn)
        assertEquals(OFFER_EN.keys, OFFER_RU.keys)
    }

    private companion object {
        fun tokensOf(account: String): TokenPair {
            val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("{\"user_id\":\"$account\"}".encodeToByteArray())
            return TokenPair("eyJhbGciOiJIUzI1NiJ9.$payload.sig-$account", "refresh-$account")
        }
    }
}
