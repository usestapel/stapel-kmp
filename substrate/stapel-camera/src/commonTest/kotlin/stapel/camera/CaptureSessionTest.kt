@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.camera

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.runtime.Analytics
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** Records what the session tracks: `name{k=v,…}`. */
private class Recorded : Analytics {
    val events = mutableListOf<String>()

    override fun track(event: String, props: Map<String, String>) {
        events += if (props.isEmpty()) event else "$event{" + props.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" } + "}"
    }

    override fun page(name: String, props: Map<String, String>) = Unit

    override fun identify(userHash: String?) = Unit
}

class CaptureSessionTest {
    private val port = FakeCameraPort()
    private val analytics = Recorded()
    private val results = mutableListOf<PhotoCaptureResult>()

    @AfterTest
    fun forget() = CameraMemory.InPage.clear()

    private fun TestScope.session(request: PhotoRequest = PhotoRequest()): CaptureSession =
        CaptureSession(port, request, backgroundScope, CameraMemory.InPage, analytics) { results += it }

    private fun TestScope.live(request: PhotoRequest = PhotoRequest()): CaptureSession {
        port.permission = CameraPermission.Granted
        return session(request).also {
            it.start()
            settle()
            assertIs<CaptureState.Live>(it.state.value)
        }
    }

    /** Runs everything due now, background work included (the session's scope is the test's background scope). */
    private fun TestScope.settle() = repeat(4) { runCurrent() }

    private fun assertNothingLive() = assertEquals(emptyList(), port.liveStreams, "a stream was left live")

    // --- start -------------------------------------------------------------------------------------------

