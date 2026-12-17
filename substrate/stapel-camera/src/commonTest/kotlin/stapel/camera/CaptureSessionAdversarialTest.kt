@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.camera

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.runtime.Analytics
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Bounces a reviewer found likely to leave a camera on: pending switches, hide/show storms, an end in review. */
class CaptureSessionAdversarialTest {
    private val port = FakeCameraPort()
    private val results = mutableListOf<PhotoCaptureResult>()

    @AfterTest
    fun forget() = CameraMemory.InPage.clear()

    private fun TestScope.session(): CaptureSession =
        CaptureSession(port, PhotoRequest(), backgroundScope, CameraMemory.InPage, Analytics.Noop) { results += it }

    private fun TestScope.settle() = repeat(6) { runCurrent() }

    private fun TestScope.live(): CaptureSession {
        port.permission = CameraPermission.Granted
        return session().also {
            it.start()
            settle()
            assertIs<CaptureState.Live>(it.state.value)
        }
    }

    private fun nothingLive() = assertEquals(emptyList(), port.liveStreams, "a stream was left live")

    @Test
    fun hideDuringPendingSwitchThenShowThenClose() = runTest {
        val s = live()
        port.gate = CompletableDeferred()
        s.switchTo(FakeCameraPort.FRONT)
        port.setVisible(false)
        settle()
        port.setVisible(true)
        settle()
        port.gate!!.complete(Unit)
        settle()
        assertEquals(1, port.liveStreams.size, "exactly one camera after the bounce")
        s.close()
        settle()
        nothingLive()
    }

    @Test
    fun hideShowHideShowWhileReopeningLeavesOneStream() = runTest {
        val s = live()
        port.setVisible(false)
        settle()
        port.gate = CompletableDeferred()
        port.setVisible(true)
        settle()
        port.setVisible(false)
        settle()
        port.setVisible(true)
        settle()
        port.gate!!.complete(Unit)
        settle()
        assertEquals(1, port.liveStreams.size)
        s.cancel()
        settle()
        nothingLive()
    }

    @Test
    fun streamEndsInReviewThenRetakeWhileHiddenThenClose() = runTest {
        val s = live()
        s.shoot()
        settle()
        assertIs<CaptureState.Preview>(s.state.value)
        port.streams.last().end()
        settle()
        nothingLive()
        port.gate = CompletableDeferred()
        s.retake()
        settle()
        port.setVisible(false)
        settle()
        port.gate!!.complete(Unit)
        settle()
        nothingLive()
        s.close()
        settle()
        nothingLive()
    }

    @Test
    fun useWhileASwitchIsPendingIsImpossibleAndCloseStopsLateStream() = runTest {
        val s = live()
        port.gate = CompletableDeferred()
        s.switchTo(FakeCameraPort.FRONT)
        settle()
        s.shoot()
        s.use()
        s.cancel()
        port.gate!!.complete(Unit)
        settle()
        nothingLive()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Cancelled), results)
    }
}
