package stapel.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.lang.management.ManagementFactory
import stapel.ui.skin.armed
import kotlin.test.Test
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Measures the seam's cost with tags off: the bytes the current thread allocates for [CALLS] calls of the
 * internal `stapelTag` inside one composition, against the same loop doing nothing, and with tags on.
 * The numbers are printed (the test report's system-out) and bounded. Measured 2026-12-17 (JDK 21, first
 * composition): off 376 B over 200 000 calls (0.002 B/call), on 48 B/call (the `testTag` element); a
 * variant that read the local behind `id == null ||` cost 46 B/call off (a replace group per call).
 *
 * The theme's arming ([withTagsOffArmingASpecThatRecordsNothingAllocatesNothing]): with tags off, a spec whose
 * event records nothing (a mark) is handed through unchanged — 0 B per slot call; a spec whose event records
 * is copied with its wrapped handler (printed, roughly the spec's size plus one lambda). That is all the
 * "cost" claim covers: tags off write no tag element and derive no tag string.
 */
@OptIn(ExperimentalTestApi::class)
class TagCostTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun allocated(): Long = threads.getThreadAllocatedBytes(Thread.currentThread().id)

    @Composable
    private fun measure(base: Modifier, tagged: Boolean, out: MutableMap<String, Long>) {
        var sink: Modifier = base
        repeat(WARMUP) { sink = base.stapelTag("tag.cost.probe") }
        val before = allocated()
        repeat(CALLS) { sink = base.stapelTag("tag.cost.probe") }
        val seam = allocated() - before
        val idle = allocated()
        repeat(CALLS) { sink = if (it < 0) Modifier else base }
        val loop = allocated() - idle
        out["seam.$tagged"] = seam
        out["loop.$tagged"] = loop
        if (!tagged) assertSame(base, sink)
    }

    @Test
    fun withTagsOffTheSeamAllocatesNothingPerCall() = runComposeUiTest {
        val out = mutableMapOf<String, Long>()
        val base = Modifier.size(4.dp)
        setContent {
            CompositionLocalProvider(LocalStapelTestTags provides false) { measure(base, false, out) }
            CompositionLocalProvider(LocalStapelTestTags provides true) { measure(base, true, out) }
        }
        waitForIdle()
        val off = out.getValue("seam.false").toDouble() / CALLS
        val on = out.getValue("seam.true").toDouble() / CALLS
        val loop = out.getValue("loop.false").toDouble() / CALLS
        println("stapelTag cost over $CALLS calls: tags off ${out["seam.false"]} B (%.3f B/call), tags on ${out["seam.true"]} B (%.3f B/call), empty loop ${out["loop.false"]} B (%.3f B/call)".format(off, on, loop))
        assertTrue(off < 1.0, "tags off must not allocate per call: $off B/call")
        assertTrue(on > off, "the measurement sees an allocation when tags are on: $on B/call")
    }

    @Test
    fun withTagsOffArmingASpecThatRecordsNothingAllocatesNothing() {
        val analytics = stapel.runtime.Analytics.Noop
        val mark = stapel.ui.skin.ButtonSpec("Total", {}, event = CostEvents.Total)
        val recording = stapel.ui.skin.ButtonSpec("Go", {}, event = CostEvents.Go)
        var sink: Any = mark
        repeat(WARMUP) { sink = mark.armed(analytics, tags = false); sink = recording.armed(analytics, tags = false) }
        val before = allocated()
        repeat(CALLS) { sink = mark.armed(analytics, tags = false) }
        val markBytes = allocated() - before
        assertSame(mark, sink)
        val start = allocated()
        repeat(CALLS) { sink = recording.armed(analytics, tags = false) }
        val recordingBytes = allocated() - start
        val perMark = markBytes.toDouble() / CALLS
        val perRecording = recordingBytes.toDouble() / CALLS
        println("armed() with tags off over $CALLS calls: mark spec $markBytes B (%.3f B/call), recording spec $recordingBytes B (%.1f B/call)".format(perMark, perRecording))
        assertTrue(perMark < 1.0, "a spec that records nothing must not be copied with tags off: $perMark B/call")
    }

    private object CostEvents : stapel.runtime.EventCatalog("cost") {
        val Total: stapel.runtime.Mark = mark("cost.cart.total", "The cart total")
        val Go: stapel.runtime.StapelEvent = event("cost.cart.checked_out", "Checkout")
    }

    private companion object {
        const val WARMUP = 20_000
        const val CALLS = 200_000
    }
}
