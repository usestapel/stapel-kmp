package stapel.push.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import stapel.network.SessionMode
import stapel.push.DevicePlatform
import stapel.push.InMemoryPushOfferStore
import stapel.push.InMemoryPushStore
import stapel.push.PushController
import stapel.push.PushDependencies
import stapel.push.PushOfferStore
import stapel.push.PushPermission
import stapel.push.PushRationale
import stapel.push.PushRecord
import stapel.push.PushState
import stapel.push.PushStore
import stapel.push.Registration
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
import stapel.session.SessionConfig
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
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

/** The install-then-push flow of [PushOffers]: the state table of the design, the latch, per-account answers. */
@OptIn(ExperimentalCoroutinesApi::class)
class PushOffersTest {
    private class FakePwa(install: PwaInstall, var answer: InstallOutcome = InstallOutcome.Accepted) : StapelPwa {
        val installs = MutableStateFlow(install)
        var prompts = 0

        /** The install dialog stays open until this returns. */
        var dialog: suspend () -> Unit = {}
        override val install: StateFlow<PwaInstall> = installs
        override val update: StateFlow<PwaUpdate> = MutableStateFlow(PwaUpdate.Current)
        override suspend fun requestInstall(): InstallOutcome {
            prompts++
            dialog()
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
        val rationale: Boolean = true,
        val store: PushOfferStore = InMemoryPushOfferStore(),
        val pushStore: PushStore = InMemoryPushStore(),
        val clock: TestClock = TestClock(),
        signedInAs: String? = "alice",
        val installFirst: Boolean = true,
        /** What the offers see of the controller. */
        val seenController: (PushController) -> PushController = { it },
    ) {
        val pwa = FakePwa(install)
        val provider = FakePushProvider(platform = DevicePlatform.Web)
        var rationaleShown = 0

        /** The rationale's answer: true = continue to the prompt, false = "not now". */
        var rationaleAnswer: suspend () -> Boolean = { true }
        val sessions = SessionManager(
            SessionDependencies(
                InMemoryTokenVault(signedInAs?.let { StoredSession(tokensOf(it), SessionKind.Authenticated) }),
                scope.backgroundScope,
                TestClock(),
            ),
            { RefreshOutcome.Transient("offline") },
            SessionConfig(mode = SessionMode.BearerTokens),
        )
        val registry = FakeDeviceRegistry({ (sessions.state.value as? SessionState.Authenticated)?.accountId })
        lateinit var offers: PushOffers
        lateinit var controller: PushController

        suspend fun start(rationaleBound: Boolean = rationale): Flow {
            sessions.restore()
            controller = PushController(
                PushDependencies(
                    provider = provider,
                    registry = registry,
                    sessions = sessions,
                    identity = object : InstallationIdentity {
                        override suspend fun deviceId() = "install-0123456789"
                    },
                    store = pushStore,
                    scope = scope.backgroundScope,
                    rationale = PushRationale {
                        rationaleShown++
                        rationaleAnswer()
                    },
                ),
            )
            offers = PushOffers(
                seenController(controller), pwa, sessions, store, pushStore, clock, scope.backgroundScope,
                rationaleBound = rationaleBound, installFirst = installFirst,
            )
            scope.runCurrent()
            return this
        }

        val registered: Boolean get() = registry.rows.any { it.active && it.fingerprint != null }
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
    fun aSilentSystemIsOfferedNothingUntilItAnswers() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        f.provider.silent = true
        f.start()
        assertNull(f.offers.due.value, "offered on a guess")
        f.provider.answerLate()
        runCurrent()
        assertEquals(PushOffer.Push, f.offers.due.value)
    }

    @Test
    fun aSilenceAfterTheTapIsNotANotNowAndComesBackABoundedNumberOfTimes() = runTest {
        val f = Flow(this, PwaInstall.Installed).start()
        repeat(3) { i ->
            assertEquals(PushOffer.Push, f.offers.due.value, "round ${i + 1}")
            f.provider.silent = true
            f.offers.answer(PushOffer.Push, OfferChoice.Accept)
            runCurrent()
            assertNull(f.offers.due.value, "an accepted offer stays on screen, round ${i + 1}")
            f.provider.answerLate()
            runCurrent()
        }
        assertNull(f.offers.due.value, "a system that is late every time brings the offer back for ever")
        assertEquals(0, f.rationaleShown)
        assertTrue(f.store.load().isEmpty(), "a silence was remembered as not now")
    }

