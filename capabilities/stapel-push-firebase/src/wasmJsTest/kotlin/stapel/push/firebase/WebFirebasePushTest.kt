package stapel.push.firebase

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.push.ProviderAvailability
import stapel.push.PushEvent
import stapel.push.PushPermission
import stapel.push.PushProvider
import stapel.result.StapelResult
import stapel.testing.TestDispatchers
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A stand-in page: `stapelPwa`'s `__stapelPwa` with a registration whose push manager holds a subscription
 * made with [usedKey] (none when empty), a granted `Notification`, and a stand-in Firebase messaging object
 * whose `getToken` takes a moment (so two calls overlap) and journals every call.
 */
@JsFun(
    """(usedKey) => {
        const decode = (key) => { const p = key.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - key.length % 4) % 4); return Uint8Array.from(atob(p), (c) => c.charCodeAt(0)); };
        const journal = [];
        const subscription = usedKey ? { options: { applicationServerKey: decode(usedKey).buffer }, unsubscribe: async () => { journal.push('unsubscribe'); return true; } } : null;
        const registration = { pushManager: { getSubscription: async () => subscription } };
        globalThis.__journal = journal;
        globalThis.__stapelPwa = { ready: Promise.resolve(registration), onPushOpen: (router) => { globalThis.__router = router; return () => { globalThis.__router = null; }; } };
        globalThis.__savedNotification = Object.getOwnPropertyDescriptor(globalThis, 'Notification');
        Object.defineProperty(globalThis, 'Notification', { configurable: true, writable: true, value: { permission: 'granted', requestPermission: () => Promise.resolve('granted') } });
        let minted = 0;
        globalThis.__stapelFirebaseMessaging = {
            getToken: (options) => new Promise((resolve) => setTimeout(() => {
                journal.push('getToken:' + options.vapidKey + ':' + (options.serviceWorkerRegistration === registration));
                resolve('web-token-' + (++minted));
            }, 20)),
            deleteToken: async () => { journal.push('deleteToken'); return true; },
        };
        delete globalThis.__stapelFcm;
        delete globalThis.__stapelFcmSdk;
    }""",
)
private external fun page(usedKey: String)

@JsFun(
    """() => {
        delete globalThis.__stapelPwa; delete globalThis.__stapelFirebaseMessaging; delete globalThis.__stapelFcm; delete globalThis.__stapelFcmSdk;
        delete globalThis.__router; delete document.visibilityState;
        const d = globalThis.__savedNotification; if (d) Object.defineProperty(globalThis, 'Notification', d);
    }""",
)
private external fun cleanPage()

@JsFun("() => globalThis.__journal.join(',')")
private external fun journal(): String

/** Posts a `stapel.push` message to the page as the service worker does, the page [visibility] as given. */
@JsFun(
    """(visibility, url) => {
        Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => visibility });
        navigator.serviceWorker.dispatchEvent(new MessageEvent('message', {
            data: { type: 'stapel.push', push: { id: 'm-1', title: 'T', body: 'B', url: url, data: { notification_type: 'new_message', url: url } } },
        }));
    }""",
)
private external fun pushFromWorker(visibility: String, url: String)

/** A tap as the page script hands it to its router: whether the router took it; "no router" when none is set. */
@JsFun(
    """(url, here) => globalThis.__router
        ? (globalThis.__router(url, 'tap-1', { notification_id: '42', url: 'https://evil.example/' }, 'T', 'B', here) ? 'taken' : 'refused')
        : 'no router'""",
)
private external fun tapFromPage(url: String, here: Boolean): String

/** Hides the page script ([hidePageScript]) and puts it back ([restorePageScript]); the token state stays. */
@JsFun("() => { globalThis.__hiddenPwa = globalThis.__stapelPwa; delete globalThis.__stapelPwa; }")
private external fun hidePageScript()

@JsFun("() => { globalThis.__stapelPwa = globalThis.__hiddenPwa; delete globalThis.__hiddenPwa; }")
private external fun restorePageScript()

/** The browser's notification permission as the page sees it now. */
@JsFun("(p) => { globalThis.Notification.permission = p; }")
private external fun notificationPermissionIs(permission: String)

