package stapel.analytics

import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

@JsFun("(k) => { try { return globalThis.localStorage.getItem(k); } catch (e) { return null; } }")
private external fun storageRead(key: String): String?

@JsFun("(k, v) => { try { globalThis.localStorage.setItem(k, v); return true; } catch (e) { return false; } }")
private external fun storageWrite(key: String, value: String): Boolean

@JsFun("(k) => { try { globalThis.localStorage.removeItem(k); } catch (e) {} }")
private external fun storageRemove(key: String)

/**
 * The browser: `localStorage` of the page's origin, one entry `<namespace>.<key>` per key. Where web storage
 * is disabled, or full, the values live in memory for the page (the hub then forgets its queue on reload,
 * as it would after any lost write).
 */
public actual fun platformAnalyticsStorage(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    namespace: String,
): AnalyticsStorage = WebAnalyticsStorage(namespace)

internal class WebAnalyticsStorage(private val namespace: String) : AnalyticsStorage {
    private val memory = InMemoryAnalyticsStorage()
    private val unsaved = mutableSetOf<String>()

    override suspend fun read(key: String): String? =
        if (key in unsaved) memory.read(key) else storageRead(entry(key))

    override suspend fun write(key: String, value: String?) {
        if (value == null) {
            storageRemove(entry(key))
            unsaved -= key
        } else if (storageWrite(entry(key), value)) {
            unsaved -= key
        } else {
            unsaved += key
        }
        memory.write(key, value)
    }

    private fun entry(key: String): String {
        require(KEY.matches(key)) { "analytics storage key '$key' must be lower-case letters" }
        return "$namespace.$key"
    }

    private companion object {
        val KEY = Regex("[a-z]+")
    }
}