    @Test
    fun aSilenceCountsEvenWhenAnotherReaderWasAnsweredMeanwhile() = runTest {
        val f = Flow(
            this, PwaInstall.Installed,
            seenController = { real ->
                object : PushController by real {
                    override suspend fun enable(): PushState = real.state.value.copy(permissionKnown = false)
                }
            },
        ).start()
        repeat(3) { i ->
            assertEquals(PushOffer.Push, f.offers.due.value, "round ${i + 1}")
            f.offers.answer(PushOffer.Push, OfferChoice.Accept)
            runCurrent()
        }
        assertTrue(f.controller.state.value.permissionKnown)
        assertNull(f.offers.due.value, "a silence that is not counted brings the offer back for ever")
        assertTrue(f.store.load().isEmpty(), "a silence was remembered as not now")
    }

    @Test
    fun oneAccountsSilencesDoNotCountForTheNext() = runTest {
        val f = Flow(this, PwaInstall.Installed).start()
        suspend fun silentTap() {
            f.provider.silent = true
            f.offers.answer(PushOffer.Push, OfferChoice.Accept)
            runCurrent()
            f.provider.answerLate()
            runCurrent()
        }
        repeat(2) { silentTap() }
        f.sessions.adopt(tokensOf("bob"), SessionKind.Authenticated)
        runCurrent()
        assertEquals(PushOffer.Push, f.offers.due.value)
        silentTap()
        assertEquals(PushOffer.Push, f.offers.due.value, "the other account's silences settled this one's offer")
    }

