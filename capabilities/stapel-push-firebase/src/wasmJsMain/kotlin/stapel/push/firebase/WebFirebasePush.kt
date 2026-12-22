package stapel.push.firebase

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import stapel.push.DevicePlatform
import stapel.push.PushProvider
import stapel.runtime.NoopLogger
import stapel.runtime.StapelDispatchers
import stapel.runtime.StapelLogger
import kotlin.js.Promise

/**
 * The Firebase web app's configuration (Firebase console → Project settings → Your apps → the web app).
 * Not a secret: it identifies the project to the browser.
 *
 * @property apiKey `apiKey`.
 * @property projectId `projectId`.
 * @property messagingSenderId `messagingSenderId`.
 * @property appId `appId`.
 * @property authDomain `authDomain`, when the console gives one.
 * @property storageBucket `storageBucket`, when the console gives one.
 */
public class FirebaseWebConfig(
    public val apiKey: String,
    public val projectId: String,
    public val messagingSenderId: String,
    public val appId: String,
    public val authDomain: String? = null,
    public val storageBucket: String? = null,
) {
    internal fun toJson(): String = buildString {
        append('{')
        listOfNotNull(
            "apiKey" to apiKey,
            "projectId" to projectId,
            "messagingSenderId" to messagingSenderId,
            "appId" to appId,
            authDomain?.let { "authDomain" to it },
            storageBucket?.let { "storageBucket" to it },
        ).joinTo(this, ",") { (k, v) -> "\"$k\":\"${v.replace("\\", "\\\\").replace("\"", "\\\"")}\"" }
        append('}')
    }

    internal val complete: Boolean
        get() = listOf(apiKey, projectId, messagingSenderId, appId).all { it.isNotBlank() }
}

/**
 * Where the provider gets the Firebase web SDK. The SDK stays behind this seam: the provider calls only
 * `getToken` and `deleteToken` of `firebase/messaging`, through the page's own service worker.
 */
public sealed interface FirebaseWebSdk {
    /**
     * The modular SDK imported from [baseUrl] at the first token request (`<baseUrl>/firebase-app.js`,
     * `<baseUrl>/firebase-messaging.js`, e.g. `https://www.gstatic.com/firebasejs/<version>`): the app pins
     * the version, and its content security policy allows the origin.
     *
     * @property baseUrl the directory of the SDK's ES modules.
     */
    public class Url(public val baseUrl: String) : FirebaseWebSdk

    /**
     * The app loads the SDK itself and sets `globalThis.__stapelFirebaseMessaging` to an object with
     * `getToken({vapidKey, serviceWorkerRegistration})` and `deleteToken()` (both returning promises) before
     * the first token request — a bundled SDK, or a stand-in in tests.
     */
    public data object Page : FirebaseWebSdk
}

/**
 * The Firebase push provider in a browser: FCM web tokens minted by the Firebase web SDK on the page's
 * `stapelPwa` service worker with the project's [vapidKey] (Cloud Messaging → Web push certificates, the
 * public key). The worker shows every push (also with the app open: an installed iOS web app loses a
 * subscription whose pushes are not shown) and posts it to the app's windows; a tap focuses an app window
 * and routes in the app (see `stapelPwa`). Unsupported where the browser has no Web Push (an iOS Safari
 * tab: only the app added to the home screen has it); unconfigured without [config], [vapidKey] or the
 * page's `stapelPwa` worker.
 */
public fun webFirebasePushProvider(
    config: FirebaseWebConfig?,
    vapidKey: String?,
    sdk: FirebaseWebSdk,
    dispatchers: StapelDispatchers,
    logger: StapelLogger = NoopLogger,
): PushProvider = BridgePushProvider(
    bridge = if (webPushSupported()) WebFirebasePushBridge(config, vapidKey, sdk) else null,
    platform = DevicePlatform.Web,
    configFile = configFileOf(DevicePlatform.Web),
    unsupportedReason = "this browser has no Web Push (on iOS: open the app added to the home screen)",
    dispatchers = dispatchers,
    logger = logger,
)

