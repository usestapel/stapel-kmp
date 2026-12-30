package stapel.permissions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A system that answers a status query only when the test says so; the prompt likewise. */
private class SilentPlatform : PermissionPlatform {
    val questions = mutableListOf<CompletableDeferred<PermissionStatus>>()
    var cancelled = 0
    val prompts = mutableListOf<CompletableDeferred<PermissionRequestResult>>()

    /** Not null: every status query is answered with it at once. */
    var answers: PermissionStatus? = null

    override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus {
        answers?.let { return it }
        val question = CompletableDeferred<PermissionStatus>().also { questions += it }
        try {
            return question.await()
        } catch (e: CancellationException) {
            cancelled++
            throw e
        }
    }

    override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult =
        CompletableDeferred<PermissionRequestResult>().also { prompts += it }.await()

    override suspend fun openSettings(kind: PermissionKind): Boolean = true
}

/** What the layer promises over a system that answers a status query late or never. */
@OptIn(ExperimentalCoroutinesApi::class)
class SilentSystemTest {
    private val platform = SilentPlatform()
    private val store = InMemoryPermissionPromptStore()
    private val permissions = Permissions(platform, store, FakeClock())
    private val system = permissions.system
    private val kind: PermissionKind = PermissionKind.Notifications
    private val tapped = PermissionScenario("push.button", kind, ScenarioPurpose.Essential)
    private val nudged = PermissionScenario("push.after_sign_in", kind, ScenarioPurpose.Opportunistic)
    private val granted = PermissionStatus.Granted()

    @Test
    fun aStatusNobodyAnswersIsUnknownAtTheLimit() = runTest {
        assertEquals(PermissionStatus.Unknown, permissions.status(kind))
        assertEquals(5_000, currentTime)
        assertEquals(PermissionStatus.Unknown, system.statuses.value[kind])
    }

    @Test
    fun theLimitIsASetting() = runTest {
        val short = SystemPermissions(platform, store, statusTimeout = 200.milliseconds)
        assertEquals(PermissionStatus.Unknown, short.status(kind))
        assertEquals(200, currentTime)
        assertFailsWith<IllegalArgumentException> { SystemPermissions(platform, store, statusTimeout = 0.seconds) }
    }

    @Test
    fun anUnknownStatusShowsNoPromptAndLeavesTheScenarioUntouched() = runTest {
        permissions.attachHost()
        for (outcome in listOf(permissions.request(tapped), permissions.nudge(nudged))) {
            assertEquals(PermissionOutcome.Suppressed(SuppressReason.NoAnswer), outcome)
        }
        assertEquals(10_000, currentTime, "each ends at its limit")
        assertNull(permissions.prompt.value)
        assertTrue(platform.prompts.isEmpty(), "the system prompt was shown")
        assertTrue(store.state.answers.isEmpty() && store.state.scenarios.values.all { it == ScenarioRecord() }, "a silence was remembered: ${store.state}")
    }

    @Test
    fun theNextQuestionAfterASilenceAsksTheSystemAgain() = runTest {
        permissions.attachHost()
        permissions.nudge(nudged)
        platform.answers = PermissionStatus.CanAsk
        backgroundScope.launch { permissions.prompt.filterNotNull().first().answer(PromptChoice.Secondary) }
        assertEquals(PermissionOutcome.Dismissed(PromptStep.Ask), permissions.nudge(nudged), "a silence started a cooldown")
    }

    @Test
    fun aLateAnswerReachesWhoeverWatchesTheStatuses() = runTest {
        val seen = mutableListOf<PermissionStatus?>()
        backgroundScope.launch { system.statuses.collect { seen += it[kind] } }
        permissions.status(kind)
        runCurrent()
        platform.questions.single().complete(granted)
        runCurrent()
        assertEquals(listOf(null, PermissionStatus.Unknown, granted), seen)
    }

    @Test
    fun aLateAnswerNeverReplacesANewerOne() = runTest {
        permissions.status(kind)
        val second = async { permissions.status(kind) }
        runCurrent()
        platform.questions[1].complete(PermissionStatus.Denied)
        assertEquals(PermissionStatus.Denied, second.await())
        platform.questions[0].complete(granted)
        runCurrent()
        assertEquals(PermissionStatus.Denied, system.statuses.value[kind])
    }