/** The browser answers on its own clock: the provider's 30 s token budget must not run on the test's virtual one. */
private suspend fun <T> real(block: suspend () -> T): T = withContext(Dispatchers.Default) { block() }

class WebFirebasePushTest {
    private val config = FirebaseWebConfig(apiKey = "key", projectId = "project", messagingSenderId = "1", appId = "1:1:web:1")

    private fun TestScope.provider(vapidKey: String? = VAPID, cfg: FirebaseWebConfig? = config): PushProvider =
        webFirebasePushProvider(cfg, vapidKey, FirebaseWebSdk.Page, TestDispatchers(StandardTestDispatcher(testScheduler)))

    @AfterTest
    fun cleanUp() = cleanPage()

    @Test
    fun aTokenIsMintedOnceForCallsThatOverlap() = runTest {
        page("")
        val provider = provider()
        assertEquals(ProviderAvailability.Ready, provider.availability)
        assertEquals(PushPermission.Granted, provider.permission())
        val first = async { real { provider.token() } }
        val second = async { real { provider.token() } }
        val a = assertIs<StapelResult.Ok<*>>(first.await())
        val b = assertIs<StapelResult.Ok<*>>(second.await())
        assertEquals(a.value, b.value)
        assertEquals("getToken:$VAPID:true", journal(), "token minting is not single-flight")
    }

    @Test
    fun aSubscriptionMadeWithAnotherKeyIsReplaced() = runTest {
        page(OTHER_KEY)
        assertIs<StapelResult.Ok<*>>(real { provider().token() })
        assertEquals("deleteToken,unsubscribe,getToken:$VAPID:true", journal())
    }

    @Test
    fun aSubscriptionMadeWithTheConfiguredKeyIsKept() = runTest {
        page(VAPID)
        assertIs<StapelResult.Ok<*>>(real { provider().token() })
        assertEquals("getToken:$VAPID:true", journal())
    }

    @Test
    fun withoutConfigurationKeyOrWorkerItIsUnconfigured() = runTest {
        page("")
        assertIs<ProviderAvailability.Unconfigured>(provider(vapidKey = null).availability)
        assertIs<ProviderAvailability.Unconfigured>(provider(cfg = null).availability)
        cleanPage()
        assertIs<ProviderAvailability.Unconfigured>(provider().availability, "no stapelPwa worker on the page")
    }

    @Test
    fun aPushIsInTheForegroundExactlyWhenThePageIsVisible() = runTest {
        page("")
        val provider = provider()
        val visible = async { provider.events.first() }
        pushFromWorker("visible", "/app/news/1")
        val shown = assertIs<PushEvent.Received>(visible.await())
        assertTrue(shown.foreground, "a push to a visible page was read as background")
        assertEquals("/app/news/1", shown.message.data["url"])
        assertTrue(shown.message.data.containsKey("notification_type"))
        val hidden = async { provider.events.first() }
        pushFromWorker("hidden", "/app/news/2")
        assertEquals(false, assertIs<PushEvent.Received>(hidden.await()).foreground, "a push to a hidden page was read as foreground")
    }

    @Test
    fun aReadyProviderIsThePageScriptsRouterAndATapOpensTheCheckedUrl() = runTest {
        page("")
        val provider = provider()
        val opened = async { provider.events.first() }
        assertEquals("taken", tapFromPage("https://app.test/app/news/2", false))
        val message = assertIs<PushEvent.Opened>(opened.await()).message
        assertEquals("https://app.test/app/news/2", message.data["url"], "the raw payload link was routed, not the checked one")
        assertEquals("42", message.data["notification_id"])
        assertEquals("42", message.id)
        assertEquals(false, (opened.await() as PushEvent.Opened).here)
    }

    @Test
    fun aTapOnAWindowAlreadyOnTheUrlIsOpenedAsHere() = runTest {
        page("")
        val provider = provider()
        val opened = async { provider.events.first() }
        assertEquals("taken", tapFromPage("https://app.test/app/news/2", true))
        val event = assertIs<PushEvent.Opened>(opened.await())
        assertEquals(true, event.here, "the page's here was lost on the way to the controller")
        assertEquals("42", event.message.id)
    }

