package stapel.push

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import stapel.network.SessionMode
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionScenario
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.PromptChoice
import stapel.permissions.ScenarioPurpose
import stapel.permissions.SystemAnswer
import stapel.permissions.SystemPermissions
import stapel.permissions.notifications.Notifications
import stapel.push.testing.FakeDeviceRegistry
import stapel.push.testing.FakePushProvider
import stapel.push.testing.pushMessage
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ServerRefusal
import stapel.result.StapelResult
import stapel.result.text.LocaleTag
import stapel.runtime.AppPhase
import stapel.runtime.LocaleProvider
import stapel.runtime.TimeZoneProvider
import stapel.session.InstallationIdentity
import stapel.session.LogoutHook
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.testing.FakeAppLifecycle
import stapel.testing.RecordingLogger
import stapel.testing.TestClock
import stapel.wire.CallAccount
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The token lifecycle of [PushController] (G-P2) and tap routing (G-P3), against the fakes. */
@OptIn(ExperimentalCoroutinesApi::class)
class PushControllerTest {
    private class Harness(
        val scope: TestScope,
        signedInAs: String? = "alice",
        guest: Boolean = false,
        record: PushRecord = PushRecord(),
        platform: DevicePlatform = DevicePlatform.Android,
        osPermission: PushPermission = PushPermission.NotDetermined,
        val options: PushOptions = PushOptions(),
        var rationaleAnswer: Boolean = true,
        val provider: FakePushProvider = FakePushProvider(platform = platform),
        val zone: MutableStateFlow<String> = MutableStateFlow("Europe/Berlin"),
        val clock: TestClock = TestClock(),
        var rationale: Boolean = true,
        /** What the controller sees of [sessions] (a wrapper standing in for another SessionManager implementation). */
        val seenSessions: (SessionManager) -> SessionManager = { it },
        val watch: (PushDeviceRegistry, () -> String?) -> PushDeviceRegistry = { inner, _ -> inner },
        /** The platform's store under test in place of [store]. */
        val platformStore: PushStore? = null,
        /** What the controller sees of [provider]. */
        val seenProvider: (PushProvider) -> PushProvider = { it },
        /** In place of the counting rationale. */
        val ownRationale: PushRationale? = null,
    ) {
        val journal: MutableList<String> = provider.log
        val sessions: SessionManager = SessionManager(
            SessionDependencies(
                InMemoryTokenVault(
                    signedInAs?.let { StoredSession(tokensOf(it), if (guest) SessionKind.Anonymous else SessionKind.Authenticated) },
                ),
                scope.backgroundScope,
                TestClock(),
            ),
            { RefreshOutcome.Transient("offline") },
            SessionConfig(mode = SessionMode.BearerTokens),
        )
        /** While true the controller's store refuses writes (a full quota); [store] keeps what it had. */
        var failSaves = false

        /** While true the store cannot be read (iOS before the first unlock after a restart). */
        var failLoads = false

        /** While true the installation id cannot be read, for the same reason. */
        var failIdentity = false
        val registry = FakeDeviceRegistry(
            account = { (sessions.state.value as? SessionState.Authenticated)?.accountId },
            journal = journal,
        )
        val store = InMemoryPushStore(record)
        val lifecycle = FakeAppLifecycle(AppPhase.Foreground)
        val logger = RecordingLogger()
        var rationaleShown = 0
        val opened = mutableListOf<PushMessage>()
        lateinit var controller: PushController

        init {
            provider.osPermission = osPermission
        }

        suspend fun start(): Harness {
            sessions.restore()
            controller = PushController(
                PushDependencies(
                    provider = seenProvider(provider),
                    registry = watch(registry) { (sessions.state.value as? SessionState.Authenticated)?.accountId },
                    sessions = seenSessions(sessions),
                    identity = object : InstallationIdentity {
                        override suspend fun deviceId() = if (failIdentity) error("locked") else INSTALLATION
                    },
                    store = object : PushStore {
                        override suspend fun load(): PushRecord {
                            if (failLoads) error("locked")
                            return (platformStore ?: store).load()
                        }

                        override suspend fun rememberTurnedOff(off: Boolean) = (platformStore ?: store).rememberTurnedOff(off)

                        override suspend fun save(record: PushRecord) {
                            if (failSaves) error("quota exceeded")
                            (platformStore ?: store).save(record)
                        }
                    },
                    scope = scope.backgroundScope,
                    lifecycle = lifecycle,
                    rationale = ownRationale ?: if (rationale) {
                        PushRationale {
                            rationaleShown++
                            rationaleAnswer
                        }
                    } else {
                        null
                    },
                    openListeners = listOf(PushOpenListener { opened += it }),
                    logger = logger,
                    timeZone = object : TimeZoneProvider {
                        override val timeZoneId: StateFlow<String> = zone
                    },
                    locale = FixedLocale("de-DE"),
                    clock = clock,
                ),
                options,
            )
            scope.runCurrent()
            return this
        }

        suspend fun signIn(account: String) {
            sessions.adopt(tokensOf(account), SessionKind.Authenticated)
            scope.runCurrent()
        }

        fun rowsOf(account: String) = registry.rows.filter { it.account == account }

        val registrations get() = journal.filter { it.startsWith("register:") }

        /** Leaves and returns to the foreground [after] later. */
        fun returnToForeground(after: kotlin.time.Duration = 0.seconds) {
            lifecycle.set(AppPhase.Background)
            scope.runCurrent()
            clock.advance(after)
            lifecycle.set(AppPhase.Foreground)
            scope.runCurrent()
        }

        /** Another browser tab: its own controller, session and lifecycle in memory; [tabStore], provider, registry and clock shared. */
        suspend fun otherTab(tabStore: PushStore = store, account: String = "alice"): Tab {
            val tabSessions = SessionManager(
                SessionDependencies(InMemoryTokenVault(StoredSession(tokensOf(account), SessionKind.Authenticated)), scope.backgroundScope, TestClock()),
                { RefreshOutcome.Transient("offline") },
                SessionConfig(mode = SessionMode.BearerTokens),
            )
            tabSessions.restore()
            val tabLifecycle = FakeAppLifecycle(AppPhase.Foreground)
            val tabController = PushController(
                PushDependencies(
                    provider = provider,
                    registry = registry,
                    sessions = tabSessions,
                    identity = object : InstallationIdentity {
                        override suspend fun deviceId() = INSTALLATION
                    },
                    store = tabStore,
                    scope = scope.backgroundScope,
                    lifecycle = tabLifecycle,
                    rationale = null,
                    openListeners = emptyList(),
                    logger = RecordingLogger(),
                    timeZone = object : TimeZoneProvider {
                        override val timeZoneId: StateFlow<String> = zone
                    },
                    locale = FixedLocale("de-DE"),
                    clock = clock,
                ),
                options,
            )
            scope.runCurrent()
            return Tab(tabController, tabLifecycle, tabSessions)
        }

        /** Leaves and returns to the foreground in [tab] [after] later. */
        fun returnToForeground(tab: Tab, after: kotlin.time.Duration) {
            tab.lifecycle.set(AppPhase.Background)
            scope.runCurrent()
            clock.advance(after)
            tab.lifecycle.set(AppPhase.Foreground)
            scope.runCurrent()
        }
    }

    private class Tab(val controller: PushController, val lifecycle: FakeAppLifecycle, val sessions: SessionManager)

    /**
     * One record shared by tabs, as `localStorage` is: each tab's view emits [PushStore.changes] when another
     * tab saved, as the browser's `storage` event does.
     */
    private class SharedStore(initial: PushRecord) {
        private val backing = InMemoryPushStore(initial)
        private val saves = MutableSharedFlow<Any>(extraBufferCapacity = 16)

        /**
         * A tab's view. [beforeUpdate] sees what an [PushStore.update] would write and runs before its read: another
         * tab's write landing between this tab's check and its save.
         */
        fun view(beforeUpdate: suspend (next: PushRecord) -> Unit = {}): PushStore = object : PushStore {
            override suspend fun load() = backing.load()

            override suspend fun save(record: PushRecord) {
                backing.save(record)
                saves.tryEmit(this)
            }

            override suspend fun update(change: (PushRecord) -> PushRecord): PushRecord {
                beforeUpdate(change(load()))
                val next = change(load())
                save(next)
                return next
            }

            override val changes: Flow<Unit> =
                saves.filter { it !== this }.map { }
        }

        /** Another tab's write. */
        suspend fun write(record: PushRecord) {
            backing.save(record)
            saves.tryEmit(this)
        }

        val record get() = backing.record
    }

    private class FixedLocale(tag: String) : LocaleProvider {
        override val locale: StateFlow<LocaleTag> = MutableStateFlow(LocaleTag(tag))
        override fun setAppLocale(tag: LocaleTag?) = Unit
    }

    // --- whose device it is ----------------------------------------------------------------------

    /** The account each request of the registry is bound to, beside who is signed in when it is made. */
    private class WatchedRegistry(private val inner: PushDeviceRegistry, private val signedIn: () -> String?) : PushDeviceRegistry {
        val calls = mutableListOf<Triple<String, String?, String?>>()

        private suspend fun note(call: String) {
            calls += Triple(call, currentCoroutineContext()[CallAccount]?.id, signedIn())
        }

        override suspend fun register(device: PushDevice) = note("register").let { inner.register(device) }

        override suspend fun unregister(installationId: String) = note("unregister").let { inner.unregister(installationId) }

        override suspend fun status(token: PushToken) = note("status").let { inner.status(token) }
    }

    @Test
    fun everyRequestAboutTheDeviceIsBoundToTheAccountItIsMadeFor() = runTest {
        lateinit var watched: WatchedRegistry
        val h = Harness(this, osPermission = PushPermission.Granted, record = PushRecord(enabled = true), watch = { inner, who -> WatchedRegistry(inner, who).also { watched = it } }).start()
        assertEquals(listOf(INSTALLATION), h.rowsOf("alice").map { it.installationId })
        h.sessions.sessionLost(SessionEnd.AccountChanged)
        h.signIn("bob")
        assertEquals(listOf(INSTALLATION), h.rowsOf("bob").map { it.installationId }, "registered again for the new account")
        h.controller.disable()
        assertTrue(watched.calls.isNotEmpty())
        assertTrue(watched.calls.all { it.second != null && it.second == it.third }, "${watched.calls}")
        assertTrue(watched.calls.any { it.first == "register" && it.second == "alice" } && watched.calls.any { it.first == "register" && it.second == "bob" })
        assertTrue(watched.calls.any { it.first == "unregister" && it.second == "bob" })
    }

    // --- permission: never at launch, rationale first -------------------------------------------

    @Test
    fun neverAsksAtLaunch() = runTest {
        val h = Harness(this).start()
        assertEquals(0, h.provider.prompts)
        assertFalse(h.journal.any { it.startsWith("request:") }, "asked at launch: ${h.journal}")
        assertEquals(0, h.rationaleShown)
        assertEquals(Registration.Off, h.controller.state.value.registration)
        assertEquals(PushPermission.NotDetermined, h.controller.state.value.permission)
    }

    @Test
    fun enableShowsTheRationaleThenThePromptThenRegisters() = runTest {
        val h = Harness(this).start()
        val state = h.controller.enable()
        assertEquals(1, h.rationaleShown)
        assertEquals(1, h.provider.prompts)
        assertEquals(Registration.Registered, state.registration)
        assertTrue(state.enabled)
        assertEquals(listOf(INSTALLATION), h.rowsOf("alice").map { it.installationId })
        assertTrue(h.store.record.enabled)
        assertTrue(h.logger.contains("stapel.push state registered"))
    }

    @Test
    fun aRationaleDeclinedKeepsTheOsPromptUnspent() = runTest {
        val h = Harness(this, rationaleAnswer = false).start()
        val state = h.controller.enable()
        assertEquals(1, h.rationaleShown)
        assertEquals(0, h.provider.prompts, "the one-shot OS prompt was spent on a person who said no")
        assertEquals(PushPermission.NotDetermined, state.permission)
        assertTrue(h.registrations.isEmpty())
    }

    @Test
    fun deniedByTheOsIsBlockedAndNothingIsRegistered() = runTest {
        val h = Harness(this).start()
        h.provider.osAnswer = PushPermission.Denied
        val state = h.controller.enable()
        assertEquals(PushPermission.Denied, state.permission)
        assertEquals(Registration.Blocked, state.registration)
        assertEquals(listOf("register:-denied"), h.registrations, "a denied installation reports itself without a token")
        // Already denied: no rationale, no prompt on the next attempt.
        h.controller.enable()
        assertEquals(1, h.rationaleShown)
        assertEquals(1, h.provider.prompts)
    }

