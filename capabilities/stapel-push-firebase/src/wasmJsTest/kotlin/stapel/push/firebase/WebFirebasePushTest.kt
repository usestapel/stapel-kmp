package stapel.push.firebase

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
        globalThis.__stapelPwa = { ready: Promise.resolve(registration) };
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
        const d = globalThis.__savedNotification; if (d) Object.defineProperty(globalThis, 'Notification', d);
    }""",
)
private external fun cleanPage()

@JsFun("() => globalThis.__journal.join(',')")
private external fun journal(): String

/** Posts a worker message to the page as the service worker does; answers what the page acknowledged on the port. */
@JsFun(
    """(type, url) => new Promise((resolve) => {
        const channel = new MessageChannel();
        channel.port1.onmessage = (m) => resolve(m.data && m.data.handled ? 'handled' : 'not handled');
        setTimeout(() => resolve('no answer'), 1000);
        navigator.serviceWorker.dispatchEvent(new MessageEvent('message', {
            data: { type: type, id: 'm-1', title: 'T', body: 'B', data: { notification_type: 'new_message', url: url } },
            ports: [channel.port2],
        }));
    })""",
)
private external fun postFromWorker(type: String, url: String): Promise<JsString>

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
    fun theWorkersMessagesBecomeEventsAndATapIsAcknowledged() = runTest {
        page("")
        val provider = provider()
        val received = async { provider.events.first() }
        assertEquals("handled", postFromWorker("stapel-push", "/app/news/1").await<JsString>().toString())
        val message = assertIs<PushEvent.Received>(received.await()).message
        assertEquals("/app/news/1", message.data["url"])
        val opened = async { provider.events.first() }
        assertEquals("handled", postFromWorker("stapel-push-open", "/app/news/2").await<JsString>().toString(), "the tap was not taken in the app")
        assertEquals("/app/news/2", assertIs<PushEvent.Opened>(opened.await()).message.data["url"])
        assertTrue(message.data.containsKey("notification_type"))
    }

    private companion object {
        // Two valid P-256 public keys (65 bytes, base64url), as the console gives them.
        const val VAPID = "BEl62iUYgUivxIkv69yViEuiBIa-Ib9-SkvMeAtA3LFgDzkrxZJjSgSnfckjBJuBkr3qBUYIHBQFLXYp5Nksh8U"
        const val OTHER_KEY = "BNcRdreALRFXTkOOUHK1EtK2wtaz5Ry4YfYCA_0QTpQtUbVlUls0VJXg7A8u-Ts1XbjhazAkj7I99e8QcYP7DkM"
    }
}
