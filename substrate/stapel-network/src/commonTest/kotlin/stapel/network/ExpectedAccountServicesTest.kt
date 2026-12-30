@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, stapel.result.InternalStapelApi::class)

package stapel.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.runtime.LogLevel
import stapel.runtime.StapelLogger
import stapel.testing.testEnvironment
import stapel.testing.virtualTimeClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The one switch of the expected account per service: when it turns itself on, what it says about itself, what it waits for. */
class ExpectedAccountServicesTest {
    private val warnings = mutableListOf<String>()
    private val asked = mutableListOf<String>()
    private val environment = testEnvironment()
    private val own = environment.endpoint("chat").origin

    private fun TestScope.services(
        config: ExpectedAccount? = ExpectedAccount(),
        page: String? = null,
        checks: suspend (String) -> Boolean?,
    ) = ExpectedAccountServices(
        config, environment, { service, _ -> asked += service; checks(service) }, backgroundScope, virtualTimeClock(),
        object : StapelLogger {
            override fun isEnabled(level: LogLevel, tag: String): Boolean = true

            override fun log(level: LogLevel, tag: String, message: String, error: Throwable?, fields: Map<String, String>) {
                if (level == LogLevel.Warn) warnings += message
            }
        },
        page,
    )

    private suspend fun ExpectedAccountServices.told(service: String = "chat") = tells(service, wait = 1.seconds)

    @Test
    fun aReportedFlagTurnsItOnOutsideABrowserAndOnThePagesOwnOriginOnly() = runTest {
        for ((page, told, state) in listOf(
            Triple(null, true, ExpectedAccountState.Active),
            Triple(own, true, ExpectedAccountState.Active),
            Triple("https://app.elsewhere.test", false, ExpectedAccountState.InactiveCrossOrigin),
            // A page without an origin (file://) is nobody's own.
            Triple("null", false, ExpectedAccountState.InactiveCrossOrigin),
            Triple("", false, ExpectedAccountState.InactiveCrossOrigin),
        )) {
            asked.clear()
            val services = services(page = page) { true }
            assertEquals(told, services.told(), "$page")
            assertEquals(mapOf("chat" to state), services.states.value, "$page")
            assertEquals(if (page == null) 1 else 0, asked.size, "$page")
        }
    }

    /** No preflight, and a service that does not know the header ignores it: there is nothing to ask. */
    @Test
    fun onThePagesOwnOriginEveryServiceIsToldUnlessTheHostSaysNo() = runTest {
        for (says in listOf(false, null)) assertTrue(services(page = own) { says }.told())
        assertFalse(services(ExpectedAccount(services = mapOf("chat" to false)), own) { true }.told())
        assertFalse(services(null, own) { true }.told())
        assertTrue(asked.isEmpty())
    }

    @Test
    fun acrossOriginsOnlyTheHostTurnsItOnAndByName() = runTest {
        val page = "https://app.elsewhere.test"
        assertFalse(services(ExpectedAccount(whenUnknown = true), page) { null }.told(), "whenUnknown says nothing about CORS")
        val services = services(ExpectedAccount(services = mapOf("chat" to true, "auth" to false)), page) { null }
        assertEquals(mapOf("chat" to ExpectedAccountState.ForcedOn, "auth" to ExpectedAccountState.ForcedOff), services.states.value)
        assertTrue(services.told())
        assertFalse(services.told("auth"))
        assertTrue(asked.isEmpty())
    }

    @Test
    fun whatIsOffWithoutAnyoneHavingSaidSoIsLoggedOnceAService() = runTest {
        val unknown = services { null }
        repeat(3) {
            assertFalse(unknown.told())
            assertFalse(unknown.told("auth"))
            advanceTimeBy(2.minutes)
        }
        assertEquals(6, asked.size, "asked again a minute later")
        assertEquals(mapOf("chat" to ExpectedAccountState.InactiveUnknown, "auth" to ExpectedAccountState.InactiveUnknown), unknown.states.value)
        assertEquals(listOf("chat", "auth"), warnings.map { it.substringAfter("'").substringBefore("'") })
        warnings.clear()
        val far = services(page = "https://app.elsewhere.test") { true }
        repeat(3) { far.told() }
        assertEquals(1, warnings.size)
        warnings.clear()
        val answered = services { false }
        assertFalse(answered.told())
        assertEquals(mapOf("chat" to ExpectedAccountState.InactiveNotReported), answered.states.value)
        assertTrue(warnings.isEmpty(), "the service said so")
    }

    @Test
    fun theHostMayTurnItOnForServicesThatDoNotSay() = runTest {
        val services = services(ExpectedAccount(whenUnknown = true)) { awaitCancellation() }
        val before = testScheduler.currentTime
        assertTrue(services.told())
        assertEquals(before, testScheduler.currentTime, "sent either way: nothing to wait for")
        advanceTimeBy(6.seconds)
        assertEquals(mapOf("chat" to ExpectedAccountState.ForcedOn), services.states.value)
        val answered = services(ExpectedAccount(whenUnknown = true)) { false }
        answered.told()
        runCurrent()
        assertFalse(answered.told(), "the service does not check it")
    }

    @Test
    fun aSlowAnswerIsNotLostWithTheCallThatAskedForIt() = runTest {
        val answer = CompletableDeferred<Boolean>()
        val services = services { answer.await() }
        val first = async { services.told() }
        runCurrent()
        first.cancel()
        assertFalse(services.told(), "a second, and it goes on without")
        assertTrue(services.states.value.isEmpty(), "nothing is known yet")
        assertTrue(warnings.isEmpty())
        answer.complete(true)
        runCurrent()
        assertTrue(services.told())
        assertEquals(listOf("chat"), asked)
        assertEquals(mapOf("chat" to ExpectedAccountState.Active), services.states.value)
    }

    @Test
    fun aServiceThatGaveNoAnswerIsWaitedForOnlyOnce() = runTest {
        val services = services { awaitCancellation() }
        services.told()
        advanceTimeBy(2.minutes)
        val before = testScheduler.currentTime
        assertFalse(services.told())
        assertEquals(before, testScheduler.currentTime)
    }

    @Test
    fun aQuestionThatFailsIsNoAnswer() = runTest {
        val services = services { error("no such host") }
        assertFalse(services.told())
        assertEquals(mapOf("chat" to ExpectedAccountState.InactiveUnknown), services.states.value)
    }

    @Test
    fun offIsOffAndSaysNothing() = runTest {
        val services = services(config = null) { true }
        assertFalse(services.told())
        assertTrue(services.states.value.isEmpty() && asked.isEmpty())
    }

    @Test
    fun aRemovedHostHeaderIsSaidOnceAServiceAndOutlivesTheServicesAnswer() = runTest {
        val services = services { null }
        services.hostHeaderRemoved("chat")
        repeat(3) {
            assertFalse(services.told(), "the mark decides nothing")
            services.hostHeaderRemoved("chat")
            services.hostHeaderRemoved("auth")
            advanceTimeBy(2.minutes)
        }
        assertEquals(mapOf("chat" to ExpectedAccountState.HostHeaderRemoved, "auth" to ExpectedAccountState.HostHeaderRemoved), services.states.value)
        // Each service's own, and why chat is off, which the mark hides in the states.
        assertEquals(listOf("chat", "chat", "auth"), warnings.map { it.substringAfter("'").substringBefore("'") }, "$warnings")
        val forced = services(ExpectedAccount(services = mapOf("chat" to true))) { null }
        forced.hostHeaderRemoved("chat")
        assertEquals(ExpectedAccountState.HostHeaderRemoved, forced.states.value["chat"])
        assertTrue(forced.told())
    }
}
