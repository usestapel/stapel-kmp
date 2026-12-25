@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.ui

import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

private class FrameClock : MonotonicFrameClock {
    var frames = 0
    private var now = 0L

    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
        delay(FRAME_MS)
        frames++
        now += FRAME_MS * 1_000_000
        return onFrame(now)
    }

    private companion object {
        const val FRAME_MS = 16L
    }
}

class CollapsingBarSettleTest {
    @Test
    fun aBarThatShrinksWhileItSnapsAwayStillSettles() = runTest {
        val clock = FrameClock()
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]) + clock)
        val bar = CollapsingBarState(creditPx = 0f, fastStepPx = 10f, snapSpeedPxPerMs = 0.5f, scope = scope)
        bar.heightPx = 100f
        bar.onScroll(-60f)
        bar.settle()
        advanceTimeBy(40)
        bar.heightPx = 70f
        advanceTimeBy(1_000)
        val settled = clock.frames
        advanceTimeBy(1_000)
        val running = clock.frames - settled
        scope.cancel()
        assertEquals(0, running, "the snap never ended")
        assertEquals(70f, bar.offsetPx)
    }
}
