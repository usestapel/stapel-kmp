@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import kotlinx.coroutines.await
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptState
import stapel.permissions.PermissionPromptStore
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.UnsupportedReason
import stapel.permissions.statusLimit
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import kotlin.js.Promise

// The browser half of the layer, kept behaviour-for-behaviour equal to `@stapel/permissions-react`'s
// `browserPlatform` (its rules 1–8, quoted in short):
//  1. "not yet asked" is not "no": can-ask and unsupported are not refusals;
//  2. `denied` is terminal: only the site settings change it, and no API opens them (`openSettings` false);
//  3. the Permissions API is not everywhere (Safari throws for media names, Firefox lacks them): without an
//     answer the status is can-ask, unless the layer remembers a final refusal (`previous == Final`);
//  4. the prompt is a side effect of the capability call: the request makes the smallest such call and
//     throws the result away (a camera stream is stopped at once);
//  5. an unanswered prompt never calls back: every request is raced against a decision timeout, applied
//     only while the Permissions API still says the question is open;
//  6. browsers prompt only inside a user gesture: each request calls the browser API before its first
//     `await` (here: synchronously inside the JS function the handler calls);
//  7. an insecure origin cannot ask at all: `Misconfigured(["secure-context"])`;
//  8. a frame's Permissions-Policy can forbid a feature: `Restricted`;
//  9. a media grant holds for the page: once the page got a stream, the status is granted until the
//     Permissions API says denied (Chrome's "allow this time" and Firefox's unremembered grant keep
//     answering `prompt`; Safari has no answer at all), so a recorder asks once, not on every start.
// 10. a permissions query may never settle: the status is then `unknown` (the Kotlin side keeps the time),
//     and inside a request a query is raced against the status limit, so only the prompt is waited on.
// The JS below is that module's logic; answers cross the boundary as `<status>|<prompted>` strings.

