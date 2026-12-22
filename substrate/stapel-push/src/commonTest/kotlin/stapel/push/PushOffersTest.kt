package stapel.push

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.push.testing.FakeDeviceRegistry
import stapel.push.testing.FakePushProvider
import stapel.pwa.InstallOutcome
import stapel.pwa.PushSubscribeResult
import stapel.pwa.PwaInstall
import stapel.pwa.PwaUpdate
import stapel.pwa.StapelPwa
import stapel.pwa.WebPushSubscription
import stapel.session.InstallationIdentity
import stapel.session.RefreshOutcome
import stapel.session.SessionDependencies
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.testing.TestClock
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days

/** The install-then-push flow of [PushOffers]: the state table of the design, the latch, per-account answers. */
@OptIn(ExperimentalCoroutinesApi::class)
class PushOffersTest {
    private class FakePwa(install: PwaInstall, var answer: InstallOutcome = InstallOutcome.Accepted) : StapelPwa {
        val installs = MutableStateFlow(install)
        var prompts = 0
        override val install: StateFlow<PwaInstall> = installs
        override val update: StateFlow<PwaUpdate> = MutableStateFlow(PwaUpdate.Current)
        override suspend fun requestInstall(): InstallOutcome {
            prompts++
            if (answer == InstallOutcome.Accepted) installs.value = PwaInstall.Installed
            return answer
        }
        override fun applyUpdate(): Boolean = false
        override suspend fun checkForUpdate(): Boolean = false
        override suspend fun subscribePush(applicationServerKey: String): PushSubscribeResult = PushSubscribeResult.Unsupported
        override suspend fun currentPushSubscription(): WebPushSubscription? = null
        override suspend fun unsubscribePush(): Boolean = true
    }

    private class Flow(
        val scope: TestScope,
        install: PwaInstall,
        web: Boolean = true,
        val rationale: Boolean = true,
        val store: InMemoryPushOfferStore = InMemoryPushOfferStore(),
        val clock: TestClock = TestClock(),
        signedInAs: String? = "alice",
    ) {
        val pwa = FakePwa(install)
        val provider = FakePushProvider(platform = if (web) DevicePlatform.Web else DevicePlatform.Android)
        var rationaleShown = 0
        val sessions = SessionManager(
            SessionDependencies(
                InMemoryTokenVault(signedInAs?.let { StoredSession(tokensOf(it), SessionKind.Authenticated) }),
                scope.backgroundScope,
                TestClock(),
            ),
            { RefreshOutcome.Transient("offline") },
        )
        private val web = web
        lateinit var offers: PushOffers
        lateinit var controller: PushController

        suspend fun start(rationaleBound: Boolean = rationale): Flow {
            sessions.restore()
            controller = PushController(
                PushDependencies(
                    provider = provider,
                    registry = FakeDeviceRegistry({ (sessions.state.value as? SessionState.Authenticated)?.accountId }),
                    sessions = sessions,
                    identity = object : InstallationIdentity {
                        override suspend fun deviceId() = "install-0123456789"
                    },
                    store = InMemoryPushStore(),
                    scope = scope.backgroundScope,
                    rationale = PushRationale { rationaleShown++; true },
                ),
            )
            offers = PushOffers(controller, pwa, sessions, store, clock, scope.backgroundScope, web = web, rationaleBound = rationaleBound)
            scope.runCurrent()
            return this
        }

    }

    @Test
    fun installedFromTheHomeScreenOffersPushAtOnceAndAllowReportsTheToken() = runTest {
        val f = Flow(this, PwaInstall.Installed).start()
        assertEquals(PushOffer.Push, f.offers.due.value)
        f.offers.answer(PushOffer.Push, OfferChoice.Accept)
        runCurrent()
        assertEquals(1, f.rationaleShown, "our explanation before the browser's prompt")
        assertEquals(Registration.Registered, f.controller.state.value.registration)
        assertNull(f.offers.due.value)
    }

