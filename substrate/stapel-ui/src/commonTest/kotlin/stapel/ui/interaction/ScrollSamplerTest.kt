package stapel.ui.interaction

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScrollSamplerTest {
    private val scroll = Json.parseToJsonElement(SAMPLING_VECTORS_JSON).jsonObject.getValue("scroll").jsonObject

    @Test
    fun theConstantsAreTheSharedOnes() {
        assertEquals(SCROLL_SETTLE.inWholeMilliseconds, scroll.getValue("settleMs").jsonPrimitive.long)
        assertEquals(EXTENT_BUCKETS, scroll.getValue("buckets").jsonArray.map { it.jsonPrimitive.int })
        assertEquals(SCROLL_RECORDS_PER_APPEARANCE, scroll.getValue("maxEvents").jsonPrimitive.int)
    }

    /** Each step is a position at a time; a gap of at least settleMs settles before the next step, and the end settles. */
    @Test
    fun everySharedScrollCaseEmitsTheSharedDepths() {
        val settle = scroll.getValue("settleMs").jsonPrimitive.long
        val cases = scroll.getValue("cases").jsonArray.map { it.jsonObject }
        assertTrue(cases.size >= 6, "the fixture lost cases")
        for (case in cases) {
            val s = ScrollSampler()
            s.appear(ScrollDepth(0, reachedEnd = false))
            val emits = mutableListOf<Int>()
            var last: Long? = null
            for (step in case.getValue("steps").jsonArray.map { it.jsonObject }) {
                val at = step.getValue("at").jsonPrimitive.long
                if (last != null && at - last >= settle) s.settle()?.let { emits += it.getValue("depth").toInt() }
                val bucket = extentBucket((step.getValue("fraction").jsonPrimitive.double * 10_000).toInt(), 10_000)
                s.observe(ScrollDepth(bucket, reachedEnd = bucket == 100))
                last = at
            }
            s.settle()?.let { emits += it.getValue("depth").toInt() }
            assertEquals(case.getValue("emits").jsonArray.map { it.jsonPrimitive.int }, emits, case.getValue("title").jsonPrimitive.content)
        }
    }

    @Test
    fun extentAndItemBuckets() {
        assertEquals(listOf(0, 0, 25, 25, 50, 75, 75, 100), listOf(0, 24, 25, 49, 50, 75, 99, 100).map { extentBucket(it, 100) })
        assertEquals(0, extentBucket(10, 0), "nothing scrolls")
        assertEquals(listOf(0, 10, 10, 25, 50, 100, 250, 250), listOf(9, 10, 24, 25, 99, 100, 250, 10_000).map(::itemBucket))
    }

    @Test
    fun whereTheContainerAppearedIsNotAScroll() {
        val s = ScrollSampler()
        s.appear(ScrollDepth(50, reachedEnd = false))
        s.observe(ScrollDepth(25, reachedEnd = false))
        assertNull(s.settle())
        s.observe(ScrollDepth(75, reachedEnd = false))
        assertEquals(mapOf("depth" to "75", "reached_end" to "false"), s.settle())
    }

    @Test
    fun aLazyListRecordsItemBucketsThenTheEndAtMostFiveTimes() {
        val s = ScrollSampler()
        s.appear(ScrollDepth(0, reachedEnd = false))
        val records = (ITEM_BUCKETS.map { ScrollDepth(it, reachedEnd = false) } + ScrollDepth(250, reachedEnd = true)).mapNotNull {
            s.observe(it)
            s.settle()
        }
        assertEquals(SCROLL_RECORDS_PER_APPEARANCE, records.size)
        assertEquals(listOf("10", "25", "50", "100", "250"), records.map { it.getValue("depth") })
        val t = ScrollSampler()
        t.appear(ScrollDepth(0, reachedEnd = false))
        t.observe(ScrollDepth(10, reachedEnd = false))
        t.settle()
        t.observe(ScrollDepth(10, reachedEnd = true))
        assertEquals(mapOf("depth" to "10", "reached_end" to "true"), t.settle(), "reaching the end of a short list is new")
    }
}