    @Test
    fun afterSignInOnIosIsProvisionalWithoutAPrompt() = runTest {
        val h = Harness(this, signedInAs = null, platform = DevicePlatform.Ios, options = PushOptions(ask = AskPolicy.AfterSignIn)).start()
        assertTrue(h.journal.none { it.startsWith("request:") }, "asked before sign-in")
        h.signIn("alice")
        assertEquals(0, h.provider.prompts)
        assertEquals(0, h.rationaleShown)
        assertEquals(PushPermission.Provisional, h.controller.state.value.permission)
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun afterSignInOnAndroidShowsTheRationaleAndThePromptOnce() = runTest {
        val h = Harness(this, signedInAs = null, options = PushOptions(ask = AskPolicy.AfterSignIn)).start()
        h.signIn("alice")
        assertEquals(1, h.rationaleShown)
        assertEquals(1, h.provider.prompts)
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun afterSignInDoesNotAskAPersonWhoTurnedPushOff() = runTest {
        val h = Harness(this, signedInAs = null, options = PushOptions(ask = AskPolicy.AfterSignIn), record = PushRecord(optedOut = setOf("alice"))).start()
        h.signIn("alice")
        assertEquals(0, h.rationaleShown)
        assertEquals(0, h.provider.prompts)
        assertTrue(h.registrations.isEmpty())
    }

    // --- the OS does not say where the permission stands --------------------------------------------

    private fun silent() = FakePushProvider(platform = DevicePlatform.Android).also { it.silent = true }

    @Test
    fun aSilentSystemEndsEnableWithoutAPromptOrARefusal() = runTest {
        val h = Harness(this, provider = silent()).start()
        val state = h.controller.enable()
        assertFalse(state.permissionKnown)
        assertEquals(Registration.Failed, state.registration)
        assertTrue(state.enabled, "the person's choice is kept")
        assertEquals(0, h.rationaleShown + h.provider.prompts, "asked on a guess")
        assertTrue(h.registrations.isEmpty(), "a silence was reported: ${h.registrations}")
        assertFalse(h.store.turnedOff, "a silence was remembered as push turned off")
    }

    @Test
    fun aSilentSystemIsAskedAgainOnlyByTheBoundedRetries() = runTest {
        val h = Harness(this, provider = silent(), record = PushRecord(enabled = true)).start()
        advanceTimeBy(1.days)
        runCurrent()
        // One by the start's own read, one by its report, one by each of the three waits.
        assertEquals(5, h.journal.count { it == "permission" }, "${h.journal}")
        assertTrue(h.registrations.isEmpty())
        assertEquals(Registration.Failed, h.controller.state.value.registration)
    }

    @Test
    fun aLateAnswerRegistersWithoutAnotherQuestion() = runTest {
        val h = Harness(this, provider = silent(), record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val questions = h.journal.count { it == "permission" }
        h.provider.answerLate()
        runCurrent()
        assertEquals(PushPermission.Granted, h.controller.state.value.permission)
        assertTrue(h.controller.state.value.permissionKnown)
        assertEquals(Registration.Registered, h.controller.state.value.registration)
        assertEquals(questions, h.journal.count { it == "permission" }, "a system that is always late would be asked for ever")
    }

    @Test
    fun aReturnToTheForegroundAsksASilentSystemAgain() = runTest {
        val h = Harness(this, provider = silent(), record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        h.provider.silent = false
        h.returnToForeground()
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun aSilenceOnTheForegroundLeavesARegistrationAsItIs() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        h.provider.silent = true
        h.returnToForeground(after = 1.days)
        assertEquals(Registration.Registered, h.controller.state.value.registration)
        assertEquals(PushPermission.Granted, h.controller.state.value.permission, "the last known permission stays")
        assertFalse(h.controller.state.value.permissionKnown)
        assertEquals(1, h.registrations.size, "a silence was reported: ${h.registrations}")
    }

    @Test
    fun theOfferAfterSignInWaitsForASilentSystemAndIsNotSpent() = runTest {
        val h = Harness(this, signedInAs = null, provider = silent(), options = PushOptions(ask = AskPolicy.AfterSignIn)).start()
        h.signIn("alice")
        assertEquals(0, h.rationaleShown + h.provider.prompts)
        assertTrue("alice" !in h.store.record.offered, "the account's one offer was spent on a silence")
        h.provider.answerLate()
        runCurrent()
        assertEquals(1, h.rationaleShown)
        assertEquals(1, h.provider.prompts)
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    /** A system behind the permissions layer: a status query waits for the test, unless [status] says it at once. */
    private class SlowSystem : PermissionPlatform {
        var status: PermissionStatus? = null
        val questions = mutableListOf<CompletableDeferred<PermissionStatus>>()

        /** What each request answers, the last for every later one. */
        val requests = mutableListOf<PermissionStatus>(PermissionStatus.Granted())
        var requested = 0

        override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus =
            status ?: CompletableDeferred<PermissionStatus>().also { questions += it }.await()

        override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult {
            requested++
            val answer = if (requests.size > 1) requests.removeAt(0) else requests.single()
            if (answer is PermissionStatus.Granted) status = answer
            return PermissionRequestResult(answer, prompted = answer != PermissionStatus.Unknown)
        }

        override suspend fun openSettings(kind: PermissionKind): Boolean = true
    }

    private fun SlowSystem.layer() = SystemPermissions(this, InMemoryPermissionPromptStore())

    @Test
    fun aRequestTheSystemDoesNotAnswerKeepsTheOffer() = runTest {
        val os = SlowSystem().apply {
            status = PermissionStatus.CanAsk
            requests.add(0, PermissionStatus.Unknown)
        }
        val h = Harness(
            this, signedInAs = null, platform = DevicePlatform.Ios, options = PushOptions(ask = AskPolicy.AfterSignIn),
            seenProvider = { it.withPermissions(os.layer()) },
        ).start()
        h.signIn("alice")
        assertEquals(1, os.requested)
        assertTrue("alice" !in h.store.record.offered, "the account's one offer was spent on a silence")
        h.returnToForeground(after = 1.minutes)
        assertEquals(2, os.requested, "the offer did not come back when the system answered")
        assertEquals(Registration.Registered, h.controller.state.value.registration)
        assertTrue("alice" in h.store.record.offered)
    }

    @Test
    fun aSystemThatNeverAnswersTheRequestIsOfferedToABoundedNumberOfTimes() = runTest {
        val os = SlowSystem().apply {
            status = PermissionStatus.CanAsk
            requests[0] = PermissionStatus.Unknown
        }
        val h = Harness(
            this, signedInAs = null, platform = DevicePlatform.Ios, options = PushOptions(ask = AskPolicy.AfterSignIn),
            seenProvider = { it.withPermissions(os.layer()) },
        ).start()
        h.signIn("alice")
        repeat(10) { h.returnToForeground(after = 1.minutes) }
        assertEquals(3, os.requested, "a system that is always late would be asked for ever")
        assertTrue("alice" !in h.store.record.offered, "the next start may offer again")
    }

    @Test
    fun aSilenceInsideTheLayersPromptIsNoNotNow() = runTest {
        val os = SlowSystem().apply { status = PermissionStatus.CanAsk }
        val permissions = Permissions(os, InMemoryPermissionPromptStore(), TestClock())
        val scenario = PermissionScenario("push.after_sign_in", PermissionKind.Notifications, ScenarioPurpose.Essential)
        permissions.attachHost()
        os.requests[0] = PermissionStatus.Unknown
        val h = Harness(
            this, signedInAs = null, options = PushOptions(ask = AskPolicy.AfterSignIn),
            seenProvider = { it.withPermissions(permissions.system) }, ownRationale = permissionsPushRationale(permissions, scenario),
        ).start()
        h.signIn("alice")
        checkNotNull(permissions.prompt.value).answer(PromptChoice.Primary)
        runCurrent()
        assertEquals(1, os.requested)
        assertTrue("alice" !in h.store.record.offered, "the account's one offer was spent on a silence")
        assertFalse(h.store.turnedOff, "a silence was remembered as push turned off")
    }

    @Test
    fun anOlderQuestionDoesNotUndoWhatThePersonJustTurnedOn() = runTest {
        for (late in listOf(null, PermissionStatus.CanAsk)) {
            val os = SlowSystem().apply { status = PermissionStatus.CanAsk }
            val h = Harness(this, seenProvider = { it.withPermissions(os.layer()) }).start()
            os.status = null
            h.returnToForeground(after = 1.minutes)
            assertEquals(1, os.questions.size)
            os.status = PermissionStatus.CanAsk
            h.controller.enable()
            assertEquals(Registration.Registered, h.controller.state.value.registration)
            if (late != null) os.questions.single().complete(late)
            advanceTimeBy(6.seconds)
            runCurrent()
            val state = h.controller.state.value
            assertTrue(state.permissionKnown, "an older silence hid the newer answer (late answer: $late)")
            assertEquals(PushPermission.Granted, state.permission, "late answer: $late")
            assertEquals(Registration.Registered, state.registration, "late answer: $late")
        }
    }

    @Test
    fun anAnswerThatGrewOldWaitingForItsTurnIsNotApplied() = runTest {
        // A provider of the app's own, without the layer's numbering.
        val first = CompletableDeferred<PushPermission?>()
        var slow = false
        val h = Harness(
            this,
            seenProvider = { inner ->
                object : PushProvider by inner {
                    override suspend fun knownPermission(): PushPermission? {
                        if (!slow) return inner.knownPermission()
                        slow = false
                        return first.await()
                    }
                }
            },
        ).start()
        slow = true
        h.returnToForeground(after = 1.minutes)
        h.controller.enable()
        assertEquals(Registration.Registered, h.controller.state.value.registration)
        first.complete(PushPermission.NotDetermined)
        runCurrent()
        assertEquals(PushPermission.Granted, h.controller.state.value.permission)
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun anAnswerThatComesJustAsTheQuestionIsGivenUpIsNotLost() = runTest {
        val late = MutableSharedFlow<PushPermission>(extraBufferCapacity = 1)
        var giveUp = false
        val h = Harness(
            this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted,
            seenProvider = { inner ->
                object : PushProvider by inner {
                    override val permissionAnswers: Flow<PushPermission> get() = late
                    override suspend fun knownPermission(): PushPermission? {
                        if (!giveUp) return inner.knownPermission()
                        late.emit(PushPermission.Denied)
                        yield()
                        return null
                    }
                }
            },
        ).start()
        giveUp = true
        h.returnToForeground(after = 1.minutes)
        assertTrue(h.controller.state.value.permissionKnown, "the answer was heard and dropped")
        assertEquals(PushPermission.Denied, h.controller.state.value.permission)
    }

    @Test
    fun aDismissedSheetDoesNotUndoWhatWasAllowedInTheSettingsMeanwhile() = runTest {
        // Signed out no report follows that would ask the OS once more and hide the mistake.
        for (account in listOf(null, "alice")) {
            val sheet = CompletableDeferred<Boolean>()
            val h = Harness(this, signedInAs = account, ownRationale = PushRationale { sheet.await() }).start()
            val result = async { h.controller.enable() }
            runCurrent()
            h.provider.osPermission = PushPermission.Granted
            h.returnToForeground(after = 1.minutes)
            assertEquals(PushPermission.Granted, h.controller.state.value.permission)
            sheet.complete(false)
            assertEquals(PushPermission.Granted, result.await().permission, "the sheet brought the old permission back ($account)")
            assertEquals(PushPermission.Granted, h.controller.state.value.permission)
            if (account != null) assertEquals(Registration.Registered, h.controller.state.value.registration)
        }
    }

    /** Answers each permission query with the next of [reads]; the inner provider answers once they are used up. */
    private class ScriptedReads(
        private val inner: PushProvider,
        val reads: ArrayDeque<CompletableDeferred<PushPermission?>>,
    ) : PushProvider by inner {
        override suspend fun knownPermission(): PushPermission? = (reads.removeFirstOrNull() ?: return inner.knownPermission()).await()
    }

    @Test
    fun aSilenceDuringEnableIsNeverReadAsNotNowEvenWhenAReportWasAnsweredMeanwhile() = runTest {
        val reads = ArrayDeque<CompletableDeferred<PushPermission?>>()
        val h = Harness(this, seenProvider = { ScriptedReads(it, reads) }).start()
        val own = CompletableDeferred<PushPermission?>()
        val reports = CompletableDeferred<PushPermission?>()
        reads += listOf(own, reports)
        val result = async { h.controller.enable() }
        runCurrent()
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        assertTrue(reads.isEmpty(), "the report has not asked yet")
        own.complete(null)
        runCurrent()
        reports.complete(PushPermission.NotDetermined)
        val state = result.await()
        assertEquals(0, h.rationaleShown + h.provider.prompts)
        assertFalse(state.permissionKnown, "nobody was asked, and the caller reads a \"not now\"")
        assertTrue(h.controller.state.value.permissionKnown, "the state keeps what the OS said")
        assertEquals(Registration.Blocked, h.controller.state.value.registration, "a failure although the permission is known")
    }

    @Test
    fun theReturnFromThePromptAndEnableSendOneReport() = runTest {
        val tap = CompletableDeferred<Boolean>()
        val h = Harness(this, ownRationale = PushRationale { tap.await() }).start()
        val enabling = launch { h.controller.enable() }
        runCurrent()
        h.provider.osPermission = PushPermission.Granted
        h.returnToForeground()
        assertEquals(1, h.registrations.size, "the return to the page reports the new permission")
        tap.complete(true)
        enabling.join()
        assertEquals(1, h.registrations.size, "the same report went out twice")
        assertEquals(Registration.Registered, h.controller.state.value.registration)
        // On its own, turning push on always reports.
        h.controller.enable()
        assertEquals(2, h.registrations.size)
    }

    @Test
    fun aNotNowStaysOneWhenAnotherReadGoesSilentUnderTheSheet() = runTest {
        val reads = ArrayDeque<CompletableDeferred<PushPermission?>>()
        val sheet = CompletableDeferred<Boolean>()
        val h = Harness(this, seenProvider = { ScriptedReads(it, reads) }, ownRationale = PushRationale { sheet.await() }).start()
        val result = async { h.controller.enable() }
        runCurrent()
        reads += CompletableDeferred<PushPermission?>(null as PushPermission?)
        h.returnToForeground(after = 1.minutes)
        assertFalse(h.controller.state.value.permissionKnown)
        sheet.complete(false)
        val state = result.await()
        assertTrue(state.permissionKnown, "the person's \"not now\" was returned as a silence")
        assertEquals(PushPermission.NotDetermined, state.permission)
        assertEquals(0, h.provider.prompts)
    }

    @Test
    fun anAnswerOvertakenByASilenceIsStillTheAnswerReturned() = runTest {
        val reads = ArrayDeque<CompletableDeferred<PushPermission?>>()
        val sheet = CompletableDeferred<Boolean>()
        var loadGate: CompletableDeferred<Unit>? = null
        val kept = InMemoryPushStore(PushRecord())
        val h = Harness(
            this,
            platformStore = object : PushStore by kept {
                override suspend fun load(): PushRecord {
                    loadGate?.await()
                    return kept.load()
                }
            },
            seenProvider = { ScriptedReads(it, reads) },
            ownRationale = PushRationale { sheet.await() },
        ).start()
        val result = async { h.controller.enable() }
        runCurrent()
        // A report holds the lock; it asks the OS only after the person has answered the prompt, and hears nothing.
        val gate = CompletableDeferred<Unit>().also { loadGate = it }
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        reads += CompletableDeferred<PushPermission?>(null as PushPermission?)
        sheet.complete(true)
        runCurrent()
        loadGate = null
        gate.complete(Unit)
        val state = result.await()
        assertTrue(reads.isEmpty(), "the report has not asked")
        assertEquals(1, h.provider.prompts)
        assertTrue(state.permissionKnown)
        assertEquals(PushPermission.Granted, state.permission, "a caller reads \"not now\" from a person who allowed")
    }

    @Test
    fun aSilentRequestKeepsTheOfferEvenWhenAReportWasAnsweredMeanwhile() = runTest {
        val request = CompletableDeferred<Unit>()
        var loadGate: CompletableDeferred<Unit>? = null
        val kept = InMemoryPushStore(PushRecord())
        val h = Harness(
            this, signedInAs = null, platform = DevicePlatform.Ios, options = PushOptions(ask = AskPolicy.AfterSignIn),
            platformStore = object : PushStore by kept {
                override suspend fun load(): PushRecord {
                    loadGate?.await()
                    return kept.load()
                }
            },
            seenProvider = { inner ->
                object : PushProvider by inner {
                    override suspend fun requestKnownPermission(provisional: Boolean): PushPermission? {
                        request.await()
                        return null
                    }
                }
            },
        ).start()
        h.signIn("alice")
        assertTrue("alice" in kept.record.offered, "the offer runs")
        val gate = CompletableDeferred<Unit>().also { loadGate = it }
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        request.complete(Unit)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertTrue("alice" !in kept.record.offered, "the account's one offer was spent on a silence")
    }

    @Test
    fun aSignOutDuringTheForegroundReadRegistersNothingAfterwards() = runTest {
        val reads = ArrayDeque<CompletableDeferred<PushPermission?>>()
        val h = Harness(
            this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted,
            seenProvider = { ScriptedReads(it, reads) },
        ).start()
        assertEquals(1, h.registrations.size)
        val read = CompletableDeferred<PushPermission?>().also { reads += it }
        h.returnToForeground(after = 1.days)
        assertTrue(reads.isEmpty(), "the return to the foreground did not ask")
        h.sessions.logout()
        runCurrent()
        read.complete(PushPermission.Granted)
        runCurrent()
        assertEquals(1, h.registrations.size, "registered after the sign-out: ${h.journal}")
        assertTrue(h.registry.rows.isEmpty())
    }

    @Test
    fun aTapIsRoutedWhileTheSystemKeepsSilent() = runTest {
        // Never answers at all: not even null.
        val inner = FakePushProvider()
        val hanging = object : PushProvider by inner {
            override suspend fun knownPermission(): PushPermission? = awaitCancellation()
        }
        val opened = mutableListOf<PushMessage>()
        val h = Harness(this, signedInAs = null)
        h.sessions.restore()
        val controller = PushController(
            PushDependencies(
                provider = hanging,
                registry = h.registry,
                sessions = h.sessions,
                identity = object : InstallationIdentity {
                    override suspend fun deviceId() = INSTALLATION
                },
                store = h.store,
                scope = backgroundScope,
                openListeners = listOf(PushOpenListener { opened += it }),
            ),
        )
        controller.attach { true }
        runCurrent()
        inner.open(pushMessage())
        runCurrent()
        assertEquals(1, opened.size, "the launch notification waits for the permission")
    }

    // --- registration follows the session ---------------------------------------------------------

    @Test
    fun registersOnEveryStartWhileSignedIn() = runTest {
        val record = PushRecord(enabled = true)
        val first = Harness(this, record = record, osPermission = PushPermission.Granted).start()
        assertEquals(1, first.registrations.size)
        assertEquals(Registration.Registered, first.controller.state.value.registration)
        // A second process start on the same installation registers again (the backend's last_seen).
        val second = Harness(this, record = first.store.record, osPermission = PushPermission.Granted).start()
        assertEquals(1, second.registrations.size)
    }

    @Test
    fun registersOnSignInAfterIntentWasRecordedSignedOut() = runTest {
        val h = Harness(this, signedInAs = null).start()
        assertEquals(Registration.Off, h.controller.enable().registration)
        assertTrue(h.controller.state.value.enabled)
        assertTrue(h.registrations.isEmpty())
        h.signIn("alice")
        assertEquals(Registration.Registered, h.controller.state.value.registration)
        assertEquals(1, h.rowsOf("alice").size)
    }

    @Test
    fun aGuestSessionNeverRegisters() = runTest {
        val h = Harness(this, guest = true, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        h.controller.enable()
        assertTrue(h.registrations.isEmpty(), "a guest registered: ${h.journal}")
        assertEquals(Registration.Off, h.controller.state.value.registration)
        h.signIn("alice")
        assertEquals(1, h.rowsOf("alice").size)
    }

    @Test
    fun aRotatedTokenIsRegistered() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val before = h.registry.rows.single().fingerprint
        val rotated = h.provider.rotate()
        runCurrent()
        assertEquals(rotated.fingerprint, h.registry.rows.single().fingerprint)
        assertNotEquals(before, rotated.fingerprint)
        assertEquals(rotated.fingerprint, h.store.record.registeredFingerprint)
    }

    // --- session end ------------------------------------------------------------------------------

    @Test
    fun explicitSignOutUnregistersWithTheBearerThenDeletesTheToken() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        assertEquals(1, h.rowsOf("alice").size)
        h.journal.clear()
        h.sessions.logout()
        runCurrent()
        assertEquals(listOf("unregister:$INSTALLATION", "delete"), h.journal.filter { it == "delete" || it.startsWith("unregister") })
        assertTrue(h.registry.rows.isEmpty(), "the row survived the sign-out: ${h.registry.rows}")
        assertEquals(1, h.journal.count { it == "delete" }, "the token is deleted once per session end")
        assertEquals(null, h.store.record.registeredFingerprint)
        assertTrue(h.store.record.enabled, "the person's choice survives sign-out")
        assertEquals(Registration.Off, h.controller.state.value.registration)
    }

    @Test
    fun aSessionEndingWithoutASignOutStillDeletesTheToken() = runTest {
        for (cause in listOf(SessionEnd.Revoked, SessionEnd.Expired, SessionEnd.StorageLost)) {
            val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
            val token = h.provider.currentToken
            h.journal.clear()
            h.sessions.sessionLost(cause)
            runCurrent()
            assertEquals(listOf("delete"), h.journal.filter { it == "delete" || it.startsWith("unregister") }, "$cause: ${h.journal}")
            assertEquals(null, h.provider.currentToken, "$cause kept $token")
        }
    }

    @Test
    fun anotherAccountOnTheSameInstallationGetsAFreshTokenAndNoConflict() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val alice = h.registry.rows.single().fingerprint
        h.sessions.logout()
        h.signIn("bob")
        val bob = h.rowsOf("bob").single().fingerprint
        assertNotEquals(alice, bob, "the next account must get a new token")
        assertTrue(h.rowsOf("alice").isEmpty())
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun aRegistrationLeftByADeadProcessForAnotherAccountIsNotReused() = runTest {
        // The process died mid-sign-out: the record still names alice; bob's session starts.
        val h = Harness(
            this,
            signedInAs = "bob",
            record = PushRecord(enabled = true, registeredFingerprint = PushToken("fake-token-1", TokenKind.Fcm, "fake").fingerprint, registeredAccount = "alice"),
            osPermission = PushPermission.Granted,
        ).start()
        val first = h.journal.indexOf("delete")
        val minted = h.journal.indexOf("token")
        assertTrue(first in 0 until minted, "no delete before minting for bob: ${h.journal}")
        assertEquals("bob", h.registry.rows.single().account)
    }

    // --- a record from another device's backup, and one whose fingerprint was dropped by the move ---

    private suspend fun TestScope.restored(record: PushRecord, permission: PushPermission = PushPermission.Granted) =
        Harness(this, record = record, osPermission = permission, options = PushOptions(ask = AskPolicy.AfterSignIn)).start()

    @Test
    fun aRestoredRegistrationKeepsNoDeviceFromRegisteringItsOwnToken() = runTest {
        for (fingerprint in listOf("another device's token", null)) {
            val h = restored(PushRecord(enabled = true, registeredFingerprint = fingerprint, registeredAccount = "alice", sessionAccount = "alice"))
            assertEquals(1, h.registrations.size, "fingerprint $fingerprint: ${h.journal}")
            assertEquals(h.provider.currentToken?.fingerprint, h.rowsOf("alice").single().fingerprint)
            assertEquals(h.provider.currentToken?.fingerprint, h.store.record.registeredFingerprint)
            h.returnToForeground(after = 1.days)
            assertEquals(1, h.registry.rows.size, "reported again, the installation has a second row: ${h.registry.rows}")
        }
    }

    @Test
    fun aDroppedFingerprintBringsNoPushAndNoQuestionToWhoTurnedPushOff() = runTest {
        val h = restored(PushRecord(enabled = true, optedOut = setOf("alice"), offered = setOf("alice"), registeredAccount = "bob"))
        assertTrue(h.registry.rows.isEmpty() && h.registrations.isEmpty(), "${h.journal}")
        assertEquals(0, h.rationaleShown)
        assertFalse(h.controller.state.value.enabled)
    }

    @Test
    fun aDroppedFingerprintStillTakesTheRowOffARegistryWithoutTheDeviceReport() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true, registeredAccount = "alice"), osPermission = PushPermission.Denied)
        h.registry.legacy = true
        h.start()
        assertTrue("unregister:$INSTALLATION" in h.journal, "the row of a device that shows nothing stays: ${h.journal}")
        assertEquals(null, h.store.record.registeredAccount)
    }

    @Test
    fun aStoreThatCannotBeReadAtStartIsReadLaterAndNotWrittenOver() = runTest {
        val record = PushRecord(enabled = true, registeredAccount = "alice", optedOut = setOf("bob"))
        // Before the first unlock the tokens cannot be read either: the session comes up later.
        val h = Harness(this, signedInAs = null, record = record, osPermission = PushPermission.Granted)
        h.failLoads = true
        h.start()
        assertTrue(h.registrations.isEmpty(), "reported on a record it could not read: ${h.journal}")
        assertEquals(record, h.store.record)
        h.failLoads = false
        h.signIn("alice")
        assertEquals(1, h.rowsOf("alice").size, "push stayed off after the store became readable: ${h.journal}")
        assertEquals(setOf("bob"), h.store.record.optedOut)
    }

    private val afterSignIn = PushOptions(ask = AskPolicy.AfterSignIn)

    @Test
    fun aRefusalInAStoreThatCannotBeReadYetIsNeitherAskedAboutNorRegisteredOver() = runTest {
        val table = listOf(
            DevicePlatform.Ios to PushPermission.NotDetermined,
            DevicePlatform.Android to PushPermission.Granted,
            // A report without a token makes a row too.
            DevicePlatform.Android to PushPermission.Denied,
        )
        for ((platform, osPermission) in table) {
            val record = PushRecord(enabled = true, optedOut = setOf("alice"), sessionAccount = "alice")
            val h = Harness(this, record = record, platform = platform, osPermission = osPermission, options = afterSignIn)
            h.failLoads = true
            h.start()
            h.returnToForeground()
            assertFalse(h.journal.any { it.startsWith("request:") }, "asked a person who had refused: ${h.journal}")
            assertEquals(0, h.rationaleShown)
            assertTrue(h.registry.reports.isEmpty(), "registered a person who had refused: ${h.journal}")
            h.failLoads = false
            h.returnToForeground()
            assertEquals(record, h.store.record)
            assertTrue(h.registry.rows.isEmpty(), "${h.registry.rows}")
            assertFalse(h.controller.state.value.enabled)
        }
    }

    @Test
    fun aStoreReadableOnlyAfterTheSignInKeepsPushWorking() = runTest {
        // The session evidence of the previous session is another account's: not a sign-out in another process.
        val h = Harness(this, record = PushRecord(enabled = true, sessionAccount = "bob"), osPermission = PushPermission.Granted)
        h.failLoads = true
        h.start()
        assertTrue(h.registrations.isEmpty())
        h.failLoads = false
        h.returnToForeground()
        assertEquals(1, h.rowsOf("alice").size, "push stopped until the next start: ${h.journal}")
        assertEquals("alice", h.store.record.sessionAccount)
        // Read once, a later failure stops nothing.
        h.failLoads = true
        h.returnToForeground(1.days)
        assertEquals(2, h.registrations.size, "${h.journal}")
    }

    @Test
    fun aTapOnAStoreThatCannotBeReadChangesNothingAndSaysSo() = runTest {
        val record = PushRecord(enabled = true, optedOut = setOf("alice"))
        val h = Harness(this, record = record, osPermission = PushPermission.Granted)
        h.failLoads = true
        h.start()
        assertEquals(Registration.Failed, h.controller.enable().registration)
        assertEquals(Registration.Failed, h.controller.disable().registration)
        assertTrue(h.registry.rows.isEmpty() && "unregister:$INSTALLATION" !in h.journal, "${h.journal}")
        h.failLoads = false
        h.controller.enable()
        assertEquals(1, h.rowsOf("alice").size, "the next tap did not enable push")
    }

    @Test
    fun anUnreadableInstallationIdCrashesNothingAndTheReportIsRetried() = runTest {
        for (permission in listOf(PushPermission.Granted, PushPermission.Denied)) {
            val h = Harness(this, record = PushRecord(enabled = true), osPermission = permission)
            h.failIdentity = true
            h.start()
            assertEquals(Registration.Failed, h.controller.state.value.registration, "$permission")
            assertEquals(Registration.Failed, h.controller.disable().registration)
            assertTrue(h.store.record.optedOut.isEmpty(), "off was recorded while the server may still send")
            h.failIdentity = false
            h.returnToForeground()
            assertEquals(1, h.registry.reports.size, "$permission: ${h.journal}")
            // A sign-out finishes without the id too.
            h.failIdentity = true
            h.sessions.logout()
            runCurrent()
            assertIs<SessionState.Unauthenticated>(h.sessions.state.value)
            assertTrue("delete" in h.journal, "the token outlived the sign-out: ${h.journal}")
        }
    }

    @Test
    fun aReportThatFailedOnTheInstallationIdIsSentByTheRetry() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted)
        h.failIdentity = true
        h.start()
        h.failIdentity = false
        advanceTimeBy(11.seconds)
        runCurrent()
        assertEquals(1, h.rowsOf("alice").size, "never retried: ${h.journal}")
    }