@JsFun(
    """() => {
    if (globalThis.__stapelPermissions) return;
    const nav = () => (typeof navigator === 'undefined' ? undefined : navigator);
    const insecure = () => typeof isSecureContext !== 'undefined' && !isSecureContext;
    const policyAllows = (feature) => {
        if (typeof document === 'undefined') return true;
        const policy = document.permissionsPolicy || document.featurePolicy;
        if (!policy || typeof policy.allowsFeature !== 'function') return true;
        try { return policy.allowsFeature(feature); } catch (e) { return true; }
    };
    const query = async (name) => {
        const p = nav() && nav().permissions;
        if (!p || typeof p.query !== 'function') return null;
        try {
            const r = await p.query({ name });
            return r.state === 'granted' || r.state === 'denied' ? r.state : 'prompt';
        } catch (e) { return null; }
    };
    const queryInTime = async (name, ms) => {
        let timer;
        const late = new Promise((resolve) => { timer = setTimeout(() => resolve('silent'), ms); });
        const state = await Promise.race([query(name), late]);
        clearTimeout(timer);
        return state;
    };
    const fromQuery = (state, previousFinal) => {
        if (state === 'silent') return 'unknown';
        if (state === 'granted') return 'granted';
        if (state === 'denied') return 'denied';
        if (state === 'prompt') return 'can_ask';
        return previousFinal ? 'denied' : 'can_ask';
    };
    const afterRefusal = async (name, ms) => {
        const state = await queryInTime(name, ms);
        // Refused, and nothing says for good: the browser settles it at the next request.
        if (state === 'prompt' || state === 'silent') return 'can_ask|1';
        if (state === 'granted') return 'granted|1';
        return 'denied|1';
    };
    const bounded = async (name, attempt, timeoutMs, ms) => {
        let timer;
        const deadline = new Promise((resolve) => { timer = setTimeout(() => resolve(null), timeoutMs); });
        const raced = await Promise.race([attempt, deadline]);
        clearTimeout(timer);
        if (raced !== null) return raced;
        const state = await queryInTime(name, ms);
        if (state === 'granted') return await attempt;
        if (state === 'denied') return 'denied|1';
        return 'can_ask|0';
    };
    const errorName = (reason) => (reason && typeof reason.name === 'string' ? reason.name : undefined);
    const notificationApi = () =>
        typeof Notification === 'undefined' || typeof Notification.requestPermission !== 'function' ? undefined : Notification;
    const readNotification = (n) => (n.permission === 'granted' ? 'granted' : n.permission === 'denied' ? 'denied' : 'can_ask');
    const grantedInPage = new Set();
    const mediaAvailable = () => { const n = nav(); return !!(n && n.mediaDevices && typeof n.mediaDevices.getUserMedia === 'function'); };
    const geoAvailable = () => { const n = nav(); return !!(n && n.geolocation && typeof n.geolocation.getCurrentPosition === 'function'); };

    const status = async (kind, previousFinal) => {
        if (insecure()) return 'insecure';
        if (kind === 'notifications') {
            const n = notificationApi();
            return n === undefined ? 'no_such' : readNotification(n);
        }
        if (kind === 'camera' || kind === 'microphone') {
            if (!mediaAvailable()) return 'no_such';
            if (!policyAllows(kind)) return 'restricted';
            const state = await query(kind);
            if (state === 'denied') { grantedInPage.delete(kind); return 'denied'; }
            if (grantedInPage.has(kind)) return 'granted';
            return fromQuery(state, previousFinal);
        }
        if (kind === 'geolocation') {
            if (!geoAvailable()) return 'no_such';
            if (!policyAllows('geolocation')) return 'restricted';
            return fromQuery(await query('geolocation'), previousFinal);
        }
        return 'no_such';
    };

    const request = (kind, previousFinal, timeoutMs, ms) => {
        if (insecure()) return Promise.resolve('insecure|0');
        if (kind === 'notifications') {
            const n = notificationApi();
            if (n === undefined) return Promise.resolve('no_such|0');
            return new Promise((resolve) => {
                const done = (answer) => resolve(
                    (answer === 'granted' ? 'granted' : answer === 'denied' ? 'denied' : 'can_ask') + '|1');
                // Old Safari takes a callback and returns undefined; the rest return a promise.
                const pending = n.requestPermission(done);
                if (pending !== undefined && typeof pending.then === 'function') {
                    pending.then(done, () => resolve(readNotification(n) + '|0'));
                }
            });
        }
        if (kind === 'camera' || kind === 'microphone') {
            const devices = nav() && nav().mediaDevices;
            if (!devices || typeof devices.getUserMedia !== 'function') return Promise.resolve('no_such|0');
            let started;
            try {
                started = devices.getUserMedia(kind === 'camera' ? { video: true } : { audio: true });
            } catch (reason) {
                started = Promise.reject(reason);
            }
            const attempt = started.then(
                (stream) => { stream.getTracks().forEach((t) => t.stop()); grantedInPage.add(kind); return 'granted|1'; },
                async (reason) => {
                    const name = errorName(reason);
                    if (name === 'NotAllowedError' || name === 'SecurityError') return afterRefusal(kind, ms);
                    // No such device: absent, not refused.
                    if (name === 'NotFoundError' || name === 'DevicesNotFoundError' || name === 'OverconstrainedError') return 'no_such|0';
                    // In use elsewhere, a driver error: the permission may well be granted.
                    return fromQuery(await queryInTime(kind, ms), previousFinal) + '|0';
                });
            return bounded(kind, attempt, timeoutMs, ms);
        }
        if (kind === 'geolocation') {
            const geo = nav() && nav().geolocation;
            if (!geo || typeof geo.getCurrentPosition !== 'function') return Promise.resolve('no_such|0');
            const attempt = new Promise((resolve) => {
                geo.getCurrentPosition(
                    () => resolve('granted|1'),
                    (error) => {
                        // Read as a number: the constants live on the instance.
                        if (error && error.code === 1) { afterRefusal('geolocation', ms).then(resolve); return; }
                        // No fix or a timeout says nothing about permission.
                        queryInTime('geolocation', ms).then((state) => resolve(
                            fromQuery(state, previousFinal) + '|' + (state !== 'prompt' && state !== 'silent' ? '1' : '0')));
                    },
                    { enableHighAccuracy: false, timeout: 10000, maximumAge: 120000 });
            });
            return bounded('geolocation', attempt, timeoutMs, ms);
        }
        return Promise.resolve('no_such|0');
    };

    globalThis.__stapelPermissions = {
        status: (kind, previousFinal) => status(kind, previousFinal).catch(() => 'no_such'),
        request: (kind, previousFinal, timeoutMs, ms) => request(kind, previousFinal, timeoutMs, ms).catch(() => 'can_ask|0'),
        grantedInPage: grantedInPage,
    };
}""",
)
private external fun installBrowserPermissions()

@JsFun("(kind, previousFinal) => globalThis.__stapelPermissions.status(kind, previousFinal)")
private external fun browserStatus(kind: String, previousFinal: Boolean): Promise<JsString>

@JsFun("(kind, previousFinal, timeoutMs, ms) => globalThis.__stapelPermissions.request(kind, previousFinal, timeoutMs, ms)")
private external fun browserRequest(kind: String, previousFinal: Boolean, timeoutMs: Int, statusLimitMs: Int): Promise<JsString>

/** How long an unanswered browser prompt is waited on (rule 5); the React platform's default. */
internal const val DECISION_TIMEOUT_MS: Int = 20_000

