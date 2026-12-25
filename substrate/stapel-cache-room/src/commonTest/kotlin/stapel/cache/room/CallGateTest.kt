package stapel.cache.room

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class CallGateTest {
    @Test
    fun aCloseCancelledWhileItWaitsIsFinishedByTheLastCall() = runTest {
        var drained = 0
        val gate = CallGate { drained++ }
        val end = CompletableDeferred<Unit>()
        val call = launch { gate.call { end.await() } }
        runCurrent()
        val closing = launch { gate.shut(2.seconds) }
        runCurrent()
        closing.cancel()
        runCurrent()
        assertFailsWith<IllegalStateException> { gate.call { } }
        end.complete(Unit)
        call.join()
        assertEquals(1, drained, "a gate that lets nobody in and that nobody will close")
    }
}
