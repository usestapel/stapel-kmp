package stapel.permissions.location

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
class BrowserLocationTest {
    private val platform = platformPermissions(PlatformContext())

    @AfterTest
    fun cleanUp() = restore()

    @Test
    fun theKindReadsAndAsksTheBrowser() = runTest {
        stub("""{"state":"prompt","notification":"default"}""")
        // The browser answers on real time, so the status limit runs on it too.
        val status = withContext(Dispatchers.Default) { platform.status(PermissionKind.LocationWhenInUse, null) }
        assertEquals(PermissionStatus.CanAsk, status)
        assertEquals(PermissionRequestResult(PermissionStatus.Granted(), prompted = true), platform.request(PermissionKind.LocationWhenInUse, null))
        assertEquals("position", calls())
    }

    @Test
    fun aPageHasNoBackgroundLocation() = runTest {
        val none = PermissionStatus.Unsupported(stapel.permissions.UnsupportedReason.NoSuchPermission)
        assertEquals(none, platform.status(PermissionKind.LocationAlways, null))
        assertEquals(PermissionRequestResult(none, prompted = false), platform.request(PermissionKind.LocationAlways, null))
    }
}
