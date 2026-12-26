package stapel.session

import stapel.runtime.IdGenerator
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

@JsFun("(k) => { try { return globalThis.localStorage.getItem(k); } catch (e) { return null; } }")
private external fun storageRead(key: String): String?

@JsFun("(k, v) => { try { globalThis.localStorage.setItem(k, v); } catch (e) {} }")
private external fun storageWrite(key: String, value: String)

/**
 * The browser: `localStorage` `<namespace>.device` of the page's origin. It is not a secret (the backend
 * keys cooldowns on it); clearing the site's data is the browser's "reinstall" and yields a new id. Where web
 * storage is disabled the id lasts for the page.
 */
public actual fun platformInstallationIdentity(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    ids: IdGenerator,
    namespace: String,
): InstallationIdentity = StoredInstallationIdentity(
    ids = ids,
    load = { storageRead("$namespace.device") },
    save = { storageWrite("$namespace.device", it) },
)

internal actual suspend fun moveEarlierInstallationIds(platform: PlatformContext, dispatchers: StapelDispatchers): Unit = Unit
