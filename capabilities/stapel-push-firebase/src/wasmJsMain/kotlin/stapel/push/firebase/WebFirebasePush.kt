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
     * The default: the `@firebase/app` and `@firebase/messaging` npm packages this artifact depends on at
     * exact versions (see the module's MODULE.md; Apache-2.0), bundled into the app by its web build and served from the app's own origin. It
     * is a separate chunk loaded by a dynamic `import()` at the first token request, so pages that never ask
     * for a token never load it, and nothing is fetched from another host.
     */
    public data object Bundled : FirebaseWebSdk

    /**
     * Opt-in, with its risks: the modular SDK imported at run time from [baseUrl]
     * (`<baseUrl>/firebase-app.js`, `<baseUrl>/firebase-messaging.js`, e.g.
     * `https://www.gstatic.com/firebasejs/<version>`). That is third-party code running in the page with the
     * session and the DOM; a dynamic `import()` cannot carry an integrity hash, so nothing checks what that
     * host serves; and the app's content security policy must allow the host in `script-src` (a CDN host that
     * also serves other scripts widens what the policy lets in). [baseUrl] must be `https://` and end in an
     * exact version segment (`…/12.3.4`); otherwise the provider reads as unconfigured.
     *
     * @property baseUrl the directory of the SDK's ES modules, with its exact version.
     */
    public class Url(public val baseUrl: String) : FirebaseWebSdk {
        internal val pinned: Boolean
            get() = PINNED.matches(baseUrl.trimEnd('/'))
    }

    /**
     * The app loads the SDK itself and sets `globalThis.__stapelFirebaseMessaging` to an object with
     * `getToken({vapidKey, serviceWorkerRegistration})` and `deleteToken()` (both returning promises) before
     * the first token request — its own bundle of the SDK, or a stand-in in tests.
     */
    public data object Page : FirebaseWebSdk
}

private val PINNED = Regex("https://[^/]+(/[^/]+)*/v?\\d+\\.\\d+\\.\\d+")

/**
 * The Firebase push provider in a browser: FCM web tokens minted by the Firebase web SDK ([sdk], bundled
 * with the app by default) on the page's `stapelPwa` service worker with the project's [vapidKey] (Cloud
 * Messaging → Web push certificates, the public key). The worker shows every push (also with the app open:
 * an installed iOS web app loses a subscription whose pushes are not shown) and posts it to the app's
 * windows; a tap is routed by the page script, and this provider is its router while ready: the tap becomes
 * a [stapel.push.PushEvent.Opened] carrying the URL the worker checked (see `stapelPwa`). Unsupported where
 * the browser has no Web Push (an iOS Safari tab: only the app added to the home screen has it);
 * unconfigured without [config], [vapidKey] or the page's `stapelPwa` worker, or with an unpinned
 * [FirebaseWebSdk.Url].
 */