    @Test
    fun anAndroidTabWaitsForAMeaningfulActionThenOffersInstallThenPush() = runTest {
        val f = Flow(this, PwaInstall.Prompt, installFirst = true).start()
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
    fun anAcceptedInstallLeavesThePushOfferToTheInstalledApp() = runTest {
        val f = Flow(this, PwaInstall.Prompt, installFirst = true).start()
        f.offers.meaningfulAction()
        runCurrent()
        f.offers.answer(PushOffer.Install, OfferChoice.Accept)
        runCurrent()
        assertEquals(PwaInstall.Installed, f.pwa.install.value)
        // This page now reads as installed: the push offer follows here too (as in the installed app).
        assertEquals(PushOffer.Push, f.offers.due.value)
    }

    @Test
    fun aDesktopBrowserThatCanInstallIsOfferedPushDirectly() = runTest {
        val f = Flow(this, PwaInstall.Prompt, installFirst = false).start()
        assertNull(f.offers.due.value, "an offer at launch")
        f.offers.meaningfulAction()
        runCurrent()
        assertEquals(PushOffer.Push, f.offers.due.value, "install offered first without installFirst (desktop, or an app with a native build)")
        assertEquals(0, f.pwa.prompts)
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
    fun aBrowserWithoutInstallAndANativeAppOfferPushAfterAMeaningfulAction() = runTest {
        for (installFirst in listOf(true, false)) {
            val f = Flow(this, PwaInstall.Unsupported, installFirst = installFirst).start()
            assertNull(f.offers.due.value)
            f.offers.meaningfulAction()
            runCurrent()
            assertEquals(PushOffer.Push, f.offers.due.value, "installFirst=$installFirst")
        }
    }

    @Test
    fun anOfferIsSettledOncePerProcessAndNotNowIsRememberedPerAccount() = runTest {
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
    fun notNowInTheRationaleQuietsTheOfferAcrossProcesses() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        f.rationaleAnswer = { false }
        f.start()
        f.offers.answer(PushOffer.Push, OfferChoice.Accept)
        runCurrent()
        assertEquals(1, f.rationaleShown)
        assertEquals(0, f.provider.prompts, "the OS prompt after \"not now\"")
        val next = Flow(this, PwaInstall.Installed, store = f.store, clock = TestClock().apply { advance(1.days) }).start()
        assertNull(next.offers.due.value, "\"not now\" in the rationale did not keep the offer quiet")
        val week = Flow(this, PwaInstall.Installed, store = f.store, clock = TestClock().apply { advance(8.days) }).start()
        assertEquals(PushOffer.Push, week.offers.due.value)
    }

    @Test
    fun dontAskAgainIsForGood() = runTest {
        val f = Flow(this, PwaInstall.Installed).start()
        f.offers.answer(PushOffer.Push, OfferChoice.Never)
        val years = Flow(this, PwaInstall.Installed, store = f.store, clock = TestClock().apply { advance(3650.days) }).start()
        assertNull(years.offers.due.value)
    }

    @Test
    fun onlyDontAskAgainAboutPushIsRememberedAsARefusal() = runTest {
        val table = listOf(
            Triple(PwaInstall.Installed, PushOffer.Push, OfferChoice.Never) to true,
            Triple(PwaInstall.Installed, PushOffer.Push, OfferChoice.Later) to false,
            Triple(PwaInstall.Prompt, PushOffer.Install, OfferChoice.Never) to false,
        )
        for ((case, remembered) in table) {
            val (install, offer, choice) = case
            val pushStore = InMemoryPushStore()
            val f = Flow(this, install, pushStore = pushStore).start()
            f.offers.meaningfulAction()
            runCurrent()
            assertEquals(offer, f.offers.due.value)
            f.offers.answer(offer, choice)
            assertEquals(remembered, pushStore.turnedOff, "$case")
        }
    }

    @Test
    fun aStoreThatCannotBeReadMeansNoOfferAndNoCrash() = runTest {
        var locked = true
        val answers = InMemoryPushOfferStore()
        val offerStore = object : PushOfferStore {
            override suspend fun load() = if (locked) error("locked") else answers.load()
            override suspend fun save(answers: Map<String, Long>) = error("locked")
        }
        val lockedPush = object : PushStore {
            override suspend fun load(): PushRecord = if (locked) error("locked") else PushRecord()
            override suspend fun save(record: PushRecord) = Unit
            override suspend fun rememberTurnedOff(off: Boolean) = error("locked")
        }
        for (f in listOf(Flow(this, PwaInstall.Installed, store = offerStore), Flow(this, PwaInstall.Installed, pushStore = lockedPush))) {
            locked = true
            f.start()
            assertNull(f.offers.due.value, "an offer over an opt-out nobody could read")
            locked = false
            f.offers.meaningfulAction()
            runCurrent()
            assertEquals(PushOffer.Push, f.offers.due.value, "the offers stopped for the process")
            locked = true
            f.offers.answer(PushOffer.Push, OfferChoice.Never)
            assertNull(f.offers.due.value)
        }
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

    @Test
    fun pushAlreadyOnAndAllowedIsNotOffered() = runTest {
        val f = Flow(this, PwaInstall.Unsupported).start()
        f.controller.enable()
        runCurrent()
        assertTrue(f.registered)
        val next = Flow(this, PwaInstall.Installed, pushStore = f.pushStore)
        next.provider.osPermission = PushPermission.Granted
        next.start()
        next.offers.meaningfulAction()
        runCurrent()
        assertTrue(next.controller.state.value.enabled)
        assertNull(next.offers.due.value, "push offered to an account that has it on")
    }

    @Test
    fun anAccountThatTurnedPushOffIsNotSilentlyTurnedBackOn() = runTest {
        val f = Flow(this, PwaInstall.Unsupported)
        f.provider.osPermission = PushPermission.Granted
        f.start()
        f.controller.enable()
        f.controller.disable()
        runCurrent()
        f.offers.meaningfulAction()
        runCurrent()
        assertNull(f.offers.due.value, "push offered again to an account that turned it off")
        // The next process, installed from the home screen (an offer at once): still nothing, nothing registered.
        val next = Flow(this, PwaInstall.Installed, pushStore = f.pushStore, store = f.store)
        next.provider.osPermission = PushPermission.Granted
        next.start()
        next.offers.meaningfulAction()
        runCurrent()
        assertNull(next.offers.due.value, "push offered again to an account that turned it off")
        assertTrue(next.registry.rows.isEmpty(), "registered without the person's own switch: ${next.registry.rows}")
    }

    @Test
    fun anInstallationThatTurnedPushOffInTheEarlierStoreFormatIsNotOffered() = runTest {
        val f = Flow(this, PwaInstall.Installed, pushStore = InMemoryPushStore(PushRecord(installationOptedOut = true)))
        f.provider.osPermission = PushPermission.Granted
        f.start()
        f.offers.meaningfulAction()
        runCurrent()
        assertNull(f.offers.due.value, "push offered to an installation that had turned it off")
        assertTrue(f.registry.rows.isEmpty())
    }

    @Test
    fun withThePermissionAlreadyGrantedTheTurnOnSheetAsksAndNothingRegistersWithoutItsTap() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        f.provider.osPermission = PushPermission.Granted
        f.start()
        assertEquals(PushOffer.TurnOn, f.offers.due.value)
        runCurrent()
        assertTrue(!f.registered, "registered before the person's tap")
        f.offers.answer(PushOffer.TurnOn, OfferChoice.Later)
        runCurrent()
        assertTrue(!f.registered)
        assertNull(f.offers.due.value)
        val week = Flow(this, PwaInstall.Installed, store = f.store, clock = TestClock().apply { advance(8.days) })
        week.provider.osPermission = PushPermission.Granted
        week.start()
        assertEquals(PushOffer.TurnOn, week.offers.due.value)
        week.offers.answer(PushOffer.TurnOn, OfferChoice.Accept)
        runCurrent()
        assertTrue(week.registered, "turn on did not register")
        assertEquals(0, week.rationaleShown, "the turn-on sheet is the explanation")
    }

    @Test
    fun thePushStepStaysDueWhileItRunsAndGoesOnWhenItsCallerIsCancelled() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        val tap = CompletableDeferred<Boolean>()
        f.rationaleAnswer = { tap.await() }
        f.start()
        val step = launch { f.offers.answer(PushOffer.Push, OfferChoice.Accept) }
        runCurrent()
        assertEquals(1, f.rationaleShown)
        assertEquals(PushOffer.Push, f.offers.due.value, "cleared while the rationale is open")
        // A second start while it runs is ignored.
        f.offers.answer(PushOffer.Push, OfferChoice.Accept)
        assertEquals(1, f.rationaleShown)
        step.cancel()
        runCurrent()
        // The host is back: the question on screen is still the first one.
        val back = launch { f.offers.answer(PushOffer.Push, OfferChoice.Accept) }
        runCurrent()
        assertEquals(1, f.rationaleShown, "asked a second time")
        tap.complete(true)
        runCurrent()
        assertTrue(back.isCompleted)
        assertTrue(f.registered)
        assertNull(f.offers.due.value)
    }

    @Test
    fun theTurnOnSheetIsGoneWithItsTapWhateverBecomesOfTheRegistration() = runTest {
        for (refused in listOf(false, true)) {
            val f = Flow(this, PwaInstall.Installed)
            f.provider.osPermission = PushPermission.Granted
            f.start()
            assertEquals(PushOffer.TurnOn, f.offers.due.value)
            val sent = CompletableDeferred<Unit>()
            f.registry.gate = { sent.await() }
            if (refused) f.registry.failure = f.registry.transportFailure()
            val tap = launch { f.offers.answer(PushOffer.TurnOn, OfferChoice.Accept) }
            runCurrent()
            assertEquals(1, f.registry.reports.size, "the registration is on its way")
            assertNull(f.offers.due.value, "the sheet waits for the registration")
            f.offers.answer(PushOffer.TurnOn, OfferChoice.Accept)
            f.offers.meaningfulAction()
            // The screen the host was on is gone.
            tap.cancel()
            runCurrent()
            assertNull(f.offers.due.value)
            sent.complete(Unit)
            runCurrent()
            f.offers.meaningfulAction()
            runCurrent()
            assertEquals(1, f.registry.reports.size, "a second tap registered again")
            assertEquals(!refused, f.registered)
            assertNull(f.offers.due.value, "asked again after an answer")
        }
    }

    @Test
    fun theInstallSheetIsGoneWithItsTapWhileTheBrowsersDialogIsOpen() = runTest {
        val f = Flow(this, PwaInstall.Prompt).start()
        f.offers.meaningfulAction()
        runCurrent()
        val dialog = CompletableDeferred<Unit>()
        f.pwa.dialog = { dialog.await() }
        f.pwa.answer = InstallOutcome.Dismissed
        launch { f.offers.answer(PushOffer.Install, OfferChoice.Accept) }
        runCurrent()
        assertEquals(1, f.pwa.prompts)
        assertNull(f.offers.due.value, "the sheet waits under the browser's dialog")
        dialog.complete(Unit)
        runCurrent()
        assertEquals(PushOffer.Push, f.offers.due.value)
    }

    @Test
    fun aRationaleThatIsCancelledDoesNotStopTheOffers() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        f.rationaleAnswer = { throw CancellationException("the screen is gone") }
        f.start()
        f.offers.answer(PushOffer.Push, OfferChoice.Accept)
        runCurrent()
        assertEquals(1, f.rationaleShown, "started again by itself")
        assertEquals(PushOffer.Push, f.offers.due.value)
        f.rationaleAnswer = { true }
        f.offers.answer(PushOffer.Push, OfferChoice.Accept)
        runCurrent()
        assertTrue(f.registered, "no offer runs any more in this process")
    }

