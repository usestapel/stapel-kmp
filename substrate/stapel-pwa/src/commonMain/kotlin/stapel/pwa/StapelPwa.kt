package stapel.pwa

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How this page can be installed. */
public enum class PwaInstall {
    /** Running as the installed app (standalone display mode). */
    Installed,

    /** The browser offered its install dialog ([StapelPwa.requestInstall] shows it). */
    Prompt,

    /** iOS Safari: no install API; the app shows the Share → Add to Home Screen instructions. */
    IosManual,

    /** Not installable now: another browser, a dismissed prompt, or not a web app. */
    Unsupported,
}

/** The person's answer to the install dialog. */
public enum class InstallOutcome { Accepted, Dismissed, Unavailable }

/** Whether a newer build is ready. */
public enum class PwaUpdate {
    /** The page runs the newest build the browser knows. */
    Current,

    /** A newer build is installed and waits; [StapelPwa.applyUpdate] switches to it and reloads. */
    Waiting,
}

/**
 * A Web Push subscription: what a push server needs to reach this browser (RFC 8030 endpoint, RFC 8291
 * keys, base64url).
 *
 * @property endpoint the push service URL a server posts to.
 * @property p256dh the browser's public key for message encryption.
 * @property auth the shared authentication secret.
 * @property json the browser's own `PushSubscription.toJSON()`, for a server that takes it whole.
 */
public class WebPushSubscription(
    public val endpoint: String,
    public val p256dh: String,
    public val auth: String,
    public val json: String,
) {
    /** Debug form without the keys. */
    override fun toString(): String = "WebPushSubscription($endpoint)"
}

/** The outcome of [StapelPwa.subscribePush]. */
public sealed interface PushSubscribeResult {
    /**
     * Subscribed (or already was).
     *
     * @property subscription the current subscription.
     */
    public class Subscribed(public val subscription: WebPushSubscription) : PushSubscribeResult

    /** The notifications permission is not granted (ask through the permissions layer first). */
    public data object NotPermitted : PushSubscribeResult

    /** No service worker (a page built without `stapelPwa`, an insecure origin) or no Push API (iOS outside the home-screen app). */
    public data object Unsupported : PushSubscribeResult

    /**
     * The browser refused.
     *
     * @property message the browser's error.
     */
    public class Failed(public val message: String) : PushSubscribeResult
}

/**
 * The installable web app at run time. The page script `stapelPwa` generates registers the worker and
 * keeps the install prompt before the app starts; this reads it. Off the web, and on a page built without
 * `stapelPwa`, it is [None]'s answers.
 */
public interface StapelPwa {
    /** How the page can be installed; changes when the browser offers or the app is installed. */
    public val install: StateFlow<PwaInstall>

    /** Whether a newer build waits. */
    public val update: StateFlow<PwaUpdate>

    /** Shows the browser's install dialog (only while [install] is [PwaInstall.Prompt]; call it from a tap). */
    public suspend fun requestInstall(): InstallOutcome

    /** Switches to the waiting build and reloads the page; false when none waits. */
    public fun applyUpdate(): Boolean

    /** Asks the browser whether a newer build exists (it also does on navigations); false without a worker. */
    public suspend fun checkForUpdate(): Boolean

    /**
     * Subscribes this browser to Web Push with the server's VAPID public key ([applicationServerKey],
     * base64url), or returns the existing subscription. Never prompts by itself in a way the app did not
     * choose: ask for `PermissionKind.Notifications` through the permissions layer first.
     */
    public suspend fun subscribePush(applicationServerKey: String): PushSubscribeResult

    /** The current subscription, or null. */
    public suspend fun currentPushSubscription(): WebPushSubscription?

    /** Ends the subscription; true when none remains. */
    public suspend fun unsubscribePush(): Boolean

    /** Holder of [None]. */
    public companion object {
        /** Not a web app: nothing to install, update or subscribe. */
        public val None: StapelPwa = NoPwa
    }
}

private object NoPwa : StapelPwa {
    private val unsupported = MutableStateFlow(PwaInstall.Unsupported).asStateFlow()
    private val current = MutableStateFlow(PwaUpdate.Current).asStateFlow()
    override val install: StateFlow<PwaInstall> get() = unsupported
    override val update: StateFlow<PwaUpdate> get() = current

    override suspend fun requestInstall(): InstallOutcome = InstallOutcome.Unavailable

    override fun applyUpdate(): Boolean = false

    override suspend fun checkForUpdate(): Boolean = false

    override suspend fun subscribePush(applicationServerKey: String): PushSubscribeResult = PushSubscribeResult.Unsupported

    override suspend fun currentPushSubscription(): WebPushSubscription? = null

    override suspend fun unsubscribePush(): Boolean = true
}

/** This platform's [StapelPwa]: the page's in a browser, [StapelPwa.None] elsewhere. */
public expect fun platformPwa(): StapelPwa
