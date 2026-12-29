@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptState
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.SystemPermissions
import stapel.permissions.UnsupportedReason
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

@JsFun("() => localStorage.removeItem('stapel.permissions.state')")
private external fun clearStore()

@JsFun("() => { if (globalThis.__stapelPermissions) globalThis.__stapelPermissions.grantedInPage.clear(); }")
private external fun forgetPageGrants()

/** The browser rules of `@stapel/permissions-react`'s platform, case by case, on stubbed Web APIs. */
class BrowserPermissionsTest {
    private val camera = PermissionKind("test.camera")
    private val mic = PermissionKind("test.microphone")
    private val geo = PermissionKind("test.geolocation")
    private val notify = PermissionKind("test.notifications")
    private val granted = PermissionStatus.Granted()
    private val noSuch = PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission)

    @AfterTest
    fun restore() {
        restoreStubs()
        clearStore()
        forgetPageGrants()
    }

    @Test
    fun aGrantedQueryIsGrantedWithoutAPrompt() = runTest {
        installStubs("""{"query":{"camera":"granted"},"media":"grant"}""")
        assertEquals(granted, BrowserPermissionHandlers.camera(camera).status(null))
        assertEquals("query:camera", stubCalls(), "reading the status never opens the device")
    }

    @Test
    fun withoutAPermissionsAnswerOnlyARememberedFinalRefusalIsDenied() = runTest {
        // Rule 3: Safari throws for media names; the layer's memory decides.
        installStubs("""{"query":{"camera":"throw"},"media":"grant"}""")
        val handler = BrowserPermissionHandlers.camera(camera)
        assertEquals(PermissionStatus.CanAsk, handler.status(null))
        assertEquals(PermissionStatus.CanAsk, handler.status(SystemAnswer.MayAskAgain))
        assertEquals(PermissionStatus.Denied, handler.status(SystemAnswer.Final))
    }

    @Test
    fun aGrantedStreamIsStoppedAtOnce() = runTest {
        installStubs("""{"query":{"microphone":"prompt"},"media":"grant"}""")
        val result = BrowserPermissionHandlers.microphone(mic).request(null)
        assertEquals(PermissionRequestResult(granted, prompted = true), result)
        assertEquals("getUserMedia:audio", stubCalls())
        assertEquals(1, stoppedTracks(), "a live track keeps the recording light on")
    }

    @Test
    fun aMediaGrantHoldsForThePageUntilTheBrowserSaysDenied() = runTest {
        // Rule 9: a one-time grant keeps answering "prompt"; Safari has no answer at all.
        installStubs("""{"query":{"microphone":"prompt"},"media":"grant"}""")
        val handler = BrowserPermissionHandlers.microphone(mic)
        assertEquals(PermissionStatus.CanAsk, handler.status(null))
        handler.request(null)
        assertEquals(granted, handler.status(null))
        restoreStubs()
        installStubs("""{"query":{"microphone":"throw"},"media":"grant"}""")
        assertEquals(granted, handler.status(null), "no Permissions answer: the page's grant decides")
        restoreStubs()
        installStubs("""{"query":{"microphone":"denied"},"media":"grant"}""")
        assertEquals(PermissionStatus.Denied, handler.status(null), "revoked in the site settings")
        restoreStubs()
        installStubs("""{"query":{"microphone":"prompt"},"media":"grant"}""")
        assertEquals(PermissionStatus.CanAsk, handler.status(null), "the revocation forgot the grant")
    }

    @Test
    fun aBlockedPromptIsDeniedAndADismissedOneAsksAgain() = runTest {
        installStubs("""{"query":{"camera":"denied"},"media":"NotAllowedError"}""")
        assertEquals(PermissionRequestResult(PermissionStatus.Denied, true), BrowserPermissionHandlers.camera(camera).request(null))
        restoreStubs()
        installStubs("""{"query":{"camera":"prompt"},"media":"NotAllowedError"}""")
        assertEquals(PermissionRequestResult(PermissionStatus.CanAsk, true), BrowserPermissionHandlers.camera(camera).request(null))
    }

    @Test
    fun noDeviceIsAbsentNotRefused() = runTest {
        installStubs("""{"query":{"camera":"prompt"},"media":"NotFoundError"}""")
        assertEquals(PermissionRequestResult(noSuch, false), BrowserPermissionHandlers.camera(camera).request(null))
    }

    @Test
    fun aDeviceInUseSaysNothingAboutPermission() = runTest {
        installStubs("""{"query":{"camera":"granted"},"media":"NotReadableError"}""")
        assertEquals(PermissionRequestResult(granted, false), BrowserPermissionHandlers.camera(camera).request(null))
    }

    @Test
    fun anUnansweredPromptIsStillOpenAfterTheDecisionTimeout() = runTest {
        // Rule 5: the prompt was swiped away and never calls back.
        installStubs("""{"query":{"camera":"prompt"},"media":"hang"}""")
        lateinit var result: PermissionRequestResult
        val took = measureTime { result = BrowserPermissionHandlers.camera(camera, decisionTimeoutMs = 50).request(null) }
        assertEquals(PermissionRequestResult(PermissionStatus.CanAsk, prompted = false), result)
        assertTrue(took < 5_000.milliseconds, "bounded by the decision timeout, took $took")
    }

    @Test
    fun aQueryThatNeverSettlesIsUnknownAndNothingIsAsked() = runTest {
        installStubs("""{"query":{"camera":"hang","geolocation":"hang"},"media":"grant","geo":"grant"}""")
        val system = system(BrowserPermissionHandlers.camera(camera), BrowserPermissionHandlers.geolocation(geo))
        for (kind in listOf(camera, geo)) assertEquals(PermissionStatus.Unknown, onRealTime { system.status(kind) }, "$kind")
        assertEquals("query:camera,query:geolocation", stubCalls())
    }

    @Test
    fun aRefusalIsReportedWhenTheQueryAfterItNeverSettles() = runTest {
        installStubs("""{"query":{"camera":"hang","geolocation":"hang"},"media":"NotAllowedError","geo":1}""")
        val system = system(BrowserPermissionHandlers.camera(camera), BrowserPermissionHandlers.geolocation(geo))
        for (kind in listOf(camera, geo)) assertEquals(PermissionStatus.CanAsk, onRealTime { system.request(kind) }, "$kind")
    }

    @Test
    fun anUnansweredPromptEndsWhenTheQueryAfterItNeverSettles() = runTest {
        installStubs("""{"query":{"camera":"hang"},"media":"hang"}""")
        val system = system(BrowserPermissionHandlers.camera(camera, decisionTimeoutMs = 50))
        assertEquals(PermissionStatus.CanAsk, onRealTime { system.request(camera) })
    }

    private fun system(vararg handlers: PermissionHandler): SystemPermissions =
        SystemPermissions(platformPermissions(PlatformContext(), handlers.toList()), InMemoryPermissionPromptStore(), statusTimeout = 100.milliseconds)

    /** The page's promises settle on real time, so the limit has to run on it too. */
    private suspend fun <T> onRealTime(block: suspend () -> T): T = withContext(Dispatchers.Default) { withTimeout(5.seconds) { block() } }

    @Test
    fun noMediaDevicesIsNoSuchPermission() = runTest {
        installStubs("""{"media":"absent"}""")
        assertEquals(noSuch, BrowserPermissionHandlers.camera(camera).status(null))
        assertEquals(PermissionRequestResult(noSuch, false), BrowserPermissionHandlers.camera(camera).request(null))
    }

    @Test
    fun anInsecureOriginIsMisconfigured() = runTest {
        // Rule 7: an app bug named, not a refusal nobody gave.
        installStubs("""{"secure":false,"media":"grant","query":{"camera":"granted"}}""")
        val misconfigured = PermissionStatus.Misconfigured(listOf("secure-context"))
        assertEquals(misconfigured, BrowserPermissionHandlers.camera(camera).status(null))
        assertEquals(PermissionRequestResult(misconfigured, false), BrowserPermissionHandlers.camera(camera).request(null))
        assertEquals("", stubCalls(), "nothing is asked on an insecure origin")
    }

    @Test
    fun aPermissionsPolicyThatForbidsTheFeatureIsRestricted() = runTest {
        installStubs("""{"policyDeny":["microphone"],"media":"grant","query":{"microphone":"prompt"}}""")
        assertEquals(PermissionStatus.Restricted, BrowserPermissionHandlers.microphone(mic).status(null))
    }

    @Test
    fun notificationsReadThePermissionAndAsk() = runTest {
        installStubs("""{"notification":{"permission":"default","answer":"denied"}}""")
        val handler = BrowserPermissionHandlers.notifications(notify)
        assertEquals(PermissionStatus.CanAsk, handler.status(null))
        assertEquals(PermissionRequestResult(PermissionStatus.Denied, true), handler.request(null))
        assertEquals("requestPermission", stubCalls())
        restoreStubs()
        installStubs("""{"notification":"absent"}""")
        assertEquals(noSuch, handler.status(null), "iOS Safari outside an installed web app has no Notification")
    }

    @Test
    fun geolocationRefusalAndAMissingFix() = runTest {
        installStubs("""{"geo":1,"query":{"geolocation":"denied"}}""")
        assertEquals(PermissionRequestResult(PermissionStatus.Denied, true), BrowserPermissionHandlers.geolocation(geo).request(null))
        restoreStubs()
        // Position unavailable (code 2) after an allow: the permission is granted, the fix is not.
        installStubs("""{"geo":2,"query":{"geolocation":"granted"}}""")
        assertEquals(PermissionRequestResult(granted, true), BrowserPermissionHandlers.geolocation(geo).request(null))
        restoreStubs()
        installStubs("""{"geo":"grant","query":{"geolocation":"prompt"}}""")
        assertEquals(PermissionRequestResult(granted, true), BrowserPermissionHandlers.geolocation(geo).request(null))
    }

    @Test
    fun theRealBrowserAnswersWithoutThrowing() = runTest {
        // No stubs: the headless browser's own Permissions API. Whatever it says, it is a status, never a throw.
        val answers = listOf(
            BrowserPermissionHandlers.camera(camera).status(null),
            BrowserPermissionHandlers.microphone(mic).status(null),
            BrowserPermissionHandlers.geolocation(geo).status(null),
            BrowserPermissionHandlers.notifications(notify).status(null),
        )
        assertTrue(answers.none { it is PermissionStatus.Misconfigured }, "the test page is a secure context: $answers")
    }

    @Test
    fun theSettingsCannotBeOpenedFromAPage() = runTest {
        assertFalse(platformPermissions(PlatformContext()).openSettings(camera))
    }

    @Test
    fun anUnknownKindIsNoSuchPermission() = runTest {
        assertEquals(noSuch, platformPermissions(PlatformContext()).status(PermissionKind("app.unknown"), null))
    }

    @Test
    fun thePromptStateIsKeptPerOrigin() = runTest {
        val store = platformPermissionStore(PlatformContext(), defaultDispatchers())
        assertEquals(PermissionPromptState(), store.load())
        val state = PermissionPromptState().withAnswer(camera, SystemAnswer.Final)
        store.save(state)
        assertEquals(state, platformPermissionStore(PlatformContext(), defaultDispatchers()).load(), "a new page reads it")
    }
}
