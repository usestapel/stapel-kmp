package stapel.permissions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

internal class FakeClock(var now: Instant = Instant.fromEpochMilliseconds(1_800_000_000_000)) : Clock {
    override fun now(): Instant = now

    fun advance(by: Duration) {
        now += by
    }
}

/** A platform whose statuses the test sets; a request answers [answers] for the kind (or keeps the status). */
internal class FakePlatform : PermissionPlatform {
    val statuses = mutableMapOf<PermissionKind, PermissionStatus>()
    val answers = mutableMapOf<PermissionKind, PermissionRequestResult>()
    val requests = mutableListOf<PermissionKind>()
    val previousSeen = mutableListOf<SystemAnswer?>()
    var settingsOpened = 0

    override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus {
        previousSeen += previous
        return statuses[kind] ?: PermissionStatus.CanAsk
    }

    override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult {
        requests += kind
        val result = answers[kind] ?: PermissionRequestResult(statuses[kind] ?: PermissionStatus.CanAsk, prompted = false)
        statuses[kind] = result.status
        return result
    }

    override suspend fun openSettings(kind: PermissionKind): Boolean {
        settingsOpened++
        return true
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PermissionsTest {
    private val clock = FakeClock()
    private val platform = FakePlatform()
    private val store = InMemoryPermissionPromptStore()
    private val permissions = Permissions(platform, store, clock)
    private val shown = mutableListOf<Pair<String, PromptStep>>()

    private val messageSent = PermissionScenario("notify.message_sent", PermissionKind.Notifications, ScenarioPurpose.Opportunistic)
    private val questionAsked = PermissionScenario("notify.question_asked", PermissionKind.Notifications, ScenarioPurpose.Opportunistic)
    private val voice = PermissionScenario("chat.voice", PermissionKind.Microphone, ScenarioPurpose.Essential)

    /** A host on screen whose person answers every prompt with [choose]. */
    private fun CoroutineScope.host(choose: (PermissionPrompt) -> PromptChoice) {
        permissions.attachHost()
        launch {
            permissions.prompt.filterNotNull().collect { prompt ->
                shown += prompt.scenario.id to prompt.step
                prompt.answer(choose(prompt))
            }
        }
    }

    private fun TestScope.later(choose: (PermissionPrompt) -> PromptChoice = { PromptChoice.Secondary }) = backgroundScope.host(choose)

    @Test
    fun theFirstTriggerShowsAtOnceThenWaitsItsOwnCooldown() = runTest {
        later()
        assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), permissions.nudge(messageSent))
        val again = assertIs<PermissionOutcome.Suppressed>(permissions.nudge(messageSent))
        assertIs<SuppressReason.Cooldown>(again.reason)
        clock.advance(24.hours)
        assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), permissions.nudge(messageSent))
        assertEquals(listOf("notify.message_sent" to PromptStep.Ask, "notify.message_sent" to PromptStep.Ask), shown)
    }

    @Test
    fun scenariosDoNotShareACooldown() = runTest {
        later()
        permissions.nudge(messageSent)
        assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), permissions.nudge(questionAsked), "another scenario of the same kind shows at once")
    }

    @Test
    fun aRefusalEvolvesSoftThenDestructiveThenNeverPerScenario() = runTest {
        platform.statuses[PermissionKind.Notifications] = PermissionStatus.Denied
        later()
        assertEquals(PermissionOutcome.Dismissed(PromptStep.DeniedSoft), permissions.nudge(messageSent))
        assertIs<PermissionOutcome.Suppressed>(permissions.nudge(messageSent))
        clock.advance(24.hours)
        assertEquals(PermissionOutcome.Dismissed(PromptStep.DeniedDestructive, never = true), permissions.nudge(messageSent))
        clock.advance(100.hours)
        assertEquals(PermissionOutcome.Suppressed(SuppressReason.Never), permissions.nudge(messageSent))
        assertEquals(PermissionOutcome.Dismissed(PromptStep.DeniedSoft), permissions.nudge(questionAsked), "never is per scenario")
        assertEquals(0, platform.settingsOpened)
    }

    @Test
    fun anEssentialScenarioIsNeverSuppressed() = runTest {
        platform.statuses[PermissionKind.Microphone] = PermissionStatus.Denied
        store.save(PermissionPromptState().with(voice, ScenarioRecord(deniedShown = 5, never = true, lastShown = mapOf(PromptStep.DeniedSoft to clock.now))))
        later { PromptChoice.Dismiss }
        repeat(3) { assertEquals(PermissionOutcome.Dismissed(PromptStep.DeniedSoft), permissions.request(voice)) }
        assertEquals(List(3) { "chat.voice" to PromptStep.DeniedSoft }, shown)
    }

    @Test
    fun theOpenSettingsButtonOpensTheSettings() = runTest {
        platform.statuses[PermissionKind.Microphone] = PermissionStatus.Denied
        later { PromptChoice.Primary }
        assertEquals(PermissionOutcome.SettingsOpened(true), permissions.request(voice))
        assertEquals(1, platform.settingsOpened)
    }

    @Test
    fun aGrantOutsideTheLayerResetsTheEvolution() = runTest {
        platform.statuses[PermissionKind.Notifications] = PermissionStatus.Denied
        later()
        permissions.nudge(messageSent)
        clock.advance(24.hours)
        permissions.nudge(messageSent)
        assertTrue(store.state.of(messageSent).never)
        platform.statuses[PermissionKind.Notifications] = PermissionStatus.Granted()
        assertEquals(PermissionOutcome.Granted(PermissionStatus.Granted()), permissions.nudge(messageSent))
        assertFalse(store.state.of(messageSent).never)
        platform.statuses[PermissionKind.Notifications] = PermissionStatus.Denied
        assertEquals(PermissionOutcome.Dismissed(PromptStep.DeniedSoft), permissions.nudge(messageSent), "soft again, at once")
    }

    @Test
    fun continueAsksTheSystemAndAGrantIsTheOutcome() = runTest {
        platform.answers[PermissionKind.Microphone] = PermissionRequestResult(PermissionStatus.Granted(), prompted = true)
        later { PromptChoice.Primary }
        assertEquals(PermissionOutcome.Granted(PermissionStatus.Granted()), permissions.request(voice))
        assertEquals(listOf(PermissionKind.Microphone), platform.requests)
        assertEquals(PermissionOutcome.Granted(PermissionStatus.Granted()), permissions.request(voice), "granted: nothing shown again")
        assertEquals(1, shown.size)
    }

    @Test
    fun aRefusalForGoodContinuesWithTheRefusalStepInTheSameRequest() = runTest {
        platform.answers[PermissionKind.Notifications] = PermissionRequestResult(PermissionStatus.Denied, prompted = true)
        later { PromptChoice.Primary }
        assertEquals(PermissionOutcome.SettingsOpened(true), permissions.nudge(messageSent))
        assertEquals(listOf("notify.message_sent" to PromptStep.Ask, "notify.message_sent" to PromptStep.DeniedSoft), shown)
        assertEquals(SystemAnswer.Final, store.state.answers["notifications"])
    }

    @Test
    fun aRefusalTheSystemWillAskAgainAfterEndsTheRequest() = runTest {
        // Android's first refusal: the status is CanAsk again; no refusal step, the system will ask next time.
        platform.answers[PermissionKind.Microphone] = PermissionRequestResult(PermissionStatus.CanAsk, prompted = true)
        later { PromptChoice.Primary }
        assertEquals(PermissionOutcome.Denied(PermissionStatus.CanAsk), permissions.request(voice))
        assertEquals(1, shown.size)
        assertEquals(SystemAnswer.MayAskAgain, store.state.answers["microphone"])
        permissions.status(PermissionKind.Microphone)
        assertEquals(SystemAnswer.MayAskAgain, platform.previousSeen.last(), "the platform is told what the system answered before")
    }

    @Test
    fun aPromptThatCouldNotBeShownRecordsNothing() = runTest {
        platform.answers[PermissionKind.Microphone] = PermissionRequestResult(PermissionStatus.CanAsk, prompted = false)
        later { PromptChoice.Primary }
        permissions.request(voice)
        assertNull(store.state.answers["microphone"], "no screen to prompt on is not a refusal")
    }

    @Test
    fun oneThingAtATimeRequestsQueueNudgesAreRefused() = runTest {
        permissions.attachHost()
        val first = async { permissions.request(voice) }
        runCurrent()
        val onScreen = assertIs<PermissionPrompt>(permissions.prompt.value)
        assertEquals(PermissionOutcome.Suppressed(SuppressReason.Busy), permissions.nudge(messageSent))
        val camera = PermissionScenario("profile.photo", PermissionKind.Camera, ScenarioPurpose.Essential)
        val second = async { permissions.request(camera) }
        runCurrent()
        assertEquals(onScreen, permissions.prompt.value, "the second request waits behind the first")
        onScreen.answer(PromptChoice.Secondary)
        runCurrent()
        assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), first.await())
        assertEquals("profile.photo", permissions.prompt.value?.scenario?.id)
        permissions.prompt.value?.answer(PromptChoice.Dismiss)
        assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), second.await())
        assertNull(permissions.prompt.value)
    }

    @Test
    fun aTransientMessageHoldsThePromptBack() = runTest {
        permissions.attachHost()
        val toast = permissions.hold()
        val pending = async { permissions.nudge(messageSent) }
        runCurrent()
        assertNull(permissions.prompt.value, "held while the message is on screen")
        toast.close()
        toast.close()
        runCurrent()
        val prompt = assertIs<PermissionPrompt>(permissions.prompt.value)
        prompt.answer(PromptChoice.Secondary)
        assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), pending.await())
    }

    @Test
    fun withoutAHostNudgesAreSuppressedAndEssentialAsksTheSystem() = runTest {
        assertEquals(PermissionOutcome.Suppressed(SuppressReason.NoHost), permissions.nudge(messageSent))
        platform.answers[PermissionKind.Microphone] = PermissionRequestResult(PermissionStatus.Granted(), prompted = true)
        assertEquals(PermissionOutcome.Granted(PermissionStatus.Granted()), permissions.request(voice))
        assertEquals(listOf(PermissionKind.Microphone), platform.requests)
    }

    @Test
    fun aMisconfiguredKindShowsNothingAndAsksNothing() = runTest {
        platform.statuses[PermissionKind.Camera] = PermissionStatus.Misconfigured(listOf("NSCameraUsageDescription"))
        later { PromptChoice.Primary }
        val camera = PermissionScenario("profile.photo", PermissionKind.Camera, ScenarioPurpose.Essential)
        assertEquals(
            PermissionOutcome.Suppressed(SuppressReason.Misconfigured(listOf("NSCameraUsageDescription"))),
            permissions.request(camera),
        )
        assertTrue(shown.isEmpty())
        assertTrue(platform.requests.isEmpty())
    }

    @Test
    fun theAskCapCountsShownAskSteps() = runTest {
        val capped = PermissionScenario("capped", PermissionKind.Camera, ScenarioPurpose.Opportunistic, maxAsks = 2)
        later()
        repeat(2) {
            assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), permissions.nudge(capped))
            clock.advance(25.hours)
        }
        assertEquals(PermissionOutcome.Suppressed(SuppressReason.MaxAsks), permissions.nudge(capped))
    }

    @Test
    fun unsupportedProceedsWithoutAPrompt() = runTest {
        platform.statuses[PermissionKind.PhotosPick] = PermissionStatus.Unsupported(UnsupportedReason.NotNeeded)
        later()
        val pick = PermissionScenario("pick", PermissionKind.PhotosPick, ScenarioPurpose.Essential)
        assertEquals(PermissionOutcome.Granted(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded)), permissions.request(pick))
        assertTrue(shown.isEmpty())
    }

    @Test
    fun theNonePlatformAnswersUnsupported() = runTest {
        val none = Permissions(PermissionPlatform.None, InMemoryPermissionPromptStore(), clock)
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), none.status(PermissionKind.Camera))
        assertTrue(none.request(voice).granted)
    }
}