    @Test
    fun anUnconfiguredProviderLeavesTapsToThePageScript() = runTest {
        page("")
        provider(vapidKey = null)
        assertEquals("no router", tapFromPage("https://app.test/app/news/2", false))
    }

    @Test
    fun aFailedTokenRequestIsNotHandedOutAgain() = runTest {
        page("")
        hidePageScript()
        val bridge = WebFirebasePushBridge(config, VAPID, FirebaseWebSdk.Page)
        val first = CompletableDeferred<String?>()
        bridge.token { token, error -> first.complete(token ?: "error: $error") }
        assertTrue(real { first.await() }.orEmpty().startsWith("error"))
        restorePageScript()
        val second = CompletableDeferred<String?>()
        bridge.token { token, error -> second.complete(token ?: "error: $error") }
        assertEquals("web-token-1", real { second.await() }, "the first call's error was cached")
    }

    @Test
    fun noTokenIsAskedForBeforeThePermissionIsGranted() = runTest {
        page("")
        notificationPermissionIs("default")
        val bridge = WebFirebasePushBridge(config, VAPID, FirebaseWebSdk.Page)
        val answer = CompletableDeferred<String?>()
        bridge.token { token, error -> answer.complete(token ?: "error: $error") }
        assertTrue(real { answer.await() }.orEmpty().startsWith("error"))
        // Firebase's getToken asks for the permission itself: called now, the browser would prompt bare.
        assertEquals("", journal(), "getToken ran before the permission was granted")
    }

    @Test
    fun aBridgeThatStopsListeningGetsNoMorePushes() = runTest {
        page("")
        val bridge = WebFirebasePushBridge(config, VAPID, FirebaseWebSdk.Page)
        val got = mutableListOf<String?>()
        bridge.setListener(object : FirebasePushListener {
            override fun onToken(token: String) = Unit
            override fun onMessage(id: String?, title: String?, body: String?, data: Map<String, String>, foreground: Boolean) {
                got += id
            }
            override fun onOpened(id: String?, title: String?, body: String?, data: Map<String, String>, actionId: String?) = Unit
        })
        pushFromWorker("visible", "/app/news/1")
        bridge.setListener(null)
        pushFromWorker("visible", "/app/news/2")
        assertEquals(listOf<String?>("m-1"), got, "the worker listener outlived its bridge")
        assertEquals("no router", tapFromPage("https://app.test/app/news/2", false))
    }

    @Test
    fun aRunTimeSdkUrlMustCarryAnExactVersion() = runTest {
        page("")
        val dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler))
        fun availability(url: String) = webFirebasePushProvider(config, VAPID, FirebaseWebSdk.Url(url), dispatchers).availability
        assertIs<ProviderAvailability.Unconfigured>(availability("https://www.gstatic.com/firebasejs"))
        assertIs<ProviderAvailability.Unconfigured>(availability("https://www.gstatic.com/firebasejs/latest"))
        assertIs<ProviderAvailability.Unconfigured>(availability("http://cdn.example/firebasejs/13.5.1"))
        assertEquals(ProviderAvailability.Ready, availability("https://www.gstatic.com/firebasejs/13.5.1/"))
        assertEquals(ProviderAvailability.Ready, webFirebasePushProvider(config, VAPID, dispatchers = dispatchers).availability, "the bundled SDK is the default")
    }

    private companion object {
        // Two valid P-256 public keys (65 bytes, base64url), as the console gives them.
        const val VAPID = "BEl62iUYgUivxIkv69yViEuiBIa-Ib9-SkvMeAtA3LFgDzkrxZJjSgSnfckjBJuBkr3qBUYIHBQFLXYp5Nksh8U"
        const val OTHER_KEY = "BNcRdreALRFXTkOOUHK1EtK2wtaz5Ry4YfYCA_0QTpQtUbVlUls0VJXg7A8u-Ts1XbjhazAkj7I99e8QcYP7DkM"
    }
}
