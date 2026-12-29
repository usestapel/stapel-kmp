package stapel.push.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import stapel.network.SessionMode
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionScenario
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.ScenarioPurpose
import stapel.permissions.SystemAnswer
import stapel.permissions.allowsUse
import stapel.permissions.notifications.Notifications
import stapel.permissions.ui.PermissionPromptTags
import stapel.permissions.ui.StapelPermissionsHost
import stapel.push.DevicePlatform
import stapel.push.InMemoryPushOfferStore
import stapel.push.InMemoryPushStore
import stapel.push.PushController
import stapel.push.PushDependencies
import stapel.push.permissionsPushRationale
import stapel.push.testing.FakeDeviceRegistry
import stapel.push.testing.FakePushProvider
import stapel.push.withPermissions
import stapel.pwa.InstallOutcome
import stapel.pwa.PushSubscribeResult
import stapel.pwa.PwaInstall
import stapel.pwa.PwaUpdate
import stapel.pwa.StapelPwa
import stapel.pwa.WebPushSubscription
import stapel.runtime.AppPhase
import stapel.session.InstallationIdentity
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.testing.FakeAppLifecycle
import stapel.testing.TestClock
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An app's whole assembly (both hosts, the permissions layer, the controller, the offers) asks a person one
 * question: whoever has answered a sheet or the system's prompt sees no other sheet in this process.
 */
@OptIn(ExperimentalTestApi::class)
class OneQuestionTest {
    private object InstalledPwa : StapelPwa {
        override val install: StateFlow<PwaInstall> = MutableStateFlow(PwaInstall.Installed)
        override val update: StateFlow<PwaUpdate> = MutableStateFlow(PwaUpdate.Current)
        override suspend fun requestInstall(): InstallOutcome = InstallOutcome.Dismissed
        override fun applyUpdate(): Boolean = false
        override suspend fun checkForUpdate(): Boolean = false
        override suspend fun subscribePush(applicationServerKey: String): PushSubscribeResult = PushSubscribeResult.Unsupported
        override suspend fun currentPushSubscription(): WebPushSubscription? = null
        override suspend fun unsubscribePush(): Boolean = true
    }

    /** A browser: its prompt is open until [answer]. */
    private class Browser : PermissionPlatform {
        private val status = MutableStateFlow<PermissionStatus>(PermissionStatus.CanAsk)
        private val answered = CompletableDeferred<PermissionStatus>()
        val prompts = MutableStateFlow(0)

        fun answer(answer: PermissionStatus) {
            status.value = answer
            answered.complete(answer)
        }

        override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus = status.value
        override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult {
            if (!answered.isCompleted) prompts.value++
            return PermissionRequestResult(answered.await(), prompted = true)
        }
        override suspend fun openSettings(kind: PermissionKind): Boolean = false
    }

    private class App {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val browser = Browser()
        val permissions = Permissions(browser, InMemoryPermissionPromptStore(), TestClock())
        val lifecycle = FakeAppLifecycle(AppPhase.Foreground)
        val sent = CompletableDeferred<Unit>()
        val sessions = SessionManager(
            SessionDependencies(InMemoryTokenVault(StoredSession(tokens(), SessionKind.Authenticated)), scope, TestClock()),
            { RefreshOutcome.Transient("offline") },
            SessionConfig(mode = SessionMode.BearerTokens),
        )
        val registry = FakeDeviceRegistry({ (sessions.state.value as? SessionState.Authenticated)?.accountId }).also { it.gate = { sent.await() } }
        lateinit var controller: PushController
        lateinit var offers: PushOffers

        /** Whether the push host is composed. */
        var pushHost by mutableStateOf(true)