    @Test
    fun aQuestionOvertakenByANewerOneAnswersWithTheNewerAnswer() = runTest {
        for (late in listOf(null, PermissionStatus.CanAsk)) {
            platform.questions.clear()
            val older = async { system.status(kind) }
            runCurrent()
            val newer = async { system.status(kind) }
            runCurrent()
            platform.questions[1].complete(granted)
            assertEquals(granted, newer.await())
            if (late != null) platform.questions[0].complete(late)
            assertEquals(granted, older.await(), "the older question's answer: $late")
            assertEquals(granted, system.statuses.value[kind])
        }
    }

    @Test
    fun aLateAnswerNeverReplacesWhatThePersonJustSaidInThePrompt() = runTest {
        permissions.status(kind)
        val asked = async { system.request(kind) }
        runCurrent()
        platform.prompts.single().complete(PermissionRequestResult(granted, prompted = true))
        assertEquals(granted, asked.await())
        platform.questions[0].complete(PermissionStatus.CanAsk)
        runCurrent()
        assertEquals(granted, system.statuses.value[kind])
    }

    @Test
    fun anAnswerStillCountsWhenItsCallerIsGone() = runTest {
        val screen = launch { permissions.status(kind) }
        runCurrent()
        screen.cancel()
        runCurrent()
        platform.questions.single().complete(granted)
        runCurrent()
        assertEquals(granted, system.statuses.value[kind])
    }

    @Test
    fun aLateFailureIsNobodysAndAnEarlyOneIsTheCallers() = runTest {
        permissions.status(kind)
        platform.questions[0].completeExceptionally(IllegalStateException("late"))
        runCurrent()
        val waiting = async { assertFailsWith<IllegalStateException> { permissions.status(kind) } }
        runCurrent()
        platform.questions[1].completeExceptionally(IllegalStateException("early"))
        assertEquals("early", waiting.await().message)
    }

    @Test
    fun aSilentSystemKeepsABoundedNumberOfQuestionsOpen() = runTest {
        repeat(10) { permissions.status(kind) }
        runCurrent()
        assertEquals(10, platform.questions.size, "each act asks once, nothing asks on its own")
        assertEquals(4, platform.questions.size - platform.cancelled, "questions left open")
        platform.questions.last().complete(granted)
        runCurrent()
        assertEquals(granted, system.statuses.value[kind])
    }

    @Test
    fun thePromptWaitsForThePersonWithoutALimit() = runTest {
        platform.answers = PermissionStatus.CanAsk
        permissions.attachHost()
        val outcome = async { permissions.request(tapped) }
        runCurrent()
        advanceTimeBy(10.hours)
        checkNotNull(permissions.prompt.value) { "our prompt was taken away" }.answer(PromptChoice.Primary)
        runCurrent()
        advanceTimeBy(10.hours)
        assertFalse(outcome.isCompleted, "the system prompt was given up on")
        platform.prompts.single().complete(PermissionRequestResult(granted, prompted = true))
        assertEquals(PermissionOutcome.Granted(granted), outcome.await())
    }

    @Test
    fun aSystemThatGoesSilentAfterOurPromptIsNoRefusal() = runTest {
        platform.answers = PermissionStatus.CanAsk
        permissions.attachHost()
        val outcome = async { permissions.request(tapped) }
        runCurrent()
        permissions.prompt.value?.answer(PromptChoice.Primary)
        runCurrent()
        platform.prompts.single().complete(PermissionRequestResult(PermissionStatus.Unknown, prompted = false))
        assertEquals(PermissionOutcome.Suppressed(SuppressReason.NoAnswer), outcome.await())
        assertTrue(store.state.answers.isEmpty(), "a silence was recorded as a refusal")
        assertEquals(PermissionStatus.Unknown, system.statuses.value[kind], "observers keep an answer the system no longer gives")
    }

    @Test
    fun aSilenceFreesTheQueue() = runTest {
        val first = async { permissions.request(tapped) }
        val second = async { permissions.request(tapped) }
        first.await()
        second.await()
        assertEquals(10_000, currentTime)
        platform.answers = granted
        assertEquals(PermissionOutcome.Granted(granted), permissions.nudge(nudged))
    }
}
