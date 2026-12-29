package stapel.session

import stapel.runtime.DeviceOnlyStore
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

// A page that may not read its storage never wrote a mark there either.
@JsFun("(k) => { try { return globalThis.localStorage.getItem(k); } catch (e) { return null; } }")
private external fun markRead(key: String): String?

@JsFun("(k, v) => { globalThis.localStorage.setItem(k, v); }")
private external fun markWrite(key: String, value: String)

@JsFun("(k) => { globalThis.localStorage.removeItem(k); }")
private external fun markRemove(key: String)

/** `localStorage` of the page's origin, which every tab of it shares. */
public actual fun platformSignOutMarks(platform: PlatformContext, dispatchers: StapelDispatchers, namespace: String): DeviceOnlyStore =
    object : DeviceOnlyStore {
        override suspend fun read(key: String): String? = markRead("$namespace.$key")

        override suspend fun write(key: String, value: String?) =
            if (value == null) markRemove("$namespace.$key") else markWrite("$namespace.$key", value)
    }