    // --- the choice a device backup carries -------------------------------------------------------------

    /** A device-only store and the preferences of one device; [restored] is another device after a restore of its backup. */
    private class Device(val preferences: FakePushPreferences = FakePushPreferences()) {
        val files = FakeDeviceOnlyStore()
        val store = DeviceOnlyPushStore(files, preferences, EmptyCoroutineContext)

        fun restored() = Device(FakePushPreferences(preferences.record, preferences.offers).also { it.turnedOff = preferences.turnedOff })
    }

    private fun TestScope.on(device: Device, platform: DevicePlatform, osPermission: PushPermission = PushPermission.NotDetermined, account: String = "alice") =
        Harness(this, signedInAs = account, options = afterSignIn, platform = platform, osPermission = osPermission, platformStore = device.store)

    @Test
    fun aNewDeviceWhereTheBackupSaysPushWasTurnedOffWaitsForATap() = runTest {
        for (platform in listOf(DevicePlatform.Ios, DevicePlatform.Android)) {
            val old = Device()
            on(old, platform).start().controller.disable()
            assertNull(old.preferences.record, "an account name where a backup takes it")
            val permission = if (platform == DevicePlatform.Ios) PushPermission.NotDetermined else PushPermission.Granted
            val device = old.restored()
            val h = on(device, platform, permission).start()
            assertFalse(h.journal.any { it.startsWith("request:") }, "$platform asked: ${h.journal}")
            assertEquals(0, h.rationaleShown)
            assertTrue(h.registrations.isEmpty(), "$platform registered: ${h.journal}")
            assertFalse(h.controller.state.value.enabled)
            h.controller.enable()
            assertEquals(1, h.rowsOf("alice").size, "a tap did not turn push on: ${h.journal}")
            assertFalse(device.preferences.turnedOff, "the refusal outlived the tap")
            assertFalse(device.store.load().installationOptedOut)
        }
    }