/** The bridge over the browser: the Notification and Push APIs, the page's worker, the Firebase web SDK. */
internal class WebFirebasePushBridge(
    private val config: FirebaseWebConfig?,
    private val vapidKey: String?,
    private val sdk: FirebaseWebSdk,
) : FirebasePushBridge {
    private val scope = MainScope()
    private val sdkUrl: String get() = (sdk as? FirebaseWebSdk.Url)?.baseUrl?.trimEnd('/').orEmpty()

    override fun configured(): Boolean =
        config?.complete == true && !vapidKey.isNullOrBlank() && hasPageWorker() &&
            (sdk is FirebaseWebSdk.Page || sdkUrl.isNotEmpty())

    override fun permission(completion: (status: String) -> Unit) = completion(notificationPermission())

    override fun requestPermission(provisional: Boolean, completion: (status: String) -> Unit) {
        scope.launch { completion(attempt("denied") { requestNotificationPermission().await<JsString>().toString() }) }
    }

    override fun token(completion: (token: String?, error: String?) -> Unit) {
        val cfg = config ?: return completion(null, "no Firebase web configuration")
        val key = vapidKey ?: return completion(null, "no VAPID key")
        scope.launch {
            val answer = attempt("error|the browser threw") { fcmToken(cfg.toJson(), key, sdkUrl).await<JsString>().toString() }
            if (answer.startsWith("ok|")) completion(answer.removePrefix("ok|"), null) else completion(null, answer.substringAfter('|'))
        }
    }

    override fun deleteToken(completion: (error: String?) -> Unit) {
        val cfg = config ?: return completion(null)
        scope.launch { completion(attempt<String?>("the browser threw") { fcmDeleteToken(cfg.toJson(), sdkUrl).await<JsString?>()?.toString() }) }
    }

    override fun setListener(listener: FirebasePushListener?) {
        listenToWorker { kind, id, title, body, flat ->
            val target = listener ?: return@listenToWorker false
            val data = unflatten(flat)
            when (kind) {
                "open" -> target.onOpened(id, title, body, data, null)
                else -> target.onMessage(id, title, body, data, foreground = kind == "foreground")
            }
            true
        }
    }

    // The worker shows every push; the in-app banner is the app's, on PushEvent.Received(foreground = true).
    override fun setForegroundPresentation(mode: String) = Unit

    override fun ensureChannel(id: String, name: String, importance: String) = Unit
}

private const val FIELD = '\u0000'

/** `k\u0000v\u0000k\u0000v` → a map (the worker's `data` crosses as one string). */
internal fun unflatten(flat: String): Map<String, String> {
    if (flat.isEmpty()) return emptyMap()
    val parts = flat.split(FIELD)
    return (0 until parts.size / 2).associate { parts[2 * it] to parts[2 * it + 1] }
}

private suspend fun <T> attempt(fallback: T, block: suspend () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    fallback
}

@JsFun("() => typeof navigator !== 'undefined' && 'serviceWorker' in navigator && 'PushManager' in globalThis && 'Notification' in globalThis")
private external fun webPushSupported(): Boolean

@JsFun("() => !!(globalThis.__stapelPwa && globalThis.__stapelPwa.ready)")
private external fun hasPageWorker(): Boolean

@JsFun("() => { const p = Notification.permission; return p === 'granted' ? 'granted' : p === 'denied' ? 'denied' : 'notDetermined'; }")
private external fun notificationPermission(): String

@JsFun(
    """() => Promise.resolve(Notification.requestPermission()).then(
        (p) => p === 'granted' ? 'granted' : p === 'denied' ? 'denied' : 'notDetermined',
        () => 'denied')""",
)
private external fun requestNotificationPermission(): Promise<JsString>

/**
 * `ok|<token>` or `error|<description>`. Single flight: a second call while one runs gets the same answer.
 * A subscription made with another application server key (the VAPID key changed) is dropped first, so
 * the token is minted for the configured key.
 */
