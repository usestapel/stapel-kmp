package stapel.pwa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.js.Promise

private val page: StapelPwa by lazy { if (hasPageScript()) BrowserPwa() else StapelPwa.None }

/** The page's [StapelPwa] over `globalThis.__stapelPwa` (the script `stapelPwa` generates); [StapelPwa.None] without it. */
public actual fun platformPwa(): StapelPwa = page

/** Reads the page script's state; one per page (its listener lives as long as the page). */
internal class BrowserPwa : StapelPwa {
    private val installs = MutableStateFlow(readInstall())
    private val updates = MutableStateFlow(readUpdate())
    override val install: StateFlow<PwaInstall> = installs.asStateFlow()
    override val update: StateFlow<PwaUpdate> = updates.asStateFlow()

    init {
        listen {
            installs.value = readInstall()
            updates.value = readUpdate()
        }
    }

    override suspend fun requestInstall(): InstallOutcome {
        val answer = attempt("unavailable") { pwaInstall().await<JsString>().toString() }
        installs.value = readInstall()
        return when (answer) {
            "accepted" -> InstallOutcome.Accepted
            "dismissed" -> InstallOutcome.Dismissed
            else -> InstallOutcome.Unavailable
        }
    }

    override fun applyUpdate(): Boolean = pwaApplyUpdate()

    override suspend fun checkForUpdate(): Boolean = attempt(false) { pwaCheckForUpdate().await<JsBoolean>().toBoolean() }

    override suspend fun subscribePush(applicationServerKey: String): PushSubscribeResult {
        val answer = attempt("failed|the browser threw") { pushSubscribe(applicationServerKey).await<JsString>().toString() }
        val kind = answer.substringBefore('|')
        val rest = answer.substringAfter('|', "")
        return when (kind) {
            "ok" -> subscriptionOf(rest)?.let { PushSubscribeResult.Subscribed(it) } ?: PushSubscribeResult.Failed("an unreadable subscription")
            "not_permitted" -> PushSubscribeResult.NotPermitted
            "unsupported" -> PushSubscribeResult.Unsupported
            else -> PushSubscribeResult.Failed(rest)
        }
    }

    override suspend fun currentPushSubscription(): WebPushSubscription? =
        attempt(null) { pushCurrent().await<JsString?>()?.toString() }?.let { subscriptionOf(it) }

    override suspend fun unsubscribePush(): Boolean = attempt(false) { pushUnsubscribe().await<JsBoolean>().toBoolean() }
}

private fun readInstall(): PwaInstall = when (pwaInstallState()) {
    "installed" -> PwaInstall.Installed
    "prompt" -> PwaInstall.Prompt
    "ios" -> PwaInstall.IosManual
    else -> PwaInstall.Unsupported
}

private fun readUpdate(): PwaUpdate = if (pwaUpdateState() == "waiting") PwaUpdate.Waiting else PwaUpdate.Current

/** A subscription from `PushSubscription.toJSON()`'s text. */
internal fun subscriptionOf(json: String): WebPushSubscription? {
    val endpoint = jsonField(json, "endpoint") ?: return null
    val p256dh = jsonField(json, "p256dh") ?: return null
    val auth = jsonField(json, "auth") ?: return null
    return WebPushSubscription(endpoint, p256dh, auth, json)
}

private suspend fun <T> attempt(fallback: T, block: suspend () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    fallback
}

@JsFun("() => !!globalThis.__stapelPwa")
private external fun hasPageScript(): Boolean

@JsFun("() => globalThis.__stapelPwa.state.install")
private external fun pwaInstallState(): String

@JsFun("() => globalThis.__stapelPwa.state.update")
private external fun pwaUpdateState(): String

@JsFun("(listener) => { globalThis.__stapelPwa.subscribe(() => listener()); }")
private external fun listen(listener: () -> Unit)

@JsFun("() => globalThis.__stapelPwa.install()")
private external fun pwaInstall(): Promise<JsString>

@JsFun("() => globalThis.__stapelPwa.applyUpdate()")
private external fun pwaApplyUpdate(): Boolean

@JsFun("() => globalThis.__stapelPwa.checkForUpdate()")
private external fun pwaCheckForUpdate(): Promise<JsBoolean>

@JsFun("(json, name) => { try { const o = JSON.parse(json); const v = name in o ? o[name] : (o.keys || {})[name]; return typeof v === 'string' ? v : null; } catch (e) { return null; } }")
private external fun jsonField(json: String, name: String): String?

/** `<kind>|<detail>`: `ok|<subscription json>`, `not_permitted|`, `unsupported|`, `failed|<message>`. */
@JsFun(
    """(key) => (async () => {
        const pwa = globalThis.__stapelPwa;
        const registration = pwa ? await pwa.ready : null;
        if (!registration || !registration.pushManager) return 'unsupported|';
        if (typeof Notification !== 'undefined' && Notification.permission !== 'granted') return 'not_permitted|';
        const existing = await registration.pushManager.getSubscription();
        if (existing) return 'ok|' + JSON.stringify(existing.toJSON());
        const padded = key.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - key.length % 4) % 4);
        let bytes;
        try { bytes = Uint8Array.from(atob(padded), (c) => c.charCodeAt(0)); } catch (e) { return 'failed|the application server key is not base64url'; }
        try {
            const created = await registration.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: bytes });
            return 'ok|' + JSON.stringify(created.toJSON());
        } catch (e) {
            if (e && e.name === 'NotAllowedError') return 'not_permitted|';
            return 'failed|' + ((e && e.name) || 'Error') + ': ' + ((e && e.message) || e);
        }
    })()""",
)
private external fun pushSubscribe(applicationServerKey: String): Promise<JsString>

@JsFun(
    """() => (async () => {
        const pwa = globalThis.__stapelPwa;
        const registration = pwa ? await pwa.ready : null;
        if (!registration || !registration.pushManager) return null;
        const existing = await registration.pushManager.getSubscription();
        return existing ? JSON.stringify(existing.toJSON()) : null;
    })()""",
)
private external fun pushCurrent(): Promise<JsString?>

@JsFun(
    """() => (async () => {
        const pwa = globalThis.__stapelPwa;
        const registration = pwa ? await pwa.ready : null;
        if (!registration || !registration.pushManager) return true;
        const existing = await registration.pushManager.getSubscription();
        return existing ? await existing.unsubscribe() : true;
    })()""",
)
private external fun pushUnsubscribe(): Promise<JsBoolean>
