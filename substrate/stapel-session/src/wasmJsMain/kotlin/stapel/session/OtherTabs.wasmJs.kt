package stapel.session

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

@JsFun("(k) => { try { return globalThis.localStorage.getItem(k); } catch (e) { return null; } }")
private external fun tabsRead(key: String): String?

@JsFun("(k, v) => { globalThis.localStorage.setItem(k, v); }")
private external fun tabsWrite(key: String, value: String)

// `storage` is sent to every other tab of the origin; `pageshow` to a page that comes back from the back/forward cache.
@JsFun(
    """(key, cb) => {
        if (!globalThis.addEventListener) return () => {};
        const stored = (e) => { if (e.key === key) cb(); };
        const shown = (e) => { if (e.persisted) cb(); };
        globalThis.addEventListener('storage', stored);
        globalThis.addEventListener('pageshow', shown);
        return () => { globalThis.removeEventListener('storage', stored); globalThis.removeEventListener('pageshow', shown); };
    }""",
)
private external fun tabsListen(key: String, cb: () -> Unit): JsAny

@JsFun("(remove) => remove()")
private external fun tabsRemove(remove: JsAny)

/** `localStorage` of the page's origin and its `storage` event. */
public actual fun platformOtherTabs(namespace: String): OtherTabs? = object : OtherTabs {
    private val key = "$namespace.tabs"

    // Not a callbackFlow: that adds its listener a turn of the dispatcher after the collector began.
    override val changes: Flow<Unit> = flow {
        val heard = Channel<Unit>(Channel.CONFLATED)
        val listener = tabsListen(key) { heard.trySend(Unit) }
        try {
            for (word in heard) emit(word)
        } finally {
            tabsRemove(listener)
        }
    }

    override fun read(): String? = tabsRead(key)

    override fun write(text: String) = tabsWrite(key, text)
}
