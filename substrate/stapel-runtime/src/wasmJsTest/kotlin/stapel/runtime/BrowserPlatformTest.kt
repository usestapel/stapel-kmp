package stapel.runtime

import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent

// The browser lets a page shadow these read-only properties on the instance; the tests use that to play
// the part of the browser and fire the real events the actuals listen to.

@JsFun(
    "(name, value) => Object.defineProperty(navigator, name, { configurable: true, get: () => value })",
)
private external fun fakeNavigator(name: String, value: String)

@JsFun("(name, value) => Object.defineProperty(navigator, name, { configurable: true, get: () => value })")
private external fun fakeNavigatorFlag(name: String, value: Boolean)

@JsFun("(name) => { delete navigator[name]; }")
private external fun restoreNavigator(name: String)

@JsFun("(value) => Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => value })")
private external fun fakeVisibility(value: String)

@JsFun("() => { delete document.visibilityState; }")
private external fun restoreVisibility()

@JsFun("(target, type) => (target === 'document' ? document : window).dispatchEvent(new Event(type))")
private external fun fire(target: String, type: String)

@JsFun("() => Intl.DateTimeFormat().resolvedOptions().timeZone")
private external fun intlTimeZone(): String

@JsFun("(k) => localStorage.getItem(k)")
private external fun rawRead(key: String): String?

@JsFun("(k) => localStorage.removeItem(k)")
private external fun rawRemove(key: String)

@JsFun(
    """(method) => {
        const c = console; const original = c[method]; const seen = [];
        c[method] = (line) => seen.push(String(line));
        return { seen: seen, restore: () => { c[method] = original; } };
    }""",
)
private external fun captureConsole(method: String): JsAny

@JsFun("(cap) => { cap.restore(); return cap.seen.join('\\n'); }")
private external fun releaseConsole(capture: JsAny): String

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BrowserPlatformTest {
    private val platform = PlatformContext()

    @AfterTest
    fun restore() {
        restoreNavigator("language")
        restoreNavigator("onLine")
        restoreVisibility()
        rawRemove(LOCALE_STORAGE_KEY)
    }

    @Test
    fun localeFollowsNavigatorLanguageAndItsChangeEvent() {
        fakeNavigator("language", "de-DE")
        val provider = platformLocaleProvider(platform)
        assertEquals("de-DE", provider.locale.value.value)
        fakeNavigator("language", "fr-CA")
        fire("window", "languagechange")
        assertEquals("fr-CA", provider.locale.value.value, "languagechange re-reads navigator.language")
        provider.setAppLocale(stapel.result.text.LocaleTag("ja"))
        fakeNavigator("language", "it")
        fire("window", "languagechange")
        assertEquals("ja", provider.locale.value.value, "the in-app choice wins over a device change")
    }

    @Test
    fun timeZoneIsTheIntlZone() {
        assertEquals(intlTimeZone(), platformTimeZoneProvider(platform).timeZoneId.value)
    }

    @Test
    fun lifecycleFollowsDocumentVisibility() = runTest {
        fakeVisibility("visible")
        val lifecycle = platformAppLifecycle(platform, backgroundScope)
        assertEquals(AppPhase.Foreground, lifecycle.phase.value)
        fakeVisibility("hidden")
        fire("document", "visibilitychange")
        assertEquals(AppPhase.Background, lifecycle.phase.value)
        fakeVisibility("visible")
        fire("document", "visibilitychange")
        assertEquals(AppPhase.Foreground, lifecycle.phase.value)
    }

    /** Two windows side by side: the page never becomes hidden, it only loses and gets the focus. */
    @Test
    fun aFocusedWindowIsAReturnWithoutAChangeOfPhase() = runTest {
        fakeVisibility("visible")
        val lifecycle = platformAppLifecycle(platform, backgroundScope)
        var returns = 0
        backgroundScope.launch { lifecycle.returns.collect { returns++ } }
        runCurrent()
        fire("window", "focus")
        runCurrent()
        assertEquals(1, returns)
        assertEquals(AppPhase.Foreground, lifecycle.phase.value)
        fakeVisibility("hidden")
        fire("document", "visibilitychange")
        fakeVisibility("visible")
        fire("document", "visibilitychange")
        runCurrent()
        assertEquals(2, returns)
    }

    @Test
    fun aHiddenPageStartsInTheBackground() = runTest {
        fakeVisibility("hidden")
        assertEquals(AppPhase.Background, platformAppLifecycle(platform, backgroundScope).phase.value)
    }

    @Test
    fun connectivityFollowsOnlineAndOfflineEvents() = runTest {
        val c = platformConnectivity(platform, backgroundScope)
        assertEquals(NetworkStatus.Unknown, c.status.value, "navigator.onLine true is not proof of a network")
        fire("window", "offline")
        assertEquals(NetworkStatus.Offline, c.status.value)
        fire("window", "online")
        assertEquals(NetworkStatus.Unknown, c.status.value)
        c.reportReachable()
        assertEquals(NetworkStatus.Online(), c.status.value, "a request that reached a server proves it")
    }

    @Test
    fun anOfflineBrowserStartsOffline() = runTest {
        fakeNavigatorFlag("onLine", false)
        assertEquals(NetworkStatus.Offline, platformConnectivity(platform, backgroundScope).status.value)
    }

    @Test
    fun loggerWritesToTheConsoleMethodOfItsLevel() {
        val capture = captureConsole("warn")
        val logger = platformLogger(LogLevel.Info)
        logger.log(LogLevel.Warn, "net", "slow", null, emptyMap())
        logger.log(LogLevel.Debug, "net", "dropped", null, emptyMap())
        val seen = releaseConsole(capture)
        assertTrue(seen.contains("WARN net: slow"), seen)
        assertTrue(!seen.contains("dropped"))
        assertEquals("debug", consoleMethod(LogLevel.Verbose))
    }

    @Test
    fun localePreferenceIsKeptInLocalStorage() {
        val storage = platformLocalePreferenceStorage(platform)
        assertNull(storage.read())
        storage.write("pt-BR")
        assertEquals("pt-BR", rawRead(LOCALE_STORAGE_KEY))
        assertEquals("pt-BR", platformLocalePreferenceStorage(platform).read(), "a new page reads the stored choice")
        storage.write(null)
        assertNull(rawRead(LOCALE_STORAGE_KEY))
    }
}