    @Test
    fun anInstallableTabWaitsForAMeaningfulActionThenOffersInstallThenPush() = runTest {
        val f = Flow(this, PwaInstall.Prompt).start()
        assertNull(f.offers.due.value, "an offer at launch")
        f.offers.meaningfulAction()
        runCurrent()
        assertEquals(PushOffer.Install, f.offers.due.value)
        f.pwa.answer = InstallOutcome.Dismissed
        f.offers.answer(PushOffer.Install, OfferChoice.Accept)
        runCurrent()
        assertEquals(1, f.pwa.prompts)
        assertEquals(PushOffer.Push, f.offers.due.value, "install declined: push still offered in an Android tab")
    }

    @Test
    fun anIosSafariTabIsOfferedOnlyTheInstallInstructions() = runTest {
        val f = Flow(this, PwaInstall.IosManual).start()
        f.offers.meaningfulAction()
        runCurrent()
        assertEquals(PushOffer.InstallManual, f.offers.due.value)
        f.offers.answer(PushOffer.InstallManual, OfferChoice.Later)
        runCurrent()
        assertNull(f.offers.due.value, "a tab without web push was offered push")
    }

    @Test
    fun aDesktopBrowserAndANativeAppOfferPushAfterAMeaningfulAction() = runTest {
        for (web in listOf(true, false)) {
            val f = Flow(this, PwaInstall.Unsupported, web = web).start()
            assertNull(f.offers.due.value)
            f.offers.meaningfulAction()
            runCurrent()
            assertEquals(PushOffer.Push, f.offers.due.value, "web=$web")
        }
    }

    @Test
    fun anOfferFiresOncePerProcessAndNotNowIsRememberedPerAccount() = runTest {
        val f = Flow(this, PwaInstall.Installed).start()
        f.offers.answer(PushOffer.Push, OfferChoice.Later)
        runCurrent()
        assertNull(f.offers.due.value)
        // The same process: latched even once "later" has passed.
        f.clock.advance(8.days)
        f.offers.meaningfulAction()
        runCurrent()
        assertNull(f.offers.due.value, "a one-shot offer fired twice")
        // A new process within the week: quiet; after it: offered again.
        val again = Flow(this, PwaInstall.Installed, store = f.store, clock = TestClock()).start()
        assertNull(again.offers.due.value)
        val later = Flow(this, PwaInstall.Installed, store = f.store, clock = TestClock().apply { advance(8.days) }).start()
        assertEquals(PushOffer.Push, later.offers.due.value)
        // Another account on the installation is asked on its own.
        val bob = Flow(this, PwaInstall.Installed, store = f.store, clock = TestClock(), signedInAs = "bob").start()
        assertEquals(PushOffer.Push, bob.offers.due.value)
    }

    @Test
    fun dontAskAgainIsForGood() = runTest {
        val f = Flow(this, PwaInstall.Installed).start()
        f.offers.answer(PushOffer.Push, OfferChoice.Never)
        val years = Flow(this, PwaInstall.Installed, store = f.store, clock = TestClock().apply { advance(3650.days) }).start()
        assertNull(years.offers.due.value)
    }

    @Test
    fun withoutARationaleOrSignedOutNothingIsOffered() = runTest {
        assertNull(Flow(this, PwaInstall.Installed, rationale = false).start().offers.due.value, "the OS prompt would show bare")
        assertNull(Flow(this, PwaInstall.Installed, signedInAs = null).start().offers.due.value)
    }

    @Test
    fun aDeniedPermissionIsNotAskedAgain() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        f.provider.osPermission = PushPermission.Denied
        f.start()
        assertNull(f.offers.due.value)
    }

    private companion object {
        fun tokensOf(account: String): TokenPair {
            val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("{\"user_id\":\"$account\"}".encodeToByteArray())
            return TokenPair("eyJhbGciOiJIUzI1NiJ9.$payload.sig-$account", "refresh-$account")
        }
    }
}