    @Test
    fun aStepThatFailsCountsAsAnsweredAndDoesNotStopTheOffers() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        f.rationaleAnswer = { throw NotImplementedError("not an Exception") }
        f.start()
        f.offers.answer(PushOffer.Push, OfferChoice.Accept)
        runCurrent()
        assertNull(f.offers.due.value, "asked again after a failure")
        f.rationaleAnswer = { true }
        f.sessions.adopt(tokensOf("bob"), SessionKind.Authenticated)
        runCurrent()
        assertEquals(PushOffer.Push, f.offers.due.value)
        f.offers.answer(PushOffer.Push, OfferChoice.Accept)
        runCurrent()
        assertTrue(f.registered, "no offer runs any more in this process")
    }

    @Test
    fun theNextAccountNeitherSeesNorAnswersTheFormerOnesRationale() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        val former = CompletableDeferred<Boolean>()
        var open = 0
        f.rationaleAnswer = {
            open++
            try {
                former.await()
            } finally {
                open--
            }
        }
        f.start()
        launch { f.offers.answer(PushOffer.Push, OfferChoice.Accept) }
        runCurrent()
        assertEquals(1, open)
        f.sessions.adopt(tokensOf("bob"), SessionKind.Authenticated)
        runCurrent()
        assertEquals(0, open, "the former account's sheet stays on screen")
        former.complete(false)
        runCurrent()
        assertTrue(!f.registered)
        assertTrue(f.store.load().isEmpty(), "the next account's answer was kept for the former: ${f.store.load()}")
        // Bob is asked on his own.
        assertEquals(PushOffer.Push, f.offers.due.value)
        f.rationaleAnswer = { false }
        f.offers.answer(PushOffer.Push, OfferChoice.Accept)
        runCurrent()
        assertEquals(setOf("Push:bob"), f.store.load().keys)
    }

    @Test
    fun anAccountThatSignsInWhileThePermissionIsReadIsNotTurnedOn() = runTest {
        val read = CompletableDeferred<Unit>()
        var slow = false
        val f = Flow(
            this, PwaInstall.Installed, pushStore = InMemoryPushStore(PushRecord(optedOut = setOf("bob"))),
            seenController = { real ->
                object : PushController by real {
                    // A query to the OS that cannot be cut short.
                    override suspend fun currentPermission(): PushPermission {
                        if (slow) withContext(NonCancellable) { read.await() }
                        return real.currentPermission()
                    }
                }
            },
        )
        f.provider.osPermission = PushPermission.Granted
        f.start()
        assertEquals(PushOffer.TurnOn, f.offers.due.value)
        slow = true
        launch { f.offers.answer(PushOffer.TurnOn, OfferChoice.Accept) }
        runCurrent()
        f.sessions.adopt(tokensOf("bob"), SessionKind.Authenticated)
        runCurrent()
        read.complete(Unit)
        runCurrent()
        assertEquals(setOf("bob"), f.pushStore.load().optedOut, "the former account's tap undid this one's refusal")
        assertTrue(!f.registered, "registered without a tap")
        assertNull(f.offers.due.value)
    }

    @Test
    fun aPermissionAllowedMeanwhileTurnsThePushStepIntoTheTurnOnSheet() = runTest {
        val f = Flow(this, PwaInstall.Installed).start()
        assertEquals(PushOffer.Push, f.offers.due.value)
        // Allowed in the browser's site settings (or another tab) while this page stayed in front.
        f.provider.osPermission = PushPermission.Granted
        f.offers.answer(PushOffer.Push, OfferChoice.Accept)
        runCurrent()
        assertTrue(!f.registered, "push turned on with no tap")
        assertEquals(0, f.rationaleShown)
        assertEquals(PushOffer.TurnOn, f.offers.due.value)
    }

    @Test
    fun aPermissionDeniedMeanwhileDoesNotRunTheTurnOnStep() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        f.provider.osPermission = PushPermission.Granted
        f.start()
        assertEquals(PushOffer.TurnOn, f.offers.due.value)
        f.provider.osPermission = PushPermission.Denied
        f.offers.answer(PushOffer.TurnOn, OfferChoice.Accept)
        runCurrent()
        assertTrue(!f.registered)
        assertTrue(!f.controller.state.value.enabled, "push switched on against a denied permission")
        assertNull(f.offers.due.value)
    }

    @Test
    fun notNowToThePushStepAlsoQuietsTheTurnOnSheet() = runTest {
        val f = Flow(this, PwaInstall.Installed).start()
        f.offers.answer(PushOffer.Push, OfferChoice.Later)
        runCurrent()
        val next = Flow(this, PwaInstall.Installed, store = f.store, clock = f.clock)
        next.provider.osPermission = PushPermission.Granted
        next.start()
        assertNull(next.offers.due.value, "one answer covers both push offers")
    }

    @Test
    fun whileThePushStepRunsAMovedStateDoesNotReplaceTheOffer() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        val tap = CompletableDeferred<Boolean>()
        f.rationaleAnswer = { tap.await() }
        f.start()
        val step = launch { f.offers.answer(PushOffer.Push, OfferChoice.Accept) }
        runCurrent()
        f.provider.osPermission = PushPermission.Granted
        f.controller.currentPermission()
        runCurrent()
        assertEquals(PushOffer.Push, f.offers.due.value, "the offer moved while its step runs")
        tap.complete(true)
        step.join()
    }

    @Test
    fun aMeaningfulActionArmsOnlyTheAccountThatActed() = runTest {
        val f = Flow(this, PwaInstall.Unsupported).start()
        f.offers.meaningfulAction()
        runCurrent()
        assertEquals(PushOffer.Push, f.offers.due.value)
        f.sessions.adopt(tokensOf("bob"), SessionKind.Authenticated)
        runCurrent()
        assertNull(f.offers.due.value, "bob was offered on alice's action")
        f.offers.meaningfulAction()
        runCurrent()
        assertEquals(PushOffer.Push, f.offers.due.value)
    }

    @Test
    fun aSignOutWhileTheRationaleIsOpenRegistersNothing() = runTest {
        val f = Flow(this, PwaInstall.Installed)
        val tap = CompletableDeferred<Boolean>()
        f.rationaleAnswer = { tap.await() }
        f.start()
        val step = launch { f.offers.answer(PushOffer.Push, OfferChoice.Accept) }
        runCurrent()
        assertEquals(1, f.rationaleShown)
        f.sessions.logout()
        runCurrent()
        tap.complete(true)
        step.join()
        runCurrent()
        assertTrue(!f.registered, "registered after the sign-out")
        assertNull(f.offers.due.value)
    }

    private companion object {
        fun tokensOf(account: String): TokenPair {
            val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("{\"user_id\":\"$account\"}".encodeToByteArray())
            return TokenPair("eyJhbGciOiJIUzI1NiJ9.$payload.sig-$account", "refresh-$account")
        }
    }
}
