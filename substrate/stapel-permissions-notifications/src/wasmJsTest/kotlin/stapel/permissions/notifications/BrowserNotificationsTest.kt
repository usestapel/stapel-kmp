package stapel.permissions.notifications

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.platformPermissions
import stapel.runtime.PlatformContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

@JsFun(
    """(json) => {
    const spec = JSON.parse(json); const saved = [];
    const define = (t, n, v) => { saved.push([t, n, Object.getOwnPropertyDescriptor(t, n)]); Object.defineProperty(t, n, { configurable: true, writable: true, value: v }); };
    globalThis.__calls = [];
    define(navigator, 'permissions', { query: (d) => Promise.resolve({ state: spec.state }) });
    define(navigator, 'mediaDevices', { getUserMedia: (c) => { __calls.push(c.video ? 'video' : 'audio'); return Promise.resolve({ getTracks: () => [] }); } });
    define(navigator, 'geolocation', { getCurrentPosition: (ok) => { __calls.push('position'); ok({}); } });
    define(globalThis, 'Notification', { permission: spec.notification, requestPermission: () => { __calls.push('notification'); return Promise.resolve('granted'); } });
    globalThis.__restore = () => { for (const [t, n, d] of saved.reverse()) { if (d) Object.defineProperty(t, n, d); else delete t[n]; } };
}""",
)
private external fun stub(json: String)

@JsFun("() => { if (globalThis.__restore) globalThis.__restore(); globalThis.__restore = undefined; }")
private external fun restore()

@JsFun("() => globalThis.__calls.join(',')")
private external fun calls(): String

/** In a browser the kind is answered by the Web API it names, through its own artifact. */
class BrowserNotificationsTest {
    private val platform = platformPermissions(PlatformContext())

    // The browser answers on real time, so the status limit runs on it too.
    private suspend fun status(kind: PermissionKind) = withContext(Dispatchers.Default) { platform.status(kind, null) }

    @AfterTest
    fun cleanUp() = restore()

    @Test
    fun theKindReadsAndAsksTheBrowser() = runTest {
        stub("""{"state":"prompt","notification":"default"}""")
        assertEquals(PermissionStatus.CanAsk, status(PermissionKind.Notifications))
        assertEquals(PermissionRequestResult(PermissionStatus.Granted(), prompted = true), platform.request(PermissionKind.Notifications, null))
        assertEquals("notification", calls())
    }

    @Test
    fun provisionalIsTheSameAsNotificationsInABrowser() = runTest {
        stub("""{"state":"prompt","notification":"denied"}""")
        assertEquals(PermissionStatus.Denied, status(PermissionKind.NotificationsProvisional))
    }
}
