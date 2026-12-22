package stapel.push

import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

/**
 * `localStorage` under the `stapel.push.*` keys (per origin). Where web storage is disabled the record
 * lasts for the page only: a failed write keeps it in memory.
 */
public actual fun platformPushStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushStore = object : PushStore {
    private var unsaved: PushRecord? = null

    override suspend fun load(): PushRecord = unsaved ?: PushRecord(
        enabled = read(KEY_ENABLED) == "true",
        optedOut = set(read(KEY_OPTED_OUT)),
        offered = set(read(KEY_OFFERED)),
        registeredFingerprint = read(KEY_FINGERPRINT),
        registeredAccount = read(KEY_ACCOUNT),
    )

    override suspend fun save(record: PushRecord) {
        val written = write(KEY_ENABLED, record.enabled.toString()) &&
            write(KEY_OPTED_OUT, record.optedOut.sorted().joinToString(SEPARATOR)) &&
            write(KEY_OFFERED, record.offered.sorted().joinToString(SEPARATOR)) &&
            write(KEY_FINGERPRINT, record.registeredFingerprint) &&
            write(KEY_ACCOUNT, record.registeredAccount)
        unsaved = if (written) null else record
    }
}

private const val SEPARATOR = "\n"

private fun set(text: String?): Set<String> = text?.split(SEPARATOR)?.filter { it.isNotEmpty() }?.toSet().orEmpty()

private fun write(key: String, value: String?): Boolean = if (value == null) storageRemove(key) else storageWrite(key, value)

private fun read(key: String): String? = storageRead(key)

@JsFun("(key) => { try { return globalThis.localStorage ? globalThis.localStorage.getItem(key) : null; } catch (e) { return null; } }")
private external fun storageRead(key: String): String?

@JsFun("(key, value) => { try { globalThis.localStorage.setItem(key, value); return true; } catch (e) { return false; } }")
private external fun storageWrite(key: String, value: String): Boolean

@JsFun("(key) => { try { globalThis.localStorage.removeItem(key); return true; } catch (e) { return false; } }")
private external fun storageRemove(key: String): Boolean

/** `localStorage` `stapel.push.offers`; where web storage is disabled the answers last for the page. */
public actual fun platformPushOfferStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushOfferStore = object : PushOfferStore {
    private var unsaved: Map<String, Long>? = null

    override suspend fun load(): Map<String, Long> = unsaved ?: decodeOffers(read(KEY_OFFERS))

    override suspend fun save(answers: Map<String, Long>) {
        unsaved = if (write(KEY_OFFERS, encodeOffers(answers))) null else answers
    }
}

internal actual val runsInBrowser: Boolean = true
