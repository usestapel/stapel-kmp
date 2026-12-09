package stapel.navigation.compose

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.await
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import stapel.navigation.NavAuthState
import stapel.navigation.StapelNavigator
import stapel.navigation.resolveNav
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@JsFun("() => window.history.length")
private external fun historyLength(): Int

@JsFun("() => window.location.hash")
private external fun hash(): String

@JsFun("() => window.location.pathname + window.location.search + window.location.hash")
private external fun address(): String

@JsFun("(url) => window.history.replaceState(null, '', url)")
private external fun replaceAddress(url: String)

/** Runs [move] ('back', 'forward') on the real history and resolves after the `popstate` it causes. */
@JsFun(
    """(move) => new Promise((ok) => { window.addEventListener('popstate', () => setTimeout(ok, 0), { once: true });
        if (move === 'back') window.history.back(); else if (move === 'forward') window.history.forward(); })""",
)
private external fun moveAndWait(move: String): Promise<JsAny?>

/** Resolves after the next `popstate` (one the app's own `history.go` causes). */
@JsFun("() => new Promise((ok) => window.addEventListener('popstate', () => setTimeout(ok, 0), { once: true }))")
private external fun nextPop(): Promise<JsAny?>

/**
 * [HistorySync] over the page's real `window.history` and address (Karma's test page; never moved before
 * the page's own first entry, which would unload the runner: "back at the root leaves" is held by the
 * common test and by the showcase's `webSmoke`).
 */
class BrowserHistoryTest {
    private val nav = resolveNav(listOf(historyContribution.manifest))
    private lateinit var original: String
    private var stop: () -> Unit = {}
    private var sync: HistorySync? = null

    @BeforeTest
    fun remember() {
        original = address()
    }

    @AfterTest
    fun restore() {
        stop()
        replaceAddress(original)
    }

    private fun start(config: WebHistory = WebHistory()): StapelNavigator {
        val navigator = StapelNavigator(nav, historyPolicy, { MutableStateFlow(NavAuthState.Member) }, CoroutineScope(Dispatchers.Unconfined))
        val history = checkNotNull(browserHistory(config))
        val sync = HistorySync(history, navigator) { navigator.back() }
        this.sync = sync
        stop = history.listen(sync::onPop)
        sync.start()
        return navigator
    }

    @Test
    fun pushesBackAndForwardGoThroughTheRealHistory() = runTest {
        replaceAddress(original.substringBefore('#'))
        val navigator = start()
        val base = historyLength()
        assertEquals("#/app/home", hash())
        navigator.navigate(HItem("7"))
        followed(navigator)
        assertEquals("#/app/home/i/7", hash())
        assertEquals(base + 1, historyLength(), "a push is a browser entry")

        moveAndWait("back").await<JsAny?>()
        assertEquals(HHome, navigator.state.value.top?.route, "browser back is the app's back")
        assertEquals("#/app/home", hash())

        moveAndWait("forward").await<JsAny?>()
        assertEquals(HItem("7"), navigator.state.value.top?.route, "forward reopens the screen")
        assertEquals("#/app/home/i/7", hash())
        assertEquals(base + 1, historyLength(), "forward adds no entry")

        val pop = nextPop()
        navigator.back()
        followed(navigator)
        pop.await<JsAny?>()
        assertEquals("#/app/home", hash(), "an in-app back moves the browser back")
        assertEquals(base + 1, historyLength())
    }

    @Test
    fun aColdStartOnADeepHashOpensTheStack() = runTest {
        replaceAddress(original.substringBefore('#') + "#/app/home/i/42")
        val navigator = start()
        assertEquals(listOf(HHome, HItem("42")), navigator.state.value.visible.map { it.route })
        assertEquals("#/app/home/i/42", hash())
        assertEquals(1, browserHistory(WebHistory())?.index, "one entry per screen of the stack: the item is the second")
        moveAndWait("back").await<JsAny?>()
        assertEquals(HHome, navigator.state.value.top?.route, "back leads up the opened stack")
    }

    @Test
    fun pathModeWritesThePathUnderTheBase() = runTest {
        val navigator = start(WebHistory(WebHistory.Mode.Path, basePath = "/stapel-app"))
        assertEquals("/stapel-app/app/home", address())
        navigator.navigate(HItem("3"))
        followed(navigator)
        assertEquals("/stapel-app/app/home/i/3", address())
        moveAndWait("back").await<JsAny?>()
        assertEquals("/stapel-app/app/home", address())
        assertEquals(HHome, navigator.state.value.top?.route)
    }

    /** What the host's collector does on every navigator change; driven by hand here. */
    private fun followed(navigator: StapelNavigator) {
        sync?.onState(navigator.state.value)
    }
}