    @Test
    fun aNewDeviceWithoutARefusalInItsBackupIsANewDevice() = runTest {
        val ios = on(Device().restored(), DevicePlatform.Ios).start()
        assertTrue("request:true" in ios.journal, "${ios.journal}")
        assertEquals(1, ios.rowsOf("alice").size, "quiet delivery on iOS")
        val android = on(Device().restored(), DevicePlatform.Android, PushPermission.Granted).start()
        assertEquals(0, android.rationaleShown)
        assertEquals(1, android.rowsOf("alice").size, "delivery where Android grants notifications by itself")
    }

    @Test
    fun aRefusedOfferIsRememberedAndTurningPushOnForgetsIt() = runTest {
        val device = Device()
        val h = on(device, DevicePlatform.Android)
        h.rationaleAnswer = false
        h.start()
        assertEquals(1, h.rationaleShown)
        assertTrue(device.preferences.turnedOff, "a refused offer is made again on the next device")
        h.rationaleAnswer = true
        h.controller.enable()
        assertFalse(device.preferences.turnedOff)
        // The system's prompt answered with no.
        val denying = Device()
        val d = on(denying, DevicePlatform.Android)
        d.provider.osAnswer = PushPermission.Denied
        d.start()
        assertTrue(denying.preferences.turnedOff)
        // The same after a tap on the switch.
        val tapped = Device()
        val t = Harness(this, platformStore = tapped.store)
        t.provider.osAnswer = PushPermission.Denied
        t.start()
        t.controller.enable()
        assertTrue(tapped.preferences.turnedOff)
    }

    @Test
    fun pushTurnedOffWhileSignedOutIsRememberedToo() = runTest {
        val device = Device()
        Harness(this, signedInAs = null, platformStore = device.store).start().controller.disable()
        assertTrue(device.preferences.turnedOff)
    }

    // --- registry refusals ------------------------------------------------------------------------

    @Test
    fun aConflictIsAnsweredWithOneNewTokenAndOneRetry() = runTest {
        val h = Harness(this, osPermission = PushPermission.Granted)
        h.registry.rows += FakeDeviceRegistry.Row("mallory", "other-install", PushToken("fake-token-1", TokenKind.Fcm, "fake").fingerprint)
        h.start()
        assertEquals(Registration.Registered, h.controller.enable().registration)
        assertEquals(2, h.registrations.size)
        assertEquals("alice", h.registry.rows.last().account)
    }

    @Test
    fun aSecondConflictFailsInsteadOfLooping() = runTest {
        val h = Harness(this, osPermission = PushPermission.Granted)
        for (n in 1..3) h.registry.rows += FakeDeviceRegistry.Row("mallory", "other-install", PushToken("fake-token-$n", TokenKind.Fcm, "fake").fingerprint)
        h.start()
        assertEquals(Registration.Failed, h.controller.enable().registration)
        assertEquals(2, h.registrations.size)
    }

    @Test
    fun anInactiveTokenIsReplacedOnStart() = runTest {
        val first = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val dead = first.provider.currentToken!!
        first.registry.deactivate(dead)
        // Same installation, same provider state, next process start.
        val second = Harness(this, record = first.store.record, osPermission = PushPermission.Granted, provider = first.provider)
        second.registry.rows += first.registry.rows
        second.start()
        assertNotEquals(dead.fingerprint, second.registry.rows.single().fingerprint)
        assertTrue(second.registry.rows.single().active)
    }

    // --- the person's choice and the OS ---------------------------------------------------------------

