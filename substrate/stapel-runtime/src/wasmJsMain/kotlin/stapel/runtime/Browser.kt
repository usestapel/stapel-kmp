package stapel.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

// The few browser globals the runtime reads, each behind one `@JsFun` so the Kotlin side never touches
// `window` directly. Every read tolerates a missing API (a worker, a locked-down embed) by answering null.

@JsFun("() => (typeof navigator !== 'undefined' && navigator.language) || null")
internal external fun browserLanguage(): String?

@JsFun(
    "() => { try { return Intl.DateTimeFormat().resolvedOptions().timeZone || null; } catch (e) { return null; } }",
)
internal external fun browserTimeZone(): String?

@JsFun("() => typeof document === 'undefined' || document.visibilityState !== 'hidden'")
internal external fun documentVisible(): Boolean

@JsFun("() => typeof navigator === 'undefined' || navigator.onLine !== false")
internal external fun navigatorOnLine(): Boolean

@JsFun(
    """(target, type, cb) => {
        const t = target === 'document' ? (typeof document === 'undefined' ? null : document) : globalThis;
        if (!t || !t.addEventListener) return () => {};
        const h = () => cb();
        t.addEventListener(type, h);
        return () => t.removeEventListener(type, h);
    }""",
)
private external fun addListener(target: String, type: String, cb: () -> Unit): JsAny

@JsFun("(remove) => remove()")
private external fun callRemover(remove: JsAny)

@JsFun("(level, line) => { const c = globalThis.console; (c[level] || c.log).call(c, line); }")
internal external fun consoleWrite(level: String, line: String)

// `localStorage` throws where storage is disabled (sandboxed frames, some private modes): a failed
// read is "nothing stored", a failed write is dropped.

@JsFun("(k) => { try { return globalThis.localStorage.getItem(k); } catch (e) { return null; } }")
internal external fun storageRead(key: String): String?

@JsFun("(k, v) => { try { globalThis.localStorage.setItem(k, v); return true; } catch (e) { return false; } }")
internal external fun storageWrite(key: String, value: String): Boolean

@JsFun("(k) => { try { globalThis.localStorage.removeItem(k); } catch (e) {} }")
internal external fun storageRemove(key: String)

/** Listens to [type] on `window` ([target] `"window"`) or `document`; returns the remover. */
internal fun listen(target: String, type: String, onEvent: () -> Unit): () -> Unit {
    val remover = addListener(target, type, onEvent)
    return { callRemover(remover) }
}

/** Removes the listeners when this scope's job completes (a scope without a job keeps them for the page's life). */
internal fun CoroutineScope.removeOnCompletion(vararg removers: () -> Unit) {
    coroutineContext[Job]?.invokeOnCompletion { removers.forEach { it() } }
}