    @Test
    fun anUnavailableCameraFallsBackAtOnceWithoutAskingAnything() = runTest {
        for (reason in listOf(CaptureFailure.Unsupported, CaptureFailure.InsecureContext)) {
            results.clear()
            port.unavailableReason = reason
            val s = session()
            s.start()
            // Synchronous: no dispatch happened.
            assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Fallback(reason)), results)
            assertEquals(CaptureState.Failed(reason), s.state.value)
            assertTrue(s.finished)
        }
        assertEquals(emptyList(), port.opens)
    }

    @Test
    fun anUndecidedPermissionExplainsFirstThenAsksOnContinue() = runTest {
        val s = session()
        s.start()
        settle()
        assertEquals(CaptureState.Explaining, s.state.value)
        assertEquals(emptyList(), port.opens, "nothing is asked before the rationale")
        s.proceed()
        // Undispatched: the platform was asked inside the call (the person's gesture).
        assertEquals(1, port.opens.size)
        settle()
        val live = assertIs<CaptureState.Live>(s.state.value)
        assertEquals(FakeCameraPort.BACK, live.selected)
        assertEquals(CameraFacing.Back, live.facing)
        assertFalse(live.mirrored)
        assertTrue(live.canSwitch)
        assertEquals(CameraSelector.ByFacing(CameraFacing.Back), port.opens.single())
        assertTrue("camera.permission.answered{result=granted}" in analytics.events)
    }

    @Test
    fun anUnknownPermissionIsTreatedAsUndecided() = runTest {
        port.permission = CameraPermission.Unknown
        val s = session()
        s.start()
        settle()
        assertEquals(CaptureState.Explaining, s.state.value)
    }

    @Test
    fun withoutARationaleTheSystemIsAskedDirectly() = runTest {
        val s = session(PhotoRequest(explain = false))
        port.gate = CompletableDeferred()
        s.start()
        settle()
        assertEquals(CaptureState.Requesting, s.state.value)
        port.gate!!.complete(Unit)
        settle()
        assertIs<CaptureState.Live>(s.state.value)
    }

    @Test
    fun aGrantedCameraStartsWithoutTheRationale() = runTest {
        val s = live()
        assertEquals(1, port.opens.size)
        assertTrue(analytics.events.none { it.startsWith("camera.permission") }, "no prompt was shown")
        s.close()
    }

    @Test
    fun aRefusedPermissionFailsWithoutOpeningAndOffersTheSystemCamera() = runTest {
        port.permission = CameraPermission.Denied
        val s = session()
        s.start()
        settle()
        assertEquals(CaptureState.Failed(CaptureFailure.Denied), s.state.value)
        assertEquals(emptyList(), port.opens)
        assertNull(s.result.value, "the panel explains first; nothing is reported yet")
        s.useSystemCamera()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Fallback(CaptureFailure.Denied)), results)
        assertTrue("camera.capture.failed{reason=denied}" in analytics.events)
    }

    @Test
    fun everyOpenFailureIsATypedReasonAndLeavesNothingLive() = runTest {
        for (reason in listOf(CaptureFailure.Denied, CaptureFailure.NoCamera, CaptureFailure.InUse, CaptureFailure.Error)) {
            port.openFailure = reason
            val s = session()
            s.start()
            settle()
            s.proceed()
            settle()
            assertEquals(CaptureState.Failed(reason), s.state.value, "open failing with $reason")
            assertNothingLive()
            if (reason == CaptureFailure.Denied) assertTrue("camera.permission.answered{result=denied}" in analytics.events)
        }
    }

    @Test
    fun noCamerasIsNoCamera() = runTest {
        port.cameras = emptyList()
        port.permission = CameraPermission.Granted
        val s = session()
        s.start()
        settle()
        assertEquals(CaptureState.Failed(CaptureFailure.NoCamera), s.state.value)
    }

    // --- timeouts ----------------------------------------------------------------------------------------

    @Test
    fun anUnansweredPromptTimesOutAndTheLateStreamIsStopped() = runTest {
        val request = PhotoRequest(promptTimeout = 500.milliseconds)
        val s = session(request)
        s.start()
        settle()
        port.gate = CompletableDeferred()
        s.proceed()
        assertEquals(CaptureState.Requesting, s.state.value)
        advanceTimeBy(501.milliseconds)
        runCurrent()
        assertEquals(CaptureState.Failed(CaptureFailure.Timeout), s.state.value)
        assertTrue("camera.permission.answered{result=unanswered}" in analytics.events)
        port.gate!!.complete(Unit)
        settle()
        assertEquals(1, port.streams.size, "the late stream arrived")
        assertNothingLive()
    }

    @Test
    fun aGrantedCameraThatDoesNotOpenInTimeTimesOutWithTheStartTimeout() = runTest {
        port.permission = CameraPermission.Granted
        port.gate = CompletableDeferred()
        val s = session(PhotoRequest(startTimeout = 300.milliseconds, promptTimeout = 60_000.milliseconds))
        s.start()
        advanceTimeBy(301.milliseconds)
        runCurrent()
        assertEquals(CaptureState.Failed(CaptureFailure.Timeout), s.state.value)
    }

    @Test
    fun noFirstFrameInTimeIsATimeoutAndStopsTheStream() = runTest {
        port.permission = CameraPermission.Granted
        port.firstFrame = null
        val s = session(PhotoRequest(startTimeout = 300.milliseconds))
        s.start()
        runCurrent()
        assertIs<CaptureState.Starting>(s.state.value).also { assertTrue(it.stream != null, "the preview is drawn while it starts") }
        advanceTimeBy(301.milliseconds)
        runCurrent()
        assertEquals(CaptureState.Failed(CaptureFailure.Timeout), s.state.value)
        assertNothingLive()
    }

    @Test
    fun aStreamEndingBeforeItsFirstFrameIsInterrupted() = runTest {
        port.permission = CameraPermission.Granted
        port.firstFrame = false
        val s = session()
        s.start()
        settle()
        assertEquals(CaptureState.Failed(CaptureFailure.Interrupted), s.state.value)
        assertNothingLive()
    }

    // --- shot, review ------------------------------------------------------------------------------------

    @Test
    fun shootReviewAndUse() = runTest {
        val s = live()
        s.shoot()
        val preview = assertIs<CaptureState.Preview>(s.state.value)
        assertEquals(48, preview.photo.width)
        assertTrue(port.liveStreams.isNotEmpty(), "the camera stays on during the review (retake is instant)")
        s.use()
        assertIs<CaptureState.Done>(s.state.value)
        val captured = assertIs<PhotoCaptureResult.Captured>(results.single())
        assertEquals(CapturedPhoto.JPEG, captured.photo.mimeType)
        assertNothingLive()
    }

    @Test
    fun retakeReturnsToTheSameLiveStream() = runTest {
        val s = live()
        val before = assertIs<CaptureState.Live>(s.state.value)
        s.shoot()
        s.retake()
        assertEquals(before, s.state.value)
        assertEquals(1, port.opens.size, "nothing was reopened")
        s.close()
        assertNothingLive()
    }

    @Test
    fun aFailedGrabReturnsToTheLivePreview() = runTest {
        port.grabs = false
        val s = live()
        s.shoot()
        settle()
        assertIs<CaptureState.Live>(s.state.value)
        assertTrue("camera.capture.failed{reason=error}" in analytics.events)
        s.close()
    }

    @Test
    fun theShutterDoesNothingOutsideTheLivePreview() = runTest {
        val s = session()
        s.start()
        settle()
        s.shoot()
        assertEquals(CaptureState.Explaining, s.state.value)
    }

    // --- cleanup on every exit --------------------------------------------------------------------------

    @Test
    fun cancelFromEveryStateStopsEverything() = runTest {
        val reach: List<Pair<String, TestScope.(CaptureSession) -> Unit>> = listOf(
            "explaining" to { s -> s.start(); settle() },
            "requesting" to { s -> port.gate = CompletableDeferred(); s.start(); settle(); s.proceed() },
            "starting" to { s -> port.permission = CameraPermission.Granted; port.firstFrame = null; s.start(); runCurrent() },
            "live" to { s -> port.permission = CameraPermission.Granted; s.start(); settle() },
            "preview" to { s -> port.permission = CameraPermission.Granted; s.start(); settle(); s.shoot() },
            "failed" to { s -> port.permission = CameraPermission.Denied; s.start(); settle() },
        )
        for ((name, go) in reach) {
            port.permission = CameraPermission.Prompt
            port.gate = null
            port.firstFrame = true
            results.clear()
            val s = session()
            go(s)
            s.cancel()
            port.gate?.complete(Unit)
            settle()
            assertEquals(CaptureState.Cancelled, s.state.value, name)
            assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Cancelled), results, name)
            assertNothingLive()
        }
    }

    @Test
    fun closeWhileTheSystemAsksStopsTheStreamThatArrivesLater() = runTest {
        val s = session()
        s.start()
        settle()
        port.gate = CompletableDeferred()
        s.proceed()
        s.close()
        port.gate!!.complete(Unit)
        settle()
        assertEquals(listOf<PhotoCaptureResult>(PhotoCaptureResult.Cancelled), results)
        assertNothingLive()
    }

    @Test
    fun theResultIsReportedOnce() = runTest {
        val s = live()
        s.cancel()
        s.cancel()
        s.close()
        s.useSystemCamera()
        assertEquals(1, results.size)
    }

    // --- switching ---------------------------------------------------------------------------------------

    @Test
    fun switchingStopsTheCurrentCameraBeforeOpeningTheNext() = runTest {
        val s = live()
        port.log.clear()
        s.switchTo(FakeCameraPort.FRONT)
        settle()
        assertEquals(listOf("stop:fake-back", "open:id=fake-front"), port.log)
        val live = assertIs<CaptureState.Live>(s.state.value)
        assertEquals(FakeCameraPort.FRONT, live.selected)
        assertTrue(live.mirrored, "a front camera's preview is mirrored")
        assertEquals(1, port.liveStreams.size)
        assertEquals(RememberedCamera(CameraFacing.Front, "Front Camera"), CameraMemory.InPage.recall())
        s.close()
        assertNothingLive()
    }

    @Test
    fun aFailedSwitchGoesBackToTheCameraThatWorked() = runTest {
        val s = live()
        port.cameras = listOf(FakeCameraPort.BACK)
        s.switchTo(FakeCameraPort.FRONT)
        settle()
        val live = assertIs<CaptureState.Live>(s.state.value)
        assertEquals(FakeCameraPort.BACK, live.selected)
        s.close()
    }

    @Test
    fun aSwitchFailingBothWaysFails() = runTest {
        val s = live()
        port.openFailure = CaptureFailure.InUse
        s.switchTo(FakeCameraPort.FRONT)
        settle()
        assertEquals(CaptureState.Failed(CaptureFailure.InUse), s.state.value)
        assertNothingLive()
    }

    @Test
    fun oneCameraOffersNoPicker() = runTest {
        port.cameras = listOf(FakeCameraPort.FRONT)
        val s = live()
        val live = assertIs<CaptureState.Live>(s.state.value)
        assertFalse(live.canSwitch)
        s.close()
    }

    // --- memory ------------------------------------------------------------------------------------------

    @Test
    fun theLastChosenCameraIsReopenedByLabelWhenGranted() = runTest {
        port.cameras = listOf(FakeCameraPort.BACK, FakeCameraPort.ULTRA_WIDE, FakeCameraPort.FRONT)
        CameraMemory.InPage.remember(RememberedCamera(CameraFacing.Back, "Back Ultra Wide Camera"))
        val s = live()
        assertEquals(CameraSelector.ById(FakeCameraPort.ULTRA_WIDE), port.opens.single())
        s.close()
    }

    @Test
    fun aRememberedCameraThatIsGoneFallsBackToItsFacing() = runTest {
        CameraMemory.InPage.remember(RememberedCamera(CameraFacing.Front, "Front Camera"))
        port.idGone = true
        val s = live()
        assertEquals(listOf(CameraSelector.ById(FakeCameraPort.FRONT), CameraSelector.ByFacing(CameraFacing.Front)), port.opens)
        s.close()
    }

    @Test
    fun beforeAGrantOnlyTheRememberedFacingIsUsed() = runTest {
        CameraMemory.InPage.remember(RememberedCamera(CameraFacing.Front, "Front Camera"))
        val s = session()
        s.start()
        settle()
        s.proceed()
        settle()
        assertEquals(CameraSelector.ByFacing(CameraFacing.Front), port.opens.single())
        s.close()
    }

    @Test
    fun anExplicitFacingWinsOverTheMemory() = runTest {
        CameraMemory.InPage.remember(RememberedCamera(CameraFacing.Back, "Back Camera"))
        val s = live(PhotoRequest(facing = CameraFacing.Front))
        assertEquals(CameraSelector.ByFacing(CameraFacing.Front), port.opens.single())
        s.close()
    }

    // --- lifecycle ---------------------------------------------------------------------------------------

    @Test
    fun hidingThePageStopsTheCameraAndShowingItStartsItAgain() = runTest {
        val s = live()
        s.switchTo(FakeCameraPort.FRONT)
        settle()
        port.setVisible(false)
        settle()
        assertEquals(CaptureState.Paused, s.state.value)
        assertNothingLive()
        port.setVisible(true)
        settle()
        val live = assertIs<CaptureState.Live>(s.state.value)
        assertEquals(FakeCameraPort.FRONT, live.selected, "the same camera comes back")
        s.close()
        assertNothingLive()
    }

    @Test
    fun hidingThePageDuringTheReviewKeepsThePhotoAndRetakeReopens() = runTest {
        val s = live()
        s.shoot()
        port.setVisible(false)
        settle()
        assertIs<CaptureState.Preview>(s.state.value)
        assertNothingLive()
        port.setVisible(true)
        settle()
        s.retake()
        settle()
        assertIs<CaptureState.Live>(s.state.value)
        assertEquals(2, port.opens.size)
        s.close()
    }

    @Test
    fun aStreamThatEndsIsReopenedOnce() = runTest {
        val s = live()
        port.streams.last().end()
        settle()
        assertIs<CaptureState.Live>(s.state.value)
        assertEquals(2, port.opens.size)
        s.close()
        assertNothingLive()
    }

    @Test
    fun aStreamThatEndsAndCannotReopenIsInterrupted() = runTest {
        val s = live()
        port.openFailure = CaptureFailure.InUse
        port.streams.last().end()
        settle()
        assertEquals(CaptureState.Failed(CaptureFailure.Interrupted), s.state.value)
        assertNothingLive()
    }

    @Test
    fun theSessionRecordsKindsAndCountsOnly() = runTest {
        val s = session()
        s.start()
        settle()
        s.proceed()
        settle()
        s.close()
        assertEquals(listOf("camera.capture.opened{mode=photo}", "camera.permission.answered{result=granted}"), analytics.events)
    }
}
