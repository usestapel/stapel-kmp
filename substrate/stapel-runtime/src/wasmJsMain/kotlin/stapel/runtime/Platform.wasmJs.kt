package stapel.runtime

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import stapel.result.text.LocaleTag

/** The browser platform handle (carries nothing). */
public fun PlatformContext(): PlatformContext = WebPlatformContext

private object WebPlatformContext : PlatformContext

/** The browser has one thread for Kotlin code: I/O is asynchronous and shares the default dispatcher. */
internal actual fun platformIoDispatcher(): CoroutineDispatcher = Dispatchers.Default

/** The language for an absent or unparseable `navigator.language`. */
internal const val FALLBACK_LANGUAGE: String = "en"

/** The time zone for a browser whose `Intl` reports none. */
internal const val FALLBACK_TIME_ZONE: String = "UTC"

/** `navigator.language`, re-read on the window's `languagechange` event. */
public actual fun platformLocaleProvider(platform: PlatformContext): LocaleProvider {
    val provider = DeviceLocaleProvider(LocaleTag(browserLanguage() ?: FALLBACK_LANGUAGE))
    listen("window", "languagechange") { provider.deviceLocaleChanged(LocaleTag(browserLanguage() ?: FALLBACK_LANGUAGE)) }
    return provider
}

/**
 * `Intl.DateTimeFormat().resolvedOptions().timeZone`. Browsers fire no time-zone event; the zone is re-read
 * whenever the page becomes visible again (a laptop that travelled while the tab was in the background).
 */
public actual fun platformTimeZoneProvider(platform: PlatformContext): TimeZoneProvider {
    val provider = DeviceTimeZoneProvider(browserTimeZone() ?: FALLBACK_TIME_ZONE)
    listen("document", "visibilitychange") {
        if (documentVisible()) provider.changed(browserTimeZone() ?: FALLBACK_TIME_ZONE)
    }
    return provider
}

/**
 * `document.visibilityState`: a hidden page (another tab, a minimised window) is [AppPhase.Background]. The
 * window's `focus` is a return too ([AppLifecycle.returns]).
 */
public actual fun platformAppLifecycle(platform: PlatformContext, scope: CoroutineScope): AppLifecycle {
    fun phase() = if (documentVisible()) AppPhase.Foreground else AppPhase.Background
    val lifecycle = MutableAppLifecycle(phase())
    scope.removeOnCompletion(
        listen("document", "visibilitychange") { lifecycle.changed(phase()) },
        listen("window", "focus") { lifecycle.returned() },
    )
    return lifecycle
}

/**
 * The browser's `online` / `offline` events. `navigator.onLine == false` is reliable and marks
 * [NetworkStatus.Offline]; `true` only means "a network interface is up", so it is [NetworkStatus.Unknown]
 * until a request reaches a server ([Connectivity.reportReachable]). Without an authoritative observer,
 * reports drive the state as on desktop.
 */
public actual fun platformConnectivity(platform: PlatformContext, scope: CoroutineScope): Connectivity {
    val state = ConnectivityState(scope, osObserved = false)
    if (!navigatorOnLine()) state.osChanged(NetworkStatus.Offline)
    scope.removeOnCompletion(
        listen("window", "offline") { state.osChanged(NetworkStatus.Offline) },
        listen("window", "online") { state.osChanged(NetworkStatus.Unknown) },
    )
    return state
}

/** Writes `LEVEL tag: message` lines to the browser console (`console.error` / `warn` / `info` / `debug`). */
public actual fun platformLogger(minLevel: LogLevel): StapelLogger = object : StapelLogger {
    override fun isEnabled(level: LogLevel, tag: String): Boolean = level >= minLevel

    override fun log(level: LogLevel, tag: String, message: String, error: Throwable?, fields: Map<String, String>) {
        if (level < minLevel) return
        consoleWrite(consoleMethod(level), "${level.name.uppercase()} $tag: ${formatRecord(message, error, fields)}")
    }
}

internal fun consoleMethod(level: LogLevel): String = when (level) {
    LogLevel.Error -> "error"
    LogLevel.Warn -> "warn"
    LogLevel.Info -> "info"
    else -> "debug"
}
