package stapel.navigation.compose

/** The page's `window.history` and address. */
internal actual fun browserHistory(config: WebHistory): BrowserHistory? = PageHistory(config)

private class PageHistory(private val config: WebHistory) : BrowserHistory {
    private val base = config.basePath.trimEnd('/')

    override val index: Int? get() = currentIndex().takeIf { it >= 0 }

    override fun path(): String = when (config.mode) {
        WebHistory.Mode.Hash -> locationHash().removePrefix("#")
        WebHistory.Mode.Path -> {
            val path = locationPath()
            val inApp = when {
                base.isEmpty() -> path
                path == base -> "/"
                path.startsWith("$base/") -> path.substring(base.length)
                else -> ""
            }
            if (inApp.isEmpty()) "" else inApp + locationSearch()
        }
    }

    private fun url(path: String): String = when (config.mode) {
        WebHistory.Mode.Hash -> locationPath() + locationSearch() + "#" + path
        WebHistory.Mode.Path -> base + path
    }

    override fun push(index: Int, path: String) = pushState(index, url(path))

    override fun replace(index: Int, path: String) = replaceState(index, url(path))

    override fun go(delta: Int) {
        if (delta != 0) historyGo(delta)
    }

    override fun listen(onPop: (Int?) -> Unit): () -> Unit {
        val handler = addPopListener { onPop(it.takeIf { i -> i >= 0 }) }
        return { removePopListener(handler) }
    }
}

@JsFun("() => { const s = window.history.state; return s && typeof s.stapelIndex === 'number' ? s.stapelIndex : -1; }")
private external fun currentIndex(): Int

@JsFun("() => window.location.hash")
private external fun locationHash(): String

@JsFun("() => window.location.pathname")
private external fun locationPath(): String

@JsFun("() => window.location.search")
private external fun locationSearch(): String

@JsFun("(i, url) => window.history.pushState({ stapelIndex: i }, '', url)")
private external fun pushState(index: Int, url: String)

@JsFun("(i, url) => window.history.replaceState({ stapelIndex: i }, '', url)")
private external fun replaceState(index: Int, url: String)

@JsFun("(delta) => window.history.go(delta)")
private external fun historyGo(delta: Int)

@JsFun(
    """(cb) => { const h = (e) => cb(e.state && typeof e.state.stapelIndex === 'number' ? e.state.stapelIndex : -1);
        window.addEventListener('popstate', h); return h; }""",
)
private external fun addPopListener(onPop: (Int) -> Unit): JsAny

@JsFun("(h) => window.removeEventListener('popstate', h)")
private external fun removePopListener(handler: JsAny)