        suspend fun start(): App {
            sessions.restore()
            val store = InMemoryPushStore()
            controller = PushController(
                PushDependencies(
                    provider = FakePushProvider(platform = DevicePlatform.Web).withPermissions(permissions.system),
                    registry = registry,
                    sessions = sessions,
                    identity = object : InstallationIdentity {
                        override suspend fun deviceId() = "install-0123456789"
                    },
                    store = store,
                    scope = scope,
                    lifecycle = lifecycle,
                    rationale = permissionsPushRationale(
                        permissions, PermissionScenario("push.enable", PermissionKind.Notifications, ScenarioPurpose.Essential),
                    ),
                ),
            )
            offers = PushOffers(controller, InstalledPwa, sessions, InMemoryPushOfferStore(), store, TestClock(), scope, rationaleBound = true)
            return this
        }

        /** The browser's prompt closes; the page had been hidden behind it and is back. */
        suspend fun answerPrompt(answer: PermissionStatus) {
            lifecycle.set(AppPhase.Background)
            withContext(Dispatchers.Default) { delay(20) }
            browser.answer(answer)
            lifecycle.set(AppPhase.Foreground)
        }
    }

    private fun ComposeUiTest.shown(tag: String): Boolean = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private suspend fun ComposeUiTest.assertNoSheet(app: App, moment: String) {
        repeat(20) {
            app.offers.meaningfulAction()
            awaitIdle()
            assertTrue(!shown(PermissionPromptTags.PROMPT), "the rationale is on screen $moment")
            assertTrue(!shown(PushOfferTags.TURN_ON), "the turn-on sheet is on screen $moment")
            withContext(Dispatchers.Default) { delay(5) }
        }
    }

    private suspend fun ComposeUiTest.oneQuestion(answer: PermissionStatus, meanwhile: suspend ComposeUiTest.(App) -> Unit = {}) {
        val app = App().start()
        setContent {
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = true) {
                StapelPermissionsHost(app.permissions)
                if (app.pushHost) StapelPushOfferHost(app.offers)
            }
        }
        awaitUntil { shown(PermissionPromptTags.PROMPT) }
        onNodeWithTag(PermissionPromptTags.PRIMARY).performClick()
        awaitUntil { app.browser.prompts.value == 1 }
        assertNoSheet(app, "under the system's prompt")
        meanwhile(app)
        app.answerPrompt(answer)
        if (answer.allowsUse) awaitUntil { app.registry.reports.isNotEmpty() }
        if (answer == PermissionStatus.Denied) {
            // The refusal step belongs to the same request.
            awaitUntil { shown(PermissionPromptTags.PROMPT) }
            onNodeWithTag(PermissionPromptTags.SECONDARY).performClick()
            awaitUntil { !shown(PermissionPromptTags.PROMPT) }
        }
        assertNoSheet(app, "while the registration runs")
        app.sent.complete(Unit)
        if (answer.allowsUse) awaitUntil { app.registry.rows.any { it.active } }
        assertNoSheet(app, "after everything")
    }

    @Test
    fun allowedInThePromptNoSheetFollows() = runComposeUiTest { oneQuestion(PermissionStatus.Granted()) }

    @Test
    fun refusedInThePromptNoTurnOnSheetFollows() = runComposeUiTest { oneQuestion(PermissionStatus.Denied) }

    @Test
    fun aPromptClosedWithoutAnAnswerIsNotFollowedByASheet() = runComposeUiTest { oneQuestion(PermissionStatus.CanAsk) }

    @Test
    fun aHostThatLeavesUnderThePromptAndComesBackDoesNotAskAgain() = runComposeUiTest {
        oneQuestion(PermissionStatus.Granted()) { app ->
            app.pushHost = false
            awaitIdle()
            app.pushHost = true
            awaitIdle()
            assertNoSheet(app, "after the push host came back under the prompt")
        }
    }

    private companion object {
        fun tokens(): TokenPair {
            val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("{\"user_id\":\"alice\"}".encodeToByteArray())
            return TokenPair("eyJhbGciOiJIUzI1NiJ9.$payload.sig-alice", "refresh-alice")
        }
    }
}