public fun webFirebasePushProvider(
    config: FirebaseWebConfig?,
    vapidKey: String?,
    sdk: FirebaseWebSdk = FirebaseWebSdk.Bundled,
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

/** The bridge over the browser: the Notification and Push APIs, the page's worker and script, the Firebase web SDK. */
internal class WebFirebasePushBridge(
    private val config: FirebaseWebConfig?,
    private val vapidKey: String?,
    private val sdk: FirebaseWebSdk,
) : FirebasePushBridge {
    private val scope = MainScope()
    private var unrouted: JsAny? = null
    private var unlistened: JsAny? = null
    private val mode: String = when (sdk) {
        FirebaseWebSdk.Bundled -> "bundled"
        FirebaseWebSdk.Page -> "page"
        is FirebaseWebSdk.Url -> "url"
    }
    private val sdkUrl: String get() = (sdk as? FirebaseWebSdk.Url)?.baseUrl?.trimEnd('/').orEmpty()

    override fun configured(): Boolean =
        config?.complete == true && !vapidKey.isNullOrBlank() && hasPageWorker() &&
            (sdk !is FirebaseWebSdk.Url || sdk.pinned)

    override fun permission(completion: (status: String) -> Unit) = completion(notificationPermission())

    override fun requestPermission(provisional: Boolean, completion: (status: String) -> Unit) {
        scope.launch { completion(attempt("denied") { requestNotificationPermission().await<JsString>().toString() }) }
    }

    override fun token(completion: (token: String?, error: String?) -> Unit) {
        val cfg = config ?: return completion(null, "no Firebase web configuration")
        val key = vapidKey ?: return completion(null, "no VAPID key")
        scope.launch {
            val answer = attempt("error|the browser threw") { fcmToken(cfg.toJson(), key, mode, sdkUrl).await<JsString>().toString() }
            if (answer.startsWith("ok|")) completion(answer.removePrefix("ok|"), null) else completion(null, answer.substringAfter('|'))
        }
    }

    override fun deleteToken(completion: (error: String?) -> Unit) {
        if (config == null) return completion(null)
        scope.launch { completion(attempt<String?>("the browser threw") { fcmDeleteToken().await<JsString?>()?.toString() }) }
    }

    override fun setListener(listener: FirebasePushListener?) {
        unrouted?.let { stopRouting(it) }
        unrouted = null
        unlistened?.let { stopRouting(it) }
        unlistened = null
        if (listener == null) return
        unlistened = listenToWorker { kind, id, title, body, flat -> listener.onMessage(id, title, body, unflatten(flat), foreground = kind == "foreground") }
        unrouted = routeTaps { title, body, flat, here ->
            // The page script's router: the tap is the app's now; the controller opens its link through the
            // app's PushLinkOpener (not when the window is already on it) and tells the open listeners (the
            // feed row is marked read).
            val data = unflatten(flat)
            val id = data["notification_id"]
            if (listener is PageTapListener) listener.onPageTap(id, title, body, data, here) else listener.onOpened(id, title, body, data, null)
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
 * `ok|<token>` or `error|<description>`. Single flight: a second call while one runs gets the same answer;
 * a finished one (an answer or an error) is never handed out again. A subscription made with another
 * application server key (the VAPID key changed) is dropped first, so the token is minted for the
 * configured key. [mode]: `bundled` (the npm package, a lazily loaded chunk of the app), `page`
 * (`globalThis.__stapelFirebaseMessaging`), `url` (imported from [sdkUrl]).
 */
@JsFun(
    """(configJson, vapidKey, mode, sdkUrl) => {
        const g = globalThis;
        const st = g.__stapelFcm || (g.__stapelFcm = {});
        if (st.inflight) return st.inflight;
        const decode = (key) => {
            const padded = key.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - key.length % 4) % 4);
            return Uint8Array.from(atob(padded), (c) => c.charCodeAt(0));
        };
        const same = (a, b) => a.length === b.length && a.every((v, i) => v === b[i]);
        const load = async () => {
            if (mode === 'page') {
                if (!g.__stapelFirebaseMessaging) throw new Error('no Firebase web SDK on the page (set __stapelFirebaseMessaging)');
                return g.__stapelFirebaseMessaging;
            }
            const appModule = mode === 'url'
                ? await import(/* webpackIgnore: true */ sdkUrl + '/firebase-app.js')
                : await import('@firebase/app');
            const messagingModule = mode === 'url'
                ? await import(/* webpackIgnore: true */ sdkUrl + '/firebase-messaging.js')
                : await import('@firebase/messaging');
            const name = 'stapel-push';
            const app = appModule.getApps().find((a) => a.name === name) || appModule.initializeApp(JSON.parse(configJson), name);
            const instance = messagingModule.getMessaging(app);
            return {
                getToken: (options) => messagingModule.getToken(instance, options),
                deleteToken: () => messagingModule.deleteToken(instance),
            };
        };
        const run = (async () => {
            try {
                const pwa = g.__stapelPwa;
                const registration = pwa ? await pwa.ready : null;
                if (!registration || !registration.pushManager) return 'error|no service worker (build the web app with stapelPwa)';
                if (Notification.permission !== 'granted') return 'error|notifications are not permitted';
                const messaging = await (g.__stapelFcmSdk || (g.__stapelFcmSdk = load().catch((e) => { g.__stapelFcmSdk = null; throw e; })));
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
            }
        })();
        // Cleared once settled, also when it settled before this line ran (no await on its way out).
        st.inflight = run;
        run.then(() => { if (st.inflight === run) st.inflight = null; });
        return run;
    }""",
)
private external fun fcmToken(configJson: String, vapidKey: String, mode: String, sdkUrl: String): Promise<JsString>

/** null when deleted (or nothing to delete), else a description. */
@JsFun(
    """() => (async () => {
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
private external fun fcmDeleteToken(): Promise<JsString?>

/**
 * The worker's `stapel.push` messages to this page (a push arrived): [listener] gets `foreground` when the
 * page is visible, else `background`. Returns the function that stops listening, or null without a worker.
 */
@JsFun(
    """(listener) => {
        if (!('serviceWorker' in navigator)) return null;
        const flat = (data) => Object.keys(data || {}).filter((k) => typeof data[k] === 'string')
            .map((k) => k + '\u0000' + data[k]).join('\u0000');
        const on = (event) => {
            const m = event.data;
            if (!m || m.type !== 'stapel.push' || !m.push || typeof m.push !== 'object') return;
            const p = m.push;
            const data = Object.assign({}, p.data || {});
            if (typeof p.url === 'string' && typeof data.url !== 'string') data.url = p.url;
            try {
                listener(document.visibilityState === 'visible' ? 'foreground' : 'background', p.id || null, p.title || null, p.body || null, flat(data));
            } catch (e) { /* the listener's own fault */ }
        };
        navigator.serviceWorker.addEventListener('message', on);
        return () => navigator.serviceWorker.removeEventListener('message', on);
    }""",
)
private external fun listenToWorker(listener: (String, String?, String?, String?, String) -> Unit): JsAny?

/**
 * Makes [router] the page script's tap router (`__stapelPwa.onPushOpen`): it gets the tap's title, body,
 * data (`url` is the URL the worker and the page checked) and whether the window is already on that URL,
 * and answers whether the app took it. Returns the function that unsets it, or null on a page without the
 * script.
 */
@JsFun(
    """(router) => {
        const pwa = globalThis.__stapelPwa;
        if (!pwa || typeof pwa.onPushOpen !== 'function') return null;
        const flat = (data) => Object.keys(data || {}).filter((k) => typeof data[k] === 'string')
            .map((k) => k + '\u0000' + data[k]).join('\u0000');
        return pwa.onPushOpen((url, tap, data, title, body, here) => {
            const all = Object.assign({}, data || {}, { url: url });
            return router(title || null, body || null, flat(all), here === true) === true;
        });
    }""",
)
private external fun routeTaps(router: (String?, String?, String, Boolean) -> Boolean): JsAny?

@JsFun("(stop) => { try { stop(); } catch (e) { /* already gone */ } }")
private external fun stopRouting(stop: JsAny)
