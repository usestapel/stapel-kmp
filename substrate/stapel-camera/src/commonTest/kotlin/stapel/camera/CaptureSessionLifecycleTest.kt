@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.camera

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptState
import stapel.permissions.SystemAnswer
import stapel.permissions.camera.Camera
import stapel.runtime.Analytics
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the camera does around the photo: it goes off when a photo sits in review, a restart leaves one `ended`
 * listener, "Not now" on the rationale can mean the system camera, and the camera's answer reaches the
 * permissions layer's store.
 */
class CaptureSessionLifecycleTest {
    private val port = FakeCameraPort()
    private val results = mutableListOf<PhotoCaptureResult>()

    @AfterTest
    fun forget() = CameraMemory.InPage.clear()

    private fun TestScope.session(request: PhotoRequest = PhotoRequest(), store: InMemoryPermissionPromptStore? = null): CaptureSession =
        CaptureSession(port, request, backgroundScope, CameraMemory.InPage, Analytics.Noop, store) { results += it }

    private fun TestScope.settle() = repeat(6) { runCurrent() }

    private fun TestScope.live(): CaptureSession {
        port.permission = CameraPermission.Granted
        return session().also {
            it.start()
            settle()
            assertIs<CaptureState.Live>(it.state.value)
        }
    }

    @Test
    fun theCameraGoesOffAfterFifteenIdleSecondsInReviewAndRetakeReopensIt() = runTest {
        assertEquals(15.seconds, PhotoRequest.REVIEW_IDLE_STOP)
        val s = live()
        s.shoot()
        settle()
        val preview = assertIs<CaptureState.Preview>(s.state.value)
        advanceTimeBy(14.seconds)
        runCurrent()
        assertEquals(1, port.liveStreams.size, "still on just before the idle limit")
        advanceTimeBy(1001.milliseconds)
        runCurrent()
        assertEquals(emptyList(), port.liveStreams, "off after 15 s in review")
        assertSame(preview, s.state.value, "the photo stays under review")
        s.retake()
        settle()
        assertIs<CaptureState.Live>(s.state.value)
        assertEquals(1, port.liveStreams.size, "retake opened the camera again")
        s.close()
        settle()
        assertEquals(emptyList(), port.liveStreams)
    }

    @Test
    fun leavingReviewBeforeTheLimitKeepsTheCameraForTheNextShot() = runTest {
        val s = live()
        s.shoot()
        settle()
        advanceTimeBy(10.seconds)
        s.retake()
        settle()
        advanceTimeBy(10.seconds)
        runCurrent()
        assertIs<CaptureState.Live>(s.state.value)
        assertEquals(1, port.liveStreams.size, "the timer of the left review does not stop the live camera")
        assertEquals(1, port.streams.size, "the same stream, not reopened")
        s.use()
        s.cancel()
        settle()
    }

    @Test
    fun restartsLeaveOneEndedListener() = runTest {
        val s = live()
        repeat(5) {
            port.setVisible(false)
            settle()
            port.setVisible(true)
            settle()
        }
        assertIs<CaptureState.Live>(s.state.value)
        assertEquals(6, port.streams.size, "five restarts")
        assertEquals(1, port.streams.sumOf { it.endedCollectors }, "one listener, on the live stream")
        assertEquals(1, port.streams.last().endedCollectors)
        s.close()
        settle()
        assertEquals(0, port.streams.sumOf { it.endedCollectors })
    }

    @Test
    fun notNowWithASystemCameraEndsInItWithoutAskingThePlatform() = runTest {
        val s = session(PhotoRequest(systemCameraOnDecline = true))
        s.start()
        settle()
        assertEquals(CaptureState.Explaining, s.state.value)
        s.declineRationale()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.SystemCamera), results, "synchronously, inside the tap")
        assertEquals(emptyList(), port.opens)
    }

    @Test
    fun notNowWithoutASystemCameraCancels() = runTest {
        val s = session()
        s.start()
        settle()
        s.declineRationale()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Cancelled), results)
        assertEquals(emptyList(), port.opens)
    }

    @Test
    fun aGrantForgetsARecordedRefusalInThePermissionsStore() = runTest {
        val store = InMemoryPermissionPromptStore(PermissionPromptState().withAnswer(PermissionKind.Camera, SystemAnswer.MayAskAgain))
        val s = session(store = store)
        s.start()
        settle()
        s.proceed()
        settle()
        assertIs<CaptureState.Live>(s.state.value)
        assertNull(store.state.answers[PermissionKind.Camera.id], "granted: the layer's next ask is not a refusal step")
        s.close()
        settle()
    }

    @Test
    fun aRefusalIsRecordedFinalInThePermissionsStore() = runTest {
        val store = InMemoryPermissionPromptStore()
        port.openFailure = CaptureFailure.Denied
        val s = session(store = store)
        s.start()
        settle()
        s.proceed()
        settle()
        assertEquals(CaptureState.Failed(CaptureFailure.Denied), s.state.value)
        assertEquals(SystemAnswer.Final, store.state.answers[PermissionKind.Camera.id], "the layer shows the settings step next")
    }
}