    @Test
    fun disableUnregistersDeletesAndRemembers() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        h.journal.clear()
        val state = h.controller.disable()
        assertFalse(state.enabled)
        assertEquals(Registration.Off, state.registration)
        assertEquals(listOf("unregister:$INSTALLATION", "delete"), h.journal.filter { it == "delete" || it.startsWith("unregister") })
        assertTrue(h.registry.rows.isEmpty())
        assertEquals(setOf("alice"), h.store.record.optedOut)
        // Next start while signed in registers nothing.
        val next = Harness(this, record = h.store.record, osPermission = PushPermission.Granted).start()
        assertTrue(next.registrations.isEmpty())
    }

    @Test
    fun permissionRevokedInTheSettingsUnregistersAndAReGrantRestores() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        h.lifecycle.set(AppPhase.Background)
        runCurrent()
        h.provider.osPermission = PushPermission.Denied
        h.lifecycle.set(AppPhase.Foreground)
        runCurrent()
        // The installation reports itself denied: the server stops sending, the row (and its token) stays.
        assertEquals("register:-denied", h.registrations.last())
        assertEquals(PushPermission.Denied, h.registry.rows.single().permission)
        assertEquals(Registration.Blocked, h.controller.state.value.registration)
        assertTrue(h.controller.state.value.enabled)
        h.lifecycle.set(AppPhase.Background)
        runCurrent()
        h.provider.osPermission = PushPermission.Granted
        h.lifecycle.set(AppPhase.Foreground)
        runCurrent()
        assertEquals(PushPermission.Granted, h.registry.rows.single().permission)
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    // --- taps and presentation (G-P3) ------------------------------------------------------------------

    @Test
    fun aTapBeforeAttachIsKeptAndOpenedOnce() = runTest {
        val h = Harness(this).start()
        h.provider.open(pushMessage(mapOf("url" to "app://orders/7")))
        runCurrent()
        val links = mutableListOf<String>()
        val handle = h.controller.attach { links += it; true }
        runCurrent()
        assertEquals(listOf("app://orders/7"), links)
        handle.close()
        h.controller.attach { links += it; true }
        runCurrent()
        assertEquals(1, links.size, "the launch notification was opened twice")
        assertTrue(h.logger.contains("stapel.push opened test_message link=opened"))
        assertEquals(1, h.opened.size, "open listeners (mark read) run once per tap")
    }

    @Test
    fun aTapWhoseAddressMatchedStillReachesTheOpener() = runTest {
        val h = Harness(this).start()
        // A cold start on the link without WebHistory: the address matched, the app shows its start screen.
        h.provider.open(pushMessage(mapOf("url" to "https://app.test/app/news/7")), here = true)
        runCurrent()
        val links = mutableListOf<String>()
        h.controller.attach { links += it; true }
        runCurrent()
        // A second tap on the same link while the address went stale.
        h.provider.open(pushMessage(mapOf("url" to "https://app.test/app/news/7")), here = true)
        runCurrent()
        assertEquals(listOf("https://app.test/app/news/7", "https://app.test/app/news/7"), links, "a tap with a matching address was not opened")
        assertEquals(2, h.opened.size)
    }

    @Test
    fun aRefusedLinkFallsBackAndAnAbsentLinkToo() = runTest {
        val h = Harness(this, options = PushOptions(routing = PushRouting(fallbackUri = "app://notifications"))).start()
        val links = mutableListOf<String>()
        h.controller.attach { uri -> links += uri; uri.startsWith("app://") }
        h.provider.open(pushMessage(mapOf("url" to "https://evil.example/phish")))
        h.provider.open(pushMessage())
        runCurrent()
        assertEquals(listOf("https://evil.example/phish", "app://notifications", "app://notifications"), links)
        assertTrue(h.logger.contains("link=refused"))
        assertTrue(h.logger.contains("link=none"))
    }

    @Test
    fun linkKeysAreReadInOrder() = runTest {
        val h = Harness(this, options = PushOptions(routing = PushRouting(linkKeys = listOf("url", "chat_url")))).start()
        val links = mutableListOf<String>()
        h.controller.attach { links += it; true }
        h.provider.open(pushMessage(mapOf("chat_url" to "app://chat/1", "url" to "app://chat/canonical")))
        h.provider.open(pushMessage(mapOf("chat_url" to "app://chat/2")))
        runCurrent()
        assertEquals(listOf("app://chat/canonical", "app://chat/2"), links)
    }

    @Test
    fun receivedIsLoggedAndForwardedAndPresentationAndChannelsReachTheProvider() = runTest {
        val channels = listOf(PushChannelSpec("messages", "Messages", Importance.High), PushChannelSpec("system", "System"))
        val h = Harness(this, options = PushOptions(foreground = ForegroundPresentation.InApp, routing = PushRouting(channels = channels))).start()
        assertEquals(ForegroundPresentation.InApp, h.provider.foreground)
        assertEquals(channels, h.provider.channels)
        val seen = mutableListOf<PushEvent>()
        backgroundScope.launchCollect(h.controller) { seen += it }
        runCurrent()
        h.provider.receive(pushMessage(mapOf("notification_type" to "new_message")), foreground = true)
        runCurrent()
        assertTrue(h.logger.contains("stapel.push received new_message fg=true"))
        assertEquals(1, seen.size)
    }

    @Test
    fun anUnconfiguredProviderIsAWorkingNoOpWithANamedMarker() = runTest {
        val h = Harness(this, provider = FakePushProvider(ProviderAvailability.Unconfigured("google-services.json"))).start()
        assertTrue(h.logger.contains("stapel.push unavailable unconfigured (google-services.json)"))
        val state = h.controller.enable()
        assertEquals(PushPermission.Unsupported, state.permission)
        assertEquals(Registration.Off, state.registration)
        h.sessions.logout()
        assertTrue(h.registrations.isEmpty())
    }

    // --- the device report (K1) ---------------------------------------------------------------------

    @Test
    fun theReportCarriesPermissionZoneLocaleAndVersion() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted, options = PushOptions(appVersion = "2.4.1 (812)")).start()
        val report = h.registry.reports.single()
        assertEquals(PushPermission.Granted, report.permission)
        assertEquals("Europe/Berlin", report.timeZone)
        assertEquals("de-DE", report.locale)
        assertEquals("2.4.1 (812)", report.appVersion)
        assertEquals(INSTALLATION, report.installationId)
    }

    @Test
    fun aZoneThePlatformDoesNotKnowIsLeftOutNeverSent() = runTest {
        for (bogus in listOf("Etc/Unknown", "Factory", "Unknown", "", "  ", "Europe/ Berlin")) {
            val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted, zone = MutableStateFlow(bogus)).start()
            assertEquals(null, h.registry.reports.single().timeZone, "sent '$bogus'")
        }
    }

    @Test
    fun everyRealZoneIsSentOffsetsAndUtcToo() = runTest {
        for (zone in listOf("UTC", "Etc/UTC", "Etc/GMT-3", "America/Argentina/Buenos_Aires")) {
            val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted, zone = MutableStateFlow(zone)).start()
            assertEquals(zone, h.registry.reports.single().timeZone, "dropped '$zone'")
        }
    }

    @Test
    fun aZoneChangeSendsTheReportAgain() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        assertEquals(listOf("Europe/Berlin", "Asia/Tokyo"), h.registry.reports.map { it.timeZone })
    }

    @Test
    fun everyReturnToTheForegroundReportsOutsideTheFreshnessWindow() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        assertEquals(1, h.registrations.size)
        h.returnToForeground(after = 10.minutes)
        assertEquals(2, h.registrations.size, "a return to the foreground did not report")
        // A quick switch back within the window is not a new report; a permission change always is.
        h.returnToForeground(after = 30.seconds)
        assertEquals(2, h.registrations.size)
        h.provider.osPermission = PushPermission.Denied
        h.returnToForeground(after = 1.seconds)
        assertEquals(3, h.registrations.size)
    }

    @Test
    fun everyStartReportsWhateverTheLastAcknowledgementSays() = runTest {
        val clock = TestClock()
        val first = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted, clock = clock).start()
        val second = Harness(this, record = first.store.record, osPermission = PushPermission.Granted, clock = clock, provider = first.provider)
        second.registry.rows += first.registry.rows
        val before = second.registrations.size
        second.start()
        assertEquals(before + 1, second.registrations.size, "a start within the window did not report: ${second.journal}")
    }

    @Test
    fun aReportThatFailsIsRetriedWithBackoffUntilAcknowledged() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted)
        repeat(2) { h.registry.nextRegisterFailures += h.registry.transportFailure() }
        h.start()
        assertEquals(Registration.Failed, h.controller.state.value.registration)
        assertEquals(1, h.registrations.size)
        advanceTimeBy(10.seconds + 1.seconds)
        assertEquals(2, h.registrations.size, "no retry after 10 s")
        advanceTimeBy(30.seconds + 1.seconds)
        assertEquals(3, h.registrations.size, "no retry after 30 s")
        assertEquals(Registration.Registered, h.controller.state.value.registration)
        assertEquals(1, h.rowsOf("alice").size)
        advanceTimeBy(10.minutes)
        assertEquals(3, h.registrations.size, "an acknowledged report was retried")
    }

    @Test
    fun afterTheLastBackoffStepTheNextTriggerTriesAgain() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted)
        h.registry.failure = h.registry.transportFailure()
        h.start()
        advanceTimeBy(5.minutes)
        assertEquals(4, h.registrations.size, "1 + 3 backoff steps: ${h.registrations}")
        advanceTimeBy(30.minutes)
        assertEquals(4, h.registrations.size, "retried past the backoff")
        h.registry.failure = null
        h.returnToForeground()
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun aDeniedInstallationReportsItselfWithoutAToken() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Denied).start()
        val report = h.registry.reports.single()
        assertEquals(null, report.token)
        assertEquals(PushPermission.Denied, report.permission)
        assertFalse(h.journal.contains("token"), "minted a token for a denied installation: ${h.journal}")
        assertEquals(PushPermission.Denied, h.registry.rows.single().permission)
        assertEquals(Registration.Blocked, h.controller.state.value.registration)
    }

    @Test
    fun anOlderRegistryRefusingTheTokenlessReportIsToleratedAndNotRetried() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Denied)
        h.registry.legacy = true
        h.start()
        assertEquals(Registration.Blocked, h.controller.state.value.registration)
        advanceTimeBy(10.minutes)
        assertEquals(1, h.registrations.size, "a settled refusal was retried: ${h.registrations}")
        // Settled for the process: a return to the foreground does not send it again, even out of the window.
        h.returnToForeground(after = 10.minutes)
        h.returnToForeground(after = 2.minutes)
        assertEquals(1, h.registrations.size, "a settled refusal was re-sent on a foreground: ${h.registrations}")
        assertFalse(h.logger.contains("stapel.push failed"))
    }

    @Test
    fun onAnOlderRegistryARevokedPermissionStillRemovesTheRow() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted)
        h.registry.legacy = true
        h.start()
        assertEquals(1, h.registry.rows.size)
        h.provider.osPermission = PushPermission.Denied
        h.returnToForeground()
        assertTrue(h.registry.rows.isEmpty(), "the old server keeps sending to a denied device: ${h.registry.rows}")
    }

    @Test
    fun signOutWaitsForTheReportInFlightThenUnregistersThenDeletes() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        h.registry.gate = { release.await() }
        h.journal.clear()
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        assertEquals(listOf("register:${h.provider.currentToken!!.fingerprint}"), h.registrations, "no report in flight")
        backgroundScope.launch { h.sessions.logout() }
        runCurrent()
        assertFalse(h.journal.any { it.startsWith("unregister") }, "unregistered while a report was in flight: ${h.journal}")
        h.registry.gate = null
        release.complete(Unit)
        runCurrent()
        val order = h.journal.filter { it.startsWith("register") || it.startsWith("unregister") || it == "delete" }
        assertEquals(listOf(order[0], "unregister:$INSTALLATION", "delete"), order)
        assertTrue(h.registry.rows.isEmpty(), "the in-flight report outlived the sign-out: ${h.registry.rows}")
    }

    @Test
    fun signOutUnregistersATokenlessInstallationAndCancelsAPendingRetry() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Denied).start()
        assertEquals(1, h.registry.rows.size)
        h.registry.nextRegisterFailures += h.registry.transportFailure()
        h.returnToForeground(after = 10.minutes)
        assertEquals(Registration.Failed, h.controller.state.value.registration)
        h.journal.clear()
        h.sessions.logout()
        runCurrent()
        assertEquals(listOf("unregister:$INSTALLATION"), h.journal.filter { it.startsWith("unregister") })
        assertTrue(h.registry.rows.isEmpty())
        advanceTimeBy(10.minutes)
        assertTrue(h.registrations.isEmpty(), "a retry ran after the sign-out: ${h.journal}")
    }

    @Test
    fun aCancelledSignOutReportsAgainOnlyAfterResume() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        h.sessions.farewell()
        runCurrent()
        assertTrue(h.registry.rows.isEmpty())
        // Until the session ends or the app cancels the sign-out, nothing registers the row again.
        h.returnToForeground(after = 10.minutes)
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        assertTrue(h.registry.rows.isEmpty(), "a trigger registered the row of an account that is signing out: ${h.journal}")
        // The sign-out did not go on (the server revoke failed, the person stayed): resume reports at once.
        h.controller.resume()
        assertEquals(1, h.rowsOf("alice").size, "the controller stayed dead after a cancelled sign-out: ${h.journal}")
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun aTriggerQueuedBehindTheFarewellDoesNotRegisterAgain() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        h.registry.gate = { release.await() }
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        backgroundScope.launch { h.sessions.logout() }
        runCurrent()
        // A trigger arrives while the farewell waits for the report in flight.
        h.zone.value = "America/New_York"
        runCurrent()
        h.registry.gate = null
        release.complete(Unit)
        runCurrent()
        advanceTimeBy(1.minutes)
        assertTrue(h.registry.rows.isEmpty(), "a row was re-registered after the farewell's unregister: ${h.registry.rows} ${h.journal}")
        assertEquals(null, h.provider.currentToken, "a token minted after the farewell outlived the session")
    }

    @Test
    fun aTokenMintedAfterTheFarewellIsDeletedAtTheSessionEnd() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        h.sessions.farewell()
        runCurrent()
        h.controller.resume()
        val minted = h.provider.currentToken
        assertTrue(minted != null, "resume did not register: ${h.journal}")
        h.journal.clear()
        // The session runs its farewell hooks once per session: this sign-out skips them.
        h.sessions.logout()
        runCurrent()
        assertTrue("delete" in h.journal, "the token minted after the farewell was kept: ${h.journal}")
        assertEquals(null, h.provider.currentToken)
    }

    @Test
    fun aTriggerWhileTheLogoutHooksRunDoesNotRegister() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        // The session still says signed in until every logout hook returned; another hook keeps it there.
        h.sessions.registerLogoutHook {
            delay(100)
            h.zone.value = "Asia/Tokyo"
            delay(1_000)
        }
        val before = h.registrations.size
        backgroundScope.launch { h.sessions.sessionLost(SessionEnd.Expired) }
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(before, h.registrations.size, "a report ran after the session ended: ${h.journal}")
        assertEquals(null, h.provider.currentToken, "a token minted after the session end outlived it")
    }

    @Test
    fun aNewSessionAfterAFarewellIsNotDrained() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        h.sessions.farewell()
        runCurrent()
        // A sign-in adopted over the session that said farewell: that one is no longer leaving.
        h.signIn("bob")
        assertEquals(1, h.rowsOf("bob").size, "${h.journal}")
    }

    @Test
    fun afterSignInIsOfferedOncePerAccount() = runTest {
        val options = PushOptions(ask = AskPolicy.AfterSignIn)
        val h = Harness(this, signedInAs = null, options = options, rationaleAnswer = false).start()
        h.signIn("alice")
        assertEquals(1, h.rationaleShown)
        // "Not now", then the next process start: not offered again.
        val again = Harness(this, signedInAs = "alice", options = options, record = h.store.record, rationaleAnswer = false).start()
        assertEquals(0, again.rationaleShown, "the launch offer fired twice")
        // Another account on the installation gets its own offer.
        again.sessions.logout()
        again.signIn("bob")
        assertEquals(1, again.rationaleShown)
        assertEquals(setOf("alice", "bob"), again.store.record.offered)
    }

    @Test
    fun afterSignInWithoutARationaleNeverPrompts() = runTest {
        val h = Harness(this, signedInAs = null, options = PushOptions(ask = AskPolicy.AfterSignIn), rationale = false).start()
        h.signIn("alice")
        assertEquals(0, h.provider.prompts, "an OS prompt at launch without our explanation")
    }

    @Test
    fun aGrantThroughTheRationaleIsReportedAtOnce() = runTest {
        val h = Harness(this).start()
        h.controller.enable()
        val report = h.registry.reports.single()
        assertEquals(PushPermission.Granted, report.permission)
        assertEquals(h.provider.currentToken, report.token)
    }

    @Test
    fun pushOffIsPerAccountAndOnlyAfterTheServerUnregistered() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        h.registry.failure = h.registry.transportFailure()
        val failed = h.controller.disable()
        assertTrue(failed.enabled, "the switch went off while the server may still send")
        assertEquals(Registration.Failed, failed.registration)
        assertTrue(h.store.record.optedOut.isEmpty())
        h.registry.failure = null
        assertFalse(h.controller.disable().enabled)
        assertEquals(setOf("alice"), h.store.record.optedOut)
        // Bob on the same installation still gets pushes.
        h.sessions.logout()
        h.signIn("bob")
        assertEquals(1, h.rowsOf("bob").size)
        assertTrue(h.controller.state.value.enabled)
        // Alice turning push on again clears her switch.
        h.sessions.logout()
        h.signIn("alice")
        assertFalse(h.controller.state.value.enabled)
        assertTrue(h.rowsOf("alice").isEmpty())
        h.controller.enable()
        assertTrue(h.store.record.optedOut.isEmpty())
        assertEquals(1, h.rowsOf("alice").size)
    }

    // --- review: settlement, retries, refused fields, the earlier store format -----------------------

    @Test
    fun anUpgradedInstallationThatHadTurnedPushOffStaysOffForTheAccountItWasRegisteredFor() = runTest {
        // The earlier store format kept one boolean opt-out for the installation and the account last registered.
        val h = Harness(
            this,
            record = PushRecord(enabled = false, installationOptedOut = true, registeredAccount = "alice"),
            osPermission = PushPermission.Granted,
            options = PushOptions(ask = AskPolicy.AfterSignIn),
        ).start()
        assertTrue(h.registry.rows.isEmpty(), "push turned back on for a person who had turned it off: ${h.registry.rows}")
        assertFalse(h.controller.state.value.enabled)
        assertEquals(0, h.rationaleShown)
        assertEquals(setOf("alice"), h.store.record.optedOut)
        assertTrue("alice" in h.store.record.offered)
        assertFalse(h.store.record.installationOptedOut)
        // Turning push on is the person's to do.
        h.controller.enable()
        assertEquals(1, h.rowsOf("alice").size)
    }

    @Test
    fun anOptOutOfTheEarlierFormatThatNamesNoAccountStaysOnTheInstallation() = runTest {
        // Whose it was cannot be told: bob signs in first after the update, then alice, who had turned it off.
        val options = PushOptions(ask = AskPolicy.AfterSignIn)
        val h = Harness(this, signedInAs = "bob", record = PushRecord(enabled = false, installationOptedOut = true), osPermission = PushPermission.Granted, options = options).start()
        assertTrue(h.registry.rows.isEmpty(), "${h.journal}")
        assertTrue(h.store.record.optedOut.isEmpty(), "bob, who never turned push off, was opted out")
        h.sessions.logout()
        h.signIn("alice")
        runCurrent()
        assertTrue(h.rowsOf("alice").isEmpty(), "alice, who turned push off, gets pushes again: ${h.registry.rows}")
        assertEquals(0, h.rationaleShown, "an account was offered push on an installation that had it off")
        assertTrue(h.store.record.installationOptedOut)
    }

    @Test
    fun enablingWhileSignedOutClearsTheInstallationOptOutForTheNextAccount() = runTest {
        val h = Harness(this, signedInAs = null, record = PushRecord(enabled = false, installationOptedOut = true), osPermission = PushPermission.Granted).start()
        assertFalse(h.controller.state.value.enabled)
        h.controller.enable()
        assertTrue(h.controller.state.value.enabled)
        assertFalse(h.store.record.installationOptedOut)
        h.signIn("bob")
        assertEquals(1, h.rowsOf("bob").size, "the installation's old opt-out silenced the next account after enable(): ${h.journal}")
    }

    @Test
    fun aServerWithoutTheDeviceRegistryIsSettledForTheProcess() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted)
        h.registry.nextRegisterFailures += h.registry.noRegistry()
        h.registry.nextRegisterFailures += h.registry.noRegistry()
        h.start()
        assertEquals(1, h.registrations.size)
        advanceTimeBy(10.minutes)
        assertEquals(1, h.registrations.size, "a settled refusal walked the backoff: ${h.registrations}")
        h.returnToForeground(after = 10.minutes)
        assertEquals(1, h.registrations.size, "a settled refusal was re-sent on a foreground: ${h.registrations}")
        // A changed report is sent again.
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        assertEquals(2, h.registrations.size)
        // A deliberate act sends even a settled report.
        h.controller.enable()
        assertEquals(3, h.registrations.size)
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun aGuestRefusalIsSettledForTheProcess() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted)
        h.registry.nextRegisterFailures += StapelResult.Err(RegistryError.NotAllowed(ServerRefusal(ErrorEnvelope(ErrorCode("error.403.forbidden"), 403))))
        h.start()
        assertEquals(Registration.Off, h.controller.state.value.registration)
        advanceTimeBy(10.minutes)
        h.returnToForeground(after = 10.minutes)
        assertEquals(1, h.registrations.size, "a 403 was re-sent: ${h.registrations}")
    }

    @Test
    fun anotherClientRefusalIsRetriedOnceThenWaitsForTheNextTrigger() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted)
        h.registry.failure = h.registry.clientFailure()
        h.start()
        assertEquals(1, h.registrations.size)
        advanceTimeBy(10.seconds + 1.seconds)
        assertEquals(2, h.registrations.size, "no retry at the first backoff step")
        advanceTimeBy(30.minutes)
        assertEquals(2, h.registrations.size, "a 4xx walked the whole backoff: ${h.registrations}")
        // Not settled: the next trigger sends it, and again retries once.
        h.returnToForeground(after = 1.seconds)
        assertEquals(3, h.registrations.size)
        advanceTimeBy(30.minutes)
        assertEquals(4, h.registrations.size)
        h.registry.failure = null
        h.returnToForeground(after = 1.seconds)
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun aRateLimitIsTransientAndWalksTheBackoff() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted)
        h.registry.failure = h.registry.clientFailure(429, "error.429.throttled")
        h.start()
        advanceTimeBy(5.minutes)
        assertEquals(4, h.registrations.size, "a 429 did not walk the whole backoff: ${h.registrations}")
    }

    @Test
    fun aResumedReportIsSentEvenWhenItWasSettledBeforeTheFarewell() = runTest {
        // A denied installation on an older registry: the tokenless report is settled, and stays the same report.
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Denied)
        h.registry.legacy = true
        h.start()
        assertEquals(1, h.registrations.size)
        h.sessions.farewell()
        runCurrent()
        h.controller.resume()
        assertEquals(2, h.registrations.size, "resume() skipped a report settled before the farewell: ${h.registrations}")
    }

    @Test
    fun aRefusedValueStampedInTheFutureIsNotTrusted() = runTest {
        val clock = TestClock()
        val future = RefusedValue("Europe/Berlin", clock.now() + 1.days, "1.0")
        val h = Harness(this, record = PushRecord(enabled = true, refusedTimeZone = future), osPermission = PushPermission.Granted, clock = clock, options = PushOptions(appVersion = "1.0")).start()
        assertEquals("Europe/Berlin", h.registry.reports.single().timeZone, "a refusal from a clock that went back kept the zone out")
    }

    @Test
    fun aFarewellCutOffBehindAReportStillDrainsTheController() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        h.registry.gate = { release.await() }
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        // The farewell waits for the report in flight past the session's farewell budget (3 s) and is cut off.
        backgroundScope.launch { h.sessions.farewell() }
        advanceTimeBy(4.seconds)
        runCurrent()
        h.registry.gate = null
        release.complete(Unit)
        runCurrent()
        val before = h.registrations.size
        // The sign-out did not go on; nothing registers again until the app resumes.
        h.zone.value = "America/New_York"
        runCurrent()
        assertEquals(before, h.registrations.size, "a trigger after a cut-off farewell registered: ${h.journal}")
        h.controller.resume()
        assertEquals(before + 1, h.registrations.size)
    }

    @Test
    fun aRetrySupersededWhileItWaitsForTheLockDoesNotRun() = runTest {
        val h = Harness(this, osPermission = PushPermission.Granted)
        h.registry.nextRegisterFailures += h.registry.transportFailure()
        h.start()
        h.controller.enable()
        assertEquals(1, h.registrations.size)
        // The retry is due at 10 s; at 5 s enable() holds the lock with a report in flight until 15 s.
        advanceTimeBy(5.seconds)
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        h.registry.gate = { release.await() }
        h.registry.nextRegisterFailures += h.registry.transportFailure()
        backgroundScope.launch { h.controller.enable() }
        advanceTimeBy(10.seconds)
        h.registry.gate = null
        release.complete(Unit)
        runCurrent()
        // That report failed and scheduled its own retry: the one waiting for the lock is superseded.
        assertEquals(2, h.registrations.size, "the superseded retry ran: ${h.registrations}")
        advanceTimeBy(10.seconds + 1.seconds)
        assertEquals(3, h.registrations.size)
    }

    @Test
    fun aSessionEndedByTheReportsOwnRequestFinishesWithinTheHookBudget() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        // The report's request finds the session dead (its refresh is refused): stapel-session tears down inline,
        // inside that request, and waits for the logout hooks.
        h.registry.gate = {
            h.registry.gate = null
            h.sessions.sessionLost(SessionEnd.Revoked)
        }
        val started = testScheduler.currentTime
        var ended = -1L
        backgroundScope.launch {
            h.sessions.state.first { it is SessionState.Unauthenticated }
            ended = testScheduler.currentTime
        }
        h.zone.value = "Asia/Tokyo"
        advanceTimeBy(10.seconds)
        runCurrent()
        assertTrue(ended >= 0 && ended - started < 3_000, "the session end waited out its hook budget: ${ended - started} ms")
        assertEquals(null, h.provider.currentToken, "the token outlived the session")
        assertEquals(null, h.store.record.registeredFingerprint)
        val reports = h.registrations.size
        advanceTimeBy(10.minutes)
        assertEquals(reports, h.registrations.size, "a report ran for the ended session: ${h.journal}")
    }

    @Test
    fun aSessionEndCancelsAReportHangingOnTheNetwork() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val never = kotlinx.coroutines.CompletableDeferred<Unit>()
        h.registry.gate = { never.await() }
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        // Another trigger queues behind the hung report; it must not run for the session that is ending.
        h.returnToForeground(after = 10.minutes)
        val reports = h.registrations.size
        backgroundScope.launch { h.sessions.sessionLost(SessionEnd.Expired) }
        advanceTimeBy(1.seconds)
        runCurrent()
        assertTrue(h.sessions.state.value is SessionState.Unauthenticated, "the session end waited for the hung report")
        assertEquals(null, h.provider.currentToken)
        assertEquals(null, h.store.record.registeredFingerprint, "the bookkeeping waited for the hung report")
        assertEquals(Registration.Off, h.controller.state.value.registration)
        assertEquals(reports, h.registrations.size, "a queued report ran for the ending session: ${h.journal}")
    }

    /** The session cancels a hook that outlives its budget, from any thread: also while the hook takes the free lock. */
    @Test
    fun aSessionEndCutOffAsItTakesTheLockLeavesTheNextAccountAWorkingController() = runTest {
        lateinit var sessionEnd: LogoutHook
        val h = Harness(this, osPermission = PushPermission.Granted, seenSessions = { inner ->
            object : SessionManager by inner {
                override fun registerLogoutHook(hook: LogoutHook): AutoCloseable {
                    sessionEnd = hook
                    return AutoCloseable { }
                }
            }
        }).start()
        backgroundScope.launch {
            currentCoroutineContext().cancel()
            sessionEnd.onSessionEnd(SessionEnd.AccountChanged)
        }
        runCurrent()
        h.signIn("bob")
        val enabled = withTimeoutOrNull(1.minutes) { h.controller.enable() }
        assertEquals(Registration.Registered, enabled?.registration, "null: the controller never answers again")
        assertEquals(1, h.rowsOf("bob").size)
    }

    @Test
    fun aNewTriggerStartsTheBackoffAgain() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted)
        h.registry.failure = h.registry.transportFailure()
        h.start()
        advanceTimeBy(10.seconds + 1.seconds)
        assertEquals(2, h.registrations.size)
        // The next step would be 30 s; a zone change is a new report and starts at the first step.
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        assertEquals(3, h.registrations.size)
        advanceTimeBy(10.seconds + 1.seconds)
        assertEquals(4, h.registrations.size, "the backoff carried on from the earlier report: ${h.registrations}")
    }

    @Test
    fun aDeniedReportHonoursTheForegroundWindow() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Denied).start()
        assertEquals(1, h.registrations.size)
        h.returnToForeground(after = 30.seconds)
        assertEquals(1, h.registrations.size, "an unchanged denied report was repeated within the window")
        h.returnToForeground(after = 10.minutes)
        assertEquals(2, h.registrations.size, "the denied report stopped moving last_seen")
    }

    @Test
    fun aNewSessionNeverFindsThePreviousSessionsReportFresh() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        assertEquals(1, h.registrations.size)
        // The same account signs in again over the live session (a new generation, no session end); its
        // sign-in report fails, and the return to the foreground must not take the old acknowledgement for it.
        h.registry.nextRegisterFailures += h.registry.transportFailure()
        h.signIn("alice")
        assertEquals(2, h.registrations.size)
        h.returnToForeground(after = 1.seconds)
        assertEquals(3, h.registrations.size, "the previous session's acknowledgement covered the new session")
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun theSessionEndForgetsTheAcknowledgementWhateverTheGenerationSays() = runTest {
        // Another SessionManager implementation may number its sessions without ever changing the number. A
        // denied installation's report carries no token, so nothing else in it changes across the session end.
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Denied, seenSessions = { inner ->
            object : SessionManager by inner {
                override val state: StateFlow<SessionState> = inner.state
                    .map { if (it is SessionState.Authenticated) SessionState.Authenticated(1, it.accountId) else it }
                    .stateIn(backgroundScope, SharingStarted.Eagerly, inner.state.value)
            }
        }).start()
        assertEquals(1, h.registrations.size)
        h.sessions.sessionLost(SessionEnd.Expired)
        runCurrent()
        h.registry.nextRegisterFailures += h.registry.transportFailure()
        h.signIn("alice")
        assertEquals(2, h.registrations.size)
        h.returnToForeground(after = 1.seconds)
        assertEquals(3, h.registrations.size, "the ended session's acknowledgement covered the next one")
    }

    @Test
    fun aRefusedZoneIsDroppedResentAndLeftOutForSevenDaysOrUntilTheAppChanges() = runTest {
        val clock = TestClock()
        val v1 = PushOptions(appVersion = "1.0")
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted, clock = clock, options = v1)
        h.registry.refusedTimeZones += "Europe/Berlin"
        h.registry.refusedLocales += "de-DE"
        h.start()
        assertEquals(Registration.Registered, h.controller.state.value.registration, "a bad optional field left the token unregistered")
        // Each refused field is dropped once and the report sent again at once: at most three requests.
        assertEquals(listOf("Europe/Berlin", null, null), h.registry.reports.map { it.timeZone })
        assertEquals(listOf("de-DE", "de-DE", null), h.registry.reports.map { it.locale })
        assertEquals("Europe/Berlin", h.store.record.refusedTimeZone?.value)
        assertEquals("de-DE", h.store.record.refusedLocale?.value)
        // The next process remembers it: one request without the refused values.
        val next = Harness(this, record = h.store.record, osPermission = PushPermission.Granted, clock = clock, options = v1).start()
        assertEquals(1, next.registry.reports.size)
        assertEquals(null, next.registry.reports.single().timeZone)
        assertEquals(null, next.registry.reports.single().locale)
        // Another app version sends it again (the server may have learned it).
        val updated = Harness(this, record = h.store.record, osPermission = PushPermission.Granted, clock = clock, options = PushOptions(appVersion = "1.1")).start()
        assertEquals("Europe/Berlin", updated.registry.reports.first().timeZone)
        // Seven days later too.
        clock.advance(7.days + 1.minutes)
        val later = Harness(this, record = h.store.record, osPermission = PushPermission.Granted, clock = clock, options = v1).start()
        assertEquals("Europe/Berlin", later.registry.reports.first().timeZone)
    }

    @Test
    fun concurrentTriggersAndASignOutLeaveNothingRegistered() = runTest {
        // Real threads: the controller on a multi-threaded scope, triggers from several of them at once.
        withContext(Dispatchers.Default) {
            repeat(5) { round ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val journal = mutableListOf<String>()
                    val provider = FakePushProvider(journal = journal).apply { osPermission = PushPermission.Granted }
                    val sessions = SessionManager(
                        SessionDependencies(InMemoryTokenVault(StoredSession(tokensOf("alice"), SessionKind.Authenticated)), scope, TestClock()),
                        { RefreshOutcome.Transient("offline") },
                        SessionConfig(mode = SessionMode.BearerTokens),
                    )
                    val registry = FakeDeviceRegistry(account = { (sessions.state.value as? SessionState.Authenticated)?.accountId }, journal = journal)
                    val zone = MutableStateFlow("Europe/Berlin")
                    val lifecycle = FakeAppLifecycle(AppPhase.Foreground)
                    sessions.restore()
                    val controller = PushController(
                        PushDependencies(
                            provider = provider,
                            registry = registry,
                            sessions = sessions,
                            identity = object : InstallationIdentity {
                                override suspend fun deviceId() = INSTALLATION
                            },
                            store = InMemoryPushStore(PushRecord(enabled = true)),
                            scope = scope,
                            lifecycle = lifecycle,
                            timeZone = object : TimeZoneProvider {
                                override val timeZoneId: StateFlow<String> = zone
                            },
                            clock = TestClock(),
                        ),
                        PushOptions(retryBackoff = listOf(1.milliseconds, 2.milliseconds)),
                    )
                    withTimeout(10.seconds) { controller.state.first { it.registration == Registration.Registered } }
                    val zones = listOf("Asia/Tokyo", "America/New_York", "Europe/Paris", "Africa/Lagos")
                    val storm = (0 until 8).map { worker ->
                        scope.launch {
                            repeat(50) { i ->
                                if ((worker + i) % 2 == 0) {
                                    zone.value = zones[(worker + i) % zones.size]
                                } else {
                                    lifecycle.set(if (i % 2 == 0) AppPhase.Background else AppPhase.Foreground)
                                }
                                yield()
                            }
                        }
                    }
                    delay(round.toLong())
                    sessions.logout()
                    storm.joinAll()
                    delay(100)
                    val snapshot = journal.toList()
                    val farewell = snapshot.indexOfFirst { it.startsWith("unregister") }
                    assertTrue(farewell >= 0, "round $round: no unregister: $snapshot")
                    assertTrue(snapshot.drop(farewell).none { it.startsWith("register") }, "round $round: registered after the farewell: $snapshot")
                    assertTrue(registry.rows.isEmpty(), "round $round: ${registry.rows}")
                    assertEquals(null, provider.currentToken, "round $round: the token outlived the session")
                } finally {
                    scope.cancel()
                }
            }
        }
    }


    // --- browser tabs: one stored record, a controller per tab ---------------------------------

    @Test
    fun aSecondTabDoesNotUndoTheOptOut() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        assertEquals(1, h.rowsOf("alice").size)
        val tab2 = h.otherTab()
        h.controller.disable()
        runCurrent()
        assertTrue(h.registry.rows.isEmpty())
        assertEquals(setOf("alice"), h.store.record.optedOut)
        h.returnToForeground(tab2, after = 10.minutes)
        assertTrue(h.rowsOf("alice").isEmpty(), "the other tab registered alice again: ${h.journal}")
        assertEquals(setOf("alice"), h.store.record.optedOut, "the other tab overwrote the opt-out")
        assertFalse(tab2.controller.state.value.enabled)
    }

    @Test
    fun aTabsStaleRecordNeverUndoesPushTurnedOnInAnotherTab() = runTest {
        val h = Harness(
            this,
            record = PushRecord(enabled = true, optedOut = setOf("alice")),
            osPermission = PushPermission.Granted,
        ).start()
        val tab2 = h.otherTab()
        tab2.controller.enable()
        runCurrent()
        assertEquals(emptySet(), h.store.record.optedOut)
        // Tab 1 still holds the opt-out in memory; its next write (the registration of the account it signs in
        // as) must keep tab 2's choice.
        h.signIn("bob")
        assertFalse("alice" in h.store.record.optedOut, "tab 1's stale record put the opt-out back: ${h.store.record}")
        assertTrue(h.store.record.enabled)
        assertEquals("bob", h.store.record.registeredAccount)
    }

    @Test
    fun afterSignOutInOneTabTheOtherTabDoesNotRegisterAgain() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val tab2 = h.otherTab()
        assertEquals(1, h.rowsOf("alice").size)
        h.sessions.logout()
        runCurrent()
        assertTrue(h.registry.rows.isEmpty())
        val before = h.journal.size
        h.returnToForeground(tab2, after = 10.minutes)
        val after = h.journal.drop(before)
        assertFalse(after.any { it.startsWith("register:") || it == "token" }, "the other tab re-registered after the sign-out: $after")
    }

    @Test
    fun aRegistrationThatLandsAfterAnotherTabsOptOutIsTakenBackAndTheOptOutKept() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val tab2 = h.otherTab()
        val release = CompletableDeferred<Unit>()
        h.registry.gate = { release.await() }
        // Tab 1's report is in flight when tab 2 turns push off.
        h.returnToForeground(after = 10.minutes)
        assertTrue(h.journal.last().startsWith("register:"), "${h.journal}")
        h.registry.gate = null
        backgroundScope.launch { tab2.controller.disable() }
        runCurrent()
        release.complete(Unit)
        runCurrent()
        assertEquals(setOf("alice"), h.store.record.optedOut, "the late write dropped the other tab's opt-out")
        assertTrue(h.rowsOf("alice").isEmpty(), "the late registration stayed: ${h.registry.rows}")
    }

    @Test
    fun twoTabsReportingAtOnceLeaveOneRowForTheInstallation() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val tab2 = h.otherTab()
        h.provider.rotate()
        runCurrent()
        h.lifecycle.set(AppPhase.Background)
        tab2.lifecycle.set(AppPhase.Background)
        runCurrent()
        h.clock.advance(10.minutes)
        h.lifecycle.set(AppPhase.Foreground)
        tab2.lifecycle.set(AppPhase.Foreground)
        runCurrent()
        assertEquals(1, h.registry.rows.count { it.installationId == INSTALLATION }, "${h.registry.rows}")
        assertEquals(h.registry.rows.single().fingerprint, h.store.record.registeredFingerprint)
    }

    @Test
    fun anotherTabsWriteReachesThisTabWithoutWaitingForItsNextReport() = runTest {
        val shared = SharedStore(PushRecord(enabled = true))
        val h = Harness(this, osPermission = PushPermission.Granted).start()
        val tab1 = h.otherTab(shared.view())
        val tab2 = h.otherTab(shared.view())
        assertTrue(tab2.controller.state.value.enabled)
        tab1.controller.disable()
        runCurrent()
        assertEquals(setOf("alice"), shared.record.optedOut)
        assertFalse(tab2.controller.state.value.enabled, "tab 2 still shows push on")
    }

    @Test
    fun turningPushBackOnInOneTabAfterTheOtherTurnedItOffRegisters() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        assertEquals(1, h.rowsOf("alice").size)
        val tab2 = h.otherTab()
        tab2.controller.disable()
        runCurrent()
        assertTrue(h.registry.rows.isEmpty())
        val state = h.controller.enable()
        runCurrent()
        assertEquals(Registration.Registered, state.registration, "tab 1 drained: ${h.journal}")
        assertEquals(1, h.rowsOf("alice").size, "nothing registered after turning push back on: ${h.journal}")
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        assertEquals("Asia/Tokyo", h.registry.reports.last().timeZone, "tab 1 stopped reporting: ${h.journal}")
    }

    @Test
    fun anotherTabsTakeBackNeverDrainsATabThatSawIt() = runTest {
        val shared = SharedStore(PushRecord(enabled = true))
        val h = Harness(this, osPermission = PushPermission.Granted).start()
        val reporting = h.otherTab(shared.view())
        val choosing = h.otherTab(shared.view())
        val watching = h.otherTab(shared.view())
        val release = CompletableDeferred<Unit>()
        h.registry.gate = { release.await() }
        // A report of one tab is in flight when another turns push off: it lands late and is taken back.
        h.returnToForeground(reporting, after = 10.minutes)
        h.registry.gate = null
        backgroundScope.launch { choosing.controller.disable() }
        runCurrent()
        release.complete(Unit)
        runCurrent()
        assertEquals(setOf("alice"), shared.record.optedOut)
        assertEquals(null, shared.record.registeredAccount, "not taken back: ${h.journal}")
        // Push is turned back on in the choosing tab; the watching tab saw every write and is not drained.
        choosing.controller.enable()
        runCurrent()
        h.returnToForeground(watching, after = 10.minutes)
        assertEquals(Registration.Registered, watching.controller.state.value.registration, "the watching tab drained: ${h.journal}")
    }

    @Test
    fun anotherTabsRefusedReportNeverDrainsThisOne() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        assertEquals(1, h.rowsOf("alice").size)
        val tab2 = h.otherTab()
        // A registry without the device report refuses the denied report of tab 2; its row goes.
        h.registry.legacy = true
        h.provider.osPermission = PushPermission.Denied
        h.returnToForeground(tab2, after = 10.minutes)
        assertTrue(h.rowsOf("alice").isEmpty(), "${h.journal}")
        // Granted again: tab 1 reports its token on its next foreground.
        h.provider.osPermission = PushPermission.Granted
        h.returnToForeground(after = 10.minutes)
        assertEquals(1, h.rowsOf("alice").size, "tab 1 drained after the other tab's refusal: ${h.journal}")
    }

    @Test
    fun anotherTabsNewTokenNeverDrainsThisOne() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val tab2 = h.otherTab()
        val before = h.store.record.registeredFingerprint
        // Tab 2 registers a new token (a rotation, a re-registration with a new fingerprint).
        h.provider.rotate()
        h.returnToForeground(tab2, after = 10.minutes)
        assertNotEquals(before, h.store.record.registeredFingerprint)
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        assertEquals("Asia/Tokyo", h.registry.reports.last().timeZone, "tab 1 stopped reporting: ${h.journal}")
        assertEquals(Registration.Registered, h.controller.state.value.registration)
    }

    @Test
    fun afterAnotherTabsSignOutThisTabsOwnEnableAndDisableSendNothing() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val tab2 = h.otherTab()
        tab2.sessions.logout()
        runCurrent()
        assertTrue(h.registry.rows.isEmpty())
        assertEquals(null, h.store.record.sessionAccount, "the sign-out left no evidence")
        val beforeForeground = h.journal.size
        h.returnToForeground(after = 10.minutes)
        assertEquals(Registration.Off, h.controller.state.value.registration, "the other tab's sign-out was not seen: ${h.journal}")
        assertFalse(h.journal.drop(beforeForeground).any { it == "token" || it.startsWith("register:") }, "a stale tab reported: ${h.journal}")
        val before = h.journal.size
        val stored = h.store.record
        // Not asked yet in this browser: a stale enable() would show the rationale and the prompt.
        h.provider.osPermission = PushPermission.NotDetermined
        h.controller.enable()
        runCurrent()
        h.controller.disable()
        runCurrent()
        assertEquals(emptyList(), h.journal.drop(before).filter { it != "permission" }, "a stale tab acted: ${h.journal}")
        assertEquals(stored, h.store.record, "a stale tab wrote the shared record")
        assertEquals(0, h.rationaleShown, "a stale tab asked for the permission")
        assertTrue(h.registry.rows.isEmpty())
        // Its own session moving on lifts the stop.
        h.provider.osPermission = PushPermission.Granted
        h.signIn("alice")
        assertEquals(1, h.rowsOf("alice").size, "a new sign-in stayed stopped: ${h.journal}")
    }

    @Test
    fun aStaleTabsEnableNeverRegistersUnderTheNextAccountsCookies() = runTest {
        val shared = SharedStore(PushRecord(enabled = true))
        val h = Harness(this, signedInAs = null, osPermission = PushPermission.Granted).start()
        var cookies: String? = "alice"
        h.registry.account = { cookies }
        val tab1 = h.otherTab(shared.view())
        val tab2 = h.otherTab(shared.view())
        assertEquals(1, h.rowsOf("alice").size, "${h.journal}")
        tab2.sessions.logout()
        runCurrent()
        cookies = null
        tab2.sessions.adopt(tokensOf("bob"), SessionKind.Authenticated)
        cookies = "bob"
        runCurrent()
        assertEquals(1, h.rowsOf("bob").size, "${h.journal}")
        tab2.controller.disable()
        runCurrent()
        assertTrue(h.rowsOf("bob").isEmpty())
        assertTrue("bob" in shared.record.optedOut)
        tab1.controller.enable()
        runCurrent()
        assertTrue(h.rowsOf("bob").isEmpty(), "a stale tab registered the device for bob, who turned push off: ${h.journal}")
    }

    @Test
    fun aStaleTabsDisableNeverRemovesTheNextAccountsRow() = runTest {
        val shared = SharedStore(PushRecord(enabled = true))
        val h = Harness(this, signedInAs = null, osPermission = PushPermission.Granted).start()
        var cookies: String? = "alice"
        h.registry.account = { cookies }
        val tab1 = h.otherTab(shared.view())
        val tab2 = h.otherTab(shared.view())
        tab2.sessions.logout()
        runCurrent()
        cookies = null
        tab2.sessions.adopt(tokensOf("bob"), SessionKind.Authenticated)
        cookies = "bob"
        runCurrent()
        assertEquals(1, h.rowsOf("bob").size, "${h.journal}")
        assertEquals("bob", shared.record.sessionAccount)
        tab1.controller.disable()
        runCurrent()
        assertEquals(1, h.rowsOf("bob").size, "a stale tab removed bob's registration: ${h.journal}")
        assertTrue(h.provider.currentToken != null, "a stale tab deleted the shared token")
        assertFalse("alice" in shared.record.optedOut, "a stale tab wrote the shared record")
        // The stale tab signs out at last: bob's row, token and session evidence stay.
        tab1.sessions.logout()
        runCurrent()
        assertEquals(1, h.rowsOf("bob").size, "a stale tab's sign-out removed bob's registration: ${h.journal}")
        assertTrue(h.provider.currentToken != null, "a stale tab's sign-out deleted the shared token")
        assertEquals("bob", shared.record.sessionAccount, "a stale tab's sign-out cleared bob's evidence")
        assertEquals("bob", shared.record.registeredAccount)
    }

    /**
     * Alice signs out in tab 2 and back in there, then tab 2 is closed. Tab 1 stopped when the evidence went
     * null; the evidence names alice again, so the stop is lifted and her sign-out in tab 1 cleans up.
     */
    @Test
    fun aSignOutInATabThatWasStaleOnceStillCleansUp() = runTest {
        val shared = SharedStore(PushRecord(enabled = true))
        val h = Harness(this, signedInAs = null, osPermission = PushPermission.Granted).start()
        var cookies: String? = "alice"
        h.registry.account = { cookies }
        val tab1 = h.otherTab(shared.view())
        val tab2 = h.otherTab(shared.view())
        tab2.sessions.logout()
        runCurrent()
        cookies = null
        tab2.sessions.adopt(tokensOf("alice"), SessionKind.Authenticated)
        cookies = "alice"
        runCurrent()
        assertEquals(1, h.rowsOf("alice").size, "${h.journal}")
        assertEquals("alice", shared.record.sessionAccount)
        // Tab 2 is closed now (it takes no further part). The person signs out in tab 1.
        val mark = h.journal.size
        tab1.sessions.logout()
        runCurrent()
        cookies = null
        val after = h.journal.drop(mark)
        assertTrue(
            h.rowsOf("alice").isEmpty() || "delete" in after,
            "alice signed out, her row and token are both still live: $after rows=${h.registry.rows}",
        )
    }

    @Test
    fun aStaleTabStaysStoppedWhileTheEvidenceNamesAnotherAccount() = runTest {
        val shared = SharedStore(PushRecord(enabled = true))
        val h = Harness(this, signedInAs = null, osPermission = PushPermission.Granted).start()
        var cookies: String? = "alice"
        h.registry.account = { cookies }
        val tab1 = h.otherTab(shared.view())
        val tab2 = h.otherTab(shared.view())
        tab2.sessions.logout()
        runCurrent()
        cookies = null
        tab2.sessions.adopt(tokensOf("bob"), SessionKind.Authenticated)
        cookies = "bob"
        runCurrent()
        assertEquals("bob", shared.record.sessionAccount)
        // Another change of the record reaches tab 1 while it still names bob.
        tab2.controller.disable()
        runCurrent()
        tab2.controller.enable()
        runCurrent()
        assertEquals(1, h.rowsOf("bob").size, "${h.journal}")
        val stored = shared.record
        val mark = h.journal.size
        tab1.controller.enable()
        runCurrent()
        tab1.controller.disable()
        runCurrent()
        assertEquals(emptyList(), h.journal.drop(mark).filter { it != "permission" }, "a stale tab acted: ${h.journal}")
        assertEquals(1, h.rowsOf("bob").size, "a stale tab removed bob's registration: ${h.journal}")
        assertEquals(stored, shared.record, "a stale tab wrote the shared record")
    }

    @Test
    fun aSignOutWrittenBetweenTheEvidenceCheckAndTheSaveIsNotOverwritten() = runTest {
        val shared = SharedStore(PushRecord(enabled = true, sessionAccount = "bob"))
        val h = Harness(this, signedInAs = null, osPermission = PushPermission.Granted).start()
        var cookies: String? = "alice"
        h.registry.account = { cookies }
        var injected = false
        // Tab 1 signs in as alice over bob's evidence; bob's tab signs out between tab 1's check and its save.
        val view = shared.view { next ->
            if (!injected && next.sessionAccount == "alice") {
                injected = true
                shared.write(shared.record.copy(sessionAccount = null))
                cookies = null
            }
        }
        val tab1 = h.otherTab(view)
        runCurrent()
        assertTrue(injected)
        assertEquals(null, shared.record.sessionAccount, "tab 1 wrote alice over the sign-out: ${shared.record}")
        assertTrue(h.rowsOf("alice").isEmpty(), "${h.journal}")
        val mark = h.journal.size
        tab1.controller.enable()
        runCurrent()
        assertEquals(emptyList(), h.journal.drop(mark).filter { it != "permission" }, "a stale tab acted: ${h.journal}")
    }

    @Test
    fun offAndOnAgainInAnotherTabNeverStopsThisOne() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val tab2 = h.otherTab()
        tab2.controller.disable()
        runCurrent()
        val release = CompletableDeferred<Unit>()
        h.registry.gate = { release.await() }
        backgroundScope.launch { tab2.controller.enable() }
        runCurrent()
        h.registry.gate = null
        h.returnToForeground(after = 10.minutes)
        release.complete(Unit)
        runCurrent()
        assertEquals(1, h.rowsOf("alice").size, "${h.journal}")
        val before = h.registrations.size
        h.returnToForeground(after = 10.minutes)
        assertTrue(h.registrations.size > before, "tab 1 stopped on a plain off-and-on in another tab: ${h.journal}")
    }

    @Test
    fun aSignInOfTheSameAccountInAnotherTabNeverStopsThisOne() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val tab2 = h.otherTab()
        tab2.sessions.adopt(tokensOf("alice"), SessionKind.Authenticated)
        runCurrent()
        assertEquals("alice", h.store.record.sessionAccount)
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        assertEquals("Asia/Tokyo", h.registry.reports.last().timeZone, "tab 1 stopped: ${h.journal}")
    }

    @Test
    fun aRecordOfAnEarlierBuildHasNoEvidenceAndStopsNobody() = runTest {
        // Written before the session evidence existed: alice registered, no session account.
        val h = Harness(
            this,
            record = PushRecord(enabled = true, registeredFingerprint = "old", registeredAccount = "alice"),
            osPermission = PushPermission.Granted,
        ).start()
        assertEquals("alice", h.store.record.sessionAccount, "the sign-in did not write its evidence")
        h.zone.value = "Asia/Tokyo"
        runCurrent()
        assertEquals("Asia/Tokyo", h.registry.reports.last().timeZone, "${h.journal}")
        assertEquals(1, h.rowsOf("alice").size)
    }

    @Test
    fun aRegistrationInFlightWhileAnotherTabSignsOutIsTakenBackNotWritten() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        h.registry.gate = { if (calls++ == 0) release.await() }
        // A new token: tab 1's registration in flight would change the stored one.
        h.provider.rotate()
        runCurrent()
        assertTrue(h.journal.last().startsWith("register:"), "${h.journal}")
        val tab2 = h.otherTab()
        // The other tab signs out while tab 1's request runs; its farewell went first, so the row would stay.
        backgroundScope.launch { tab2.sessions.logout() }
        runCurrent()
        val before = h.journal.size
        release.complete(Unit)
        runCurrent()
        val after = h.journal.drop(before)
        assertEquals(null, h.store.record.registeredAccount, "the late registration was written over the sign-out: ${h.store.record}")
        assertEquals(null, h.store.record.sessionAccount)
        assertTrue(after.any { it.startsWith("unregister:") } && "delete" in after, "the late row and token stayed: $after")
        assertEquals(Registration.Off, h.controller.state.value.registration, "${h.journal}")
    }

    @Test
    fun aRegistrationInFlightWhileAnotherAccountSignsInLeavesThatAccountsRowAndToken() = runTest {
        val shared = SharedStore(PushRecord(enabled = true))
        val h = Harness(this, signedInAs = null, osPermission = PushPermission.Granted).start()
        var cookies: String? = "alice"
        h.registry.account = { cookies }
        val tab1 = h.otherTab(shared.view())
        val tab2 = h.otherTab(shared.view())
        val release = CompletableDeferred<Unit>()
        h.registry.gate = { release.await() }
        h.returnToForeground(tab1, after = 10.minutes)
        h.registry.gate = null
        tab2.sessions.logout()
        runCurrent()
        cookies = "bob"
        tab2.sessions.adopt(tokensOf("bob"), SessionKind.Authenticated)
        runCurrent()
        assertEquals("bob", shared.record.sessionAccount)
        val before = h.journal.size
        release.complete(Unit)
        runCurrent()
        val after = h.journal.drop(before)
        assertFalse(after.any { it.startsWith("unregister:") || it == "delete" }, "tab 1 removed bob's row or token: $after")
        assertEquals("bob", shared.record.registeredAccount, "tab 1 wrote its registration over bob's: ${shared.record}")
        assertEquals(Registration.Off, tab1.controller.state.value.registration)
    }

    @Test
    fun aDrainOfThisTabsOwnSignOutIsNotLiftedByEnable() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val hold = CompletableDeferred<Unit>()
        // Another module's farewell keeps the sign-out from going further while it runs.
        h.sessions.registerFarewellHook { hold.await() }
        backgroundScope.launch { h.sessions.logout() }
        runCurrent()
        assertTrue(h.sessions.state.value is SessionState.Authenticated, "the session state moved on too early")
        assertTrue(h.registry.rows.isEmpty())
        val reports = h.registrations.size
        backgroundScope.launch { h.controller.enable() }
        runCurrent()
        assertEquals(reports, h.registrations.size, "enable registered the account that is signing out: ${h.journal}")
        hold.complete(Unit)
        runCurrent()
        assertTrue(h.registry.rows.isEmpty())
    }

    @Test
    fun aRegistrationThisTabClearedItselfIsNeverReadAsAnotherTabsSignOut() = runTest {
        val h = Harness(this, record = PushRecord(enabled = true), osPermission = PushPermission.Granted).start()
        val tab2 = h.otherTab()
        // Tab 1 signs out while its storage refuses writes: its record holds the cleared registration unsaved.
        h.failSaves = true
        h.sessions.logout()
        runCurrent()
        h.failSaves = false
        assertEquals("alice", h.store.record.registeredAccount)
        // Tab 2 signs out too and clears the stored registration; then alice signs in again in tab 1.
        tab2.sessions.logout()
        runCurrent()
        assertEquals(null, h.store.record.registeredAccount)
        h.signIn("alice")
        runCurrent()
        assertEquals(1, h.rowsOf("alice").size, "the fresh sign-in drained on its own sign-out: ${h.journal}")
    }

    @Test
    fun theMergeKeepsAnotherWritersChangesAndRemovesOnlyWhatThisWriterRemoved() {
        val base = PushRecord(enabled = true, optedOut = setOf("carol"), offered = setOf("carol"))
        val mine = base.copy(optedOut = emptySet(), offered = base.offered + "dave", registeredFingerprint = "f1", registeredAccount = "dave")
        val theirs = base.copy(enabled = false, optedOut = setOf("carol", "alice"), refusedLocale = RefusedValue("xx", kotlin.time.Instant.fromEpochMilliseconds(1), null))
        val merged = mergeRecord(base, mine, theirs)
        assertEquals(setOf("alice"), merged.optedOut, "carol was re-enabled here, alice opted out there")
        assertEquals(setOf("carol", "dave"), merged.offered)
        assertFalse(merged.enabled, "this writer did not touch the switch: theirs holds")
        assertEquals("f1" to "dave", merged.registeredFingerprint to merged.registeredAccount)
        assertEquals("xx", merged.refusedLocale?.value)
        assertEquals(theirs, mergeRecord(base, base, theirs))
    }

    private companion object {
        const val INSTALLATION = "install-0123456789"

        fun tokensOf(account: String): TokenPair {
            val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
                .encode("{\"user_id\":\"$account\"}".encodeToByteArray())
            return TokenPair("eyJhbGciOiJIUzI1NiJ9.$payload.sig-$account", "refresh-$account")
        }
    }
}

private fun kotlinx.coroutines.CoroutineScope.launchCollect(controller: PushController, block: (PushEvent) -> Unit) {
    launch { controller.events.collect { block(it) } }
}
