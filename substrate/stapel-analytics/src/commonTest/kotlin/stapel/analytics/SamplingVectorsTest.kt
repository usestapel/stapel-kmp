@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.analytics

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import stapel.testing.RecordingLogger
import stapel.testing.SequentialIdGenerator
import stapel.testing.virtualTimeClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * The hub agrees with the web on every `freeText` and `rateLimit` case of the shared
 * `sampling-vectors.json` (a byte-identical copy of `@stapel/analytics`' fixture; its `scroll` cases run in
 * `stapel-ui`).
 */
class SamplingVectorsTest {
    private val root: JsonObject = Json.parseToJsonElement(SAMPLING_VECTORS_JSON).jsonObject
    private val granted = Consent(ConsentState.Granted)

    @Test
    fun theConstantsAreTheSharedOnes() {
        assertEquals(PROP_VALUE_MAX_LENGTH, root.getValue("freeText").jsonObject.getValue("max").jsonPrimitive.int)
        val limit = root.getValue("rateLimit").jsonObject
        assertEquals(RateLimit().events, limit.getValue("max").jsonPrimitive.int)
        assertEquals(RateLimit().window, limit.getValue("windowMs").jsonPrimitive.long.milliseconds)
    }

    @Test
    fun everyFreeTextCaseHasTheSharedVerdict() {
        val cases = root.getValue("freeText").jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
        assertTrue(cases.size >= 12, "the fixture lost cases")
        val wrong = cases.mapNotNull { c ->
            val value = c.getValue("value").jsonPrimitive.content
            val rejected = c.getValue("rejected").jsonPrimitive.boolean
            if (isPropValueShaped(value) == rejected) "\"${value.take(20)}\" expected rejected=$rejected" else null
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun theHubDropsAFreeTextPropAndKeepsTheEvent() = runTest {
        val sink = JournalSink("a")
        val logger = RecordingLogger()
        val hub = AnalyticsHub(listOf(sink), InMemoryAnalyticsStorage(), AnalyticsOptions(), null, virtualTimeClock(), SequentialIdGenerator(), backgroundScope, logger)
        hub.setConsent(granted)
        hub.track("demo.reply.edited", mapOf("text" to "hello there", "id" to "m_1"))
        hub.track("demo.reply.edited", mapOf("text" to "x".repeat(65)))
        hub.track("demo.reply.sent", mapOf("id" to "m_1", "email" to "ada@example.com"))
        hub.flush()
        assertEquals(
            listOf(mapOf("id" to "m_1"), emptyMap(), mapOf("id" to "m_1", "email" to PII_REDACTED)),
            sink.batches.flatten().map { it.props },
            "a redacted value is a fact; text is dropped, the event kept",
        )
        assertEquals(1, logger.records.count { it.message == "stapel.analytics pii rejected demo.reply.edited text" }, "once per event and prop")
    }

    @Test
    fun everyRateCaseAcceptsAndReportsTheSharedCounts() = runTest {
        for (case in root.getValue("rateLimit").jsonObject.getValue("cases").jsonArray.map { it.jsonObject }) {
            val sink = JournalSink("a")
            val logger = RecordingLogger()
            val hub = AnalyticsHub(listOf(sink), InMemoryAnalyticsStorage(), AnalyticsOptions(), null, virtualTimeClock(), SequentialIdGenerator(), backgroundScope, logger)
            hub.setConsent(granted)
            val start = testScheduler.currentTime
            for (burst in case.getValue("events").jsonArray.map { it.jsonObject }) {
                advanceTimeBy(start + burst.getValue("at").jsonPrimitive.long - testScheduler.currentTime)
                runCurrent()
                repeat(burst.getValue("count").jsonPrimitive.int) { hub.track(burst.getValue("name").jsonPrimitive.content) }
                runCurrent()
            }
            hub.flush()
            val title = case.getValue("title").jsonPrimitive.content
            val accepted = case.getValue("accepted").jsonObject.mapValues { it.value.jsonPrimitive.int }
            assertEquals(accepted, sink.received.groupingBy { it }.eachCount(), title)
            val throttled = case.getValue("throttled").jsonArray.map { it.jsonObject }
                .map { it.getValue("name").jsonPrimitive.content to it.getValue("n").jsonPrimitive.int }
            val logged = logger.records.map { it.message }.filter { it.startsWith("stapel.analytics throttled ") }
                .map { it.removePrefix("stapel.analytics throttled ").split(' ').let { (n, c) -> n to c.toInt() } }
            assertEquals(throttled, logged, title)
        }
    }

    @Test
    fun theRateCapIsOffWhenUnset() = runTest {
        val sink = JournalSink("a")
        val hub = AnalyticsHub(listOf(sink), InMemoryAnalyticsStorage(), AnalyticsOptions(rateLimit = null), null, virtualTimeClock(), SequentialIdGenerator(), backgroundScope, RecordingLogger())
        hub.setConsent(granted)
        repeat(30) { hub.track("demo.item.opened") }
        hub.flush()
        assertEquals(30, sink.received.size)
    }
}