@JsFun(
    """(configJson, vapidKey, sdkUrl) => {
        const g = globalThis;
        const st = g.__stapelFcm || (g.__stapelFcm = {});
        if (st.inflight) return st.inflight;
        const decode = (key) => {
            const padded = key.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - key.length % 4) % 4);
            return Uint8Array.from(atob(padded), (c) => c.charCodeAt(0));
        };
        const same = (a, b) => a.length === b.length && a.every((v, i) => v === b[i]);
        st.inflight = (async () => {
            try {
                const pwa = g.__stapelPwa;
                const registration = pwa ? await pwa.ready : null;
                if (!registration || !registration.pushManager) return 'error|no service worker (build the web app with stapelPwa)';
                if (Notification.permission !== 'granted') return 'error|notifications are not permitted';
                const messaging = await (g.__stapelFcmSdk || (g.__stapelFcmSdk = (async () => {
                    if (g.__stapelFirebaseMessaging) return g.__stapelFirebaseMessaging;
                    if (!sdkUrl) throw new Error('no Firebase web SDK on the page');
                    const appModule = await import(sdkUrl + '/firebase-app.js');
                    const messagingModule = await import(sdkUrl + '/firebase-messaging.js');
                    const name = 'stapel-push';
                    const app = appModule.getApps().find((a) => a.name === name) || appModule.initializeApp(JSON.parse(configJson), name);
                    const instance = messagingModule.getMessaging(app);
                    return {
                        getToken: (options) => messagingModule.getToken(instance, options),
                        deleteToken: () => messagingModule.deleteToken(instance),
                    };
                })().catch((e) => { g.__stapelFcmSdk = null; throw e; })));
                const existing = await registration.pushManager.getSubscription();
                const used = existing && existing.options && existing.options.applicationServerKey;
                if (used && !same(new Uint8Array(used), decode(vapidKey))) {
                    try { await messaging.deleteToken(); } catch (e) { /* the old token may be gone already */ }
                    try { await existing.unsubscribe(); } catch (e) { /* replaced below */ }
                }
                const token = await messaging.getToken({ vapidKey: vapidKey, serviceWorkerRegistration: registration });
                return token ? 'ok|' + token : 'error|empty token';
            } catch (e) {
                return 'error|' + ((e && e.name) || 'Error') + ': ' + ((e && e.message) || e);
            } finally {
                st.inflight = null;
            }
        })();
        return st.inflight;
    }""",
)
private external fun fcmToken(configJson: String, vapidKey: String, sdkUrl: String): Promise<JsString>

/** null when deleted (or nothing to delete), else a description. */
@JsFun(
    """(configJson, sdkUrl) => (async () => {
        const g = globalThis;
        try {
            const messaging = g.__stapelFcmSdk ? await g.__stapelFcmSdk : g.__stapelFirebaseMessaging;
            if (messaging) { await messaging.deleteToken(); return null; }
            const pwa = g.__stapelPwa;
            const registration = pwa ? await pwa.ready : null;
            const existing = registration && registration.pushManager ? await registration.pushManager.getSubscription() : null;
            if (existing) await existing.unsubscribe();
            return null;
        } catch (e) {
            return ((e && e.name) || 'Error') + ': ' + ((e && e.message) || e);
        }
    })()""",
)
private external fun fcmDeleteToken(configJson: String, sdkUrl: String): Promise<JsString?>

/**
 * The worker's messages to this page: `stapel-push` (a push arrived: `foreground` when the page is
 * visible, else `background`) and `stapel-push-open` (a tap: answered on the message's port with
 * `{handled}`, so the worker navigates or opens a window when the app did not take it).
 */
@JsFun(
    """(listener) => {
        if (!('serviceWorker' in navigator)) return;
        const flat = (data) => Object.keys(data || {}).filter((k) => typeof data[k] === 'string')
            .map((k) => k + '\u0000' + data[k]).join('\u0000');
        navigator.serviceWorker.addEventListener('message', (event) => {
            const m = event.data;
            if (!m || (m.type !== 'stapel-push' && m.type !== 'stapel-push-open')) return;
            let handled = false;
            try {
                const kind = m.type === 'stapel-push-open' ? 'open' : (document.visibilityState === 'visible' ? 'foreground' : 'background');
                handled = listener(kind, m.id || null, m.title || null, m.body || null, flat(m.data));
            } catch (e) { handled = false; }
            if (event.ports && event.ports[0]) event.ports[0].postMessage({ handled: !!handled });
        });
    }""",
)
private external fun listenToWorker(listener: (String, String?, String?, String?, String) -> Boolean)