/** The answer of the JS side (`granted`, `denied`, `can_ask`, `no_such`, `insecure`, `restricted`, `unknown`). */
internal fun browserStatusOf(code: String): PermissionStatus = when (code) {
    "granted" -> PermissionStatus.Granted()
    "denied" -> PermissionStatus.Denied
    "can_ask" -> PermissionStatus.CanAsk
    "insecure" -> PermissionStatus.Misconfigured(listOf(SECURE_CONTEXT))
    "restricted" -> PermissionStatus.Restricted
    "unknown" -> PermissionStatus.Unknown
    else -> PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission)
}

/** What [PermissionStatus.Misconfigured] names on an insecure origin (an `http:` page that is not localhost). */
internal const val SECURE_CONTEXT: String = "secure-context"

/** A browser capability behind the shared JS logic: `notifications`, `camera`, `microphone`, `geolocation`. */
private class BrowserPermissionHandler(
    override val kind: PermissionKind,
    private val capability: String,
    private val decisionTimeoutMs: Int,
) : PermissionHandler {
    init {
        installBrowserPermissions()
    }

    override suspend fun status(previous: SystemAnswer?): PermissionStatus =
        browserStatusOf(browserStatus(capability, previous == SystemAnswer.Final).await<JsString>().toString())

    override suspend fun request(previous: SystemAnswer?): PermissionRequestResult {
        val statusLimitMs = statusLimit().inWholeMilliseconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val answer = browserRequest(capability, previous == SystemAnswer.Final, decisionTimeoutMs, statusLimitMs).await<JsString>().toString()
        return PermissionRequestResult(browserStatusOf(answer.substringBefore('|')), prompted = answer.substringAfter('|') == "1")
    }
}

/** The browser's handlers, for the per-kind artifacts (whose `wasmJsMain` delegates here). */
@InternalStapelApi
public object BrowserPermissionHandlers {
    /** `Notification.permission` / `Notification.requestPermission()`. */
    public fun notifications(kind: PermissionKind, decisionTimeoutMs: Int = DECISION_TIMEOUT_MS): PermissionHandler =
        BrowserPermissionHandler(kind, "notifications", decisionTimeoutMs)

    /** The camera: Permissions API `camera`, asked through `getUserMedia({ video: true })`. */
    public fun camera(kind: PermissionKind, decisionTimeoutMs: Int = DECISION_TIMEOUT_MS): PermissionHandler =
        BrowserPermissionHandler(kind, "camera", decisionTimeoutMs)

    /** The microphone: Permissions API `microphone`, asked through `getUserMedia({ audio: true })`. */
    public fun microphone(kind: PermissionKind, decisionTimeoutMs: Int = DECISION_TIMEOUT_MS): PermissionHandler =
        BrowserPermissionHandler(kind, "microphone", decisionTimeoutMs)

    /** Location while the page is open: Permissions API `geolocation`, asked through `getCurrentPosition`. */
    public fun geolocation(kind: PermissionKind, decisionTimeoutMs: Int = DECISION_TIMEOUT_MS): PermissionHandler =
        BrowserPermissionHandler(kind, "geolocation", decisionTimeoutMs)

    /** A kind the web has no counterpart for: [UnsupportedReason.NoSuchPermission]. */
    public fun unsupported(kind: PermissionKind): PermissionHandler =
        FixedPermissionHandler(kind, PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission))

    /** A kind the web serves without any permission (a file picker, a download): [UnsupportedReason.NotNeeded]. */
    public fun notNeeded(kind: PermissionKind): PermissionHandler =
        FixedPermissionHandler(kind, PermissionStatus.Unsupported(UnsupportedReason.NotNeeded))
}

@JsFun("(k) => { try { return globalThis.localStorage.getItem(k); } catch (e) { return null; } }")
private external fun storageRead(key: String): String?

@JsFun("(k, v) => { try { globalThis.localStorage.setItem(k, v); } catch (e) {} }")
private external fun storageWrite(key: String, value: String)

/** The `localStorage` key of the prompt state (per origin). */
internal const val PERMISSION_STATE_KEY: String = "stapel.permissions.state"

/**
 * `localStorage` `stapel.permissions.state` of the page's origin: the browser's last answers matter here
 * more than anywhere (rule 3: where the Permissions API is silent, only the remembered final refusal tells
 * denied from can-ask). Where web storage is disabled it lasts for the page.
 */
public actual fun platformPermissionStore(context: PlatformContext, dispatchers: StapelDispatchers): PermissionPromptStore =
    object : PermissionPromptStore {
        private var latest: PermissionPromptState? = null

        override suspend fun load(): PermissionPromptState = latest ?: PermissionPromptState.decode(storageRead(PERMISSION_STATE_KEY))

        override suspend fun save(state: PermissionPromptState) {
            latest = state
            storageWrite(PERMISSION_STATE_KEY, state.encode())
        }
    }

/** No web API opens a site's permission settings (rule 2). */
internal actual fun platformSettingsOpener(context: PlatformContext): SettingsOpener = SettingsOpener { false }
