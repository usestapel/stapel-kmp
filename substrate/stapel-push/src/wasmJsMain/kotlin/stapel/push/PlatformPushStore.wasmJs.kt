package stapel.push

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

/**
 * `localStorage` (per origin), the whole record as one JSON value under `stapel.push.record`: a write
 * either replaces it or leaves the previous one, never half of each. Every tab of the origin shares it:
 * [PushStore.changes] emits on the browser's `storage` event for this key (another tab wrote or cleared
 * it). Where web storage is disabled or full the record lasts for the page only: a failed write keeps it
 * in memory.
 */
public actual fun platformPushStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushStore = BrowserPushStore()

internal class BrowserPushStore : PushStore {
    private var unsaved: PushRecord? = null

    override suspend fun load(): PushRecord = unsaved ?: decodeRecord(storageRead(KEY_RECORD))

    override suspend fun save(record: PushRecord) {
        unsaved = if (storageWrite(KEY_RECORD, encodeRecord(record))) null else record
    }

    override val changes: Flow<Unit> = callbackFlow {
        val stop = onStorageChange(KEY_RECORD) { trySend(Unit) }
        awaitClose { stop?.let(::stopListening) }
    }.conflate()
}

/** Calls [listener] on each `storage` event for [key] (null key: the storage was cleared); returns the remover. */
@JsFun(
    """(key, listener) => {
        if (typeof addEventListener !== 'function') return null;
        const on = (e) => { if (e.key === key || e.key === null) listener(); };
        addEventListener('storage', on);
        return () => removeEventListener('storage', on);
    }""",
)
private external fun onStorageChange(key: String, listener: () -> Unit): JsAny?

@JsFun("(stop) => { try { stop(); } catch (e) { /* already gone */ } }")
private external fun stopListening(stop: JsAny)

internal const val KEY_RECORD = "stapel.push.record"

internal fun encodeRecord(record: PushRecord): String = buildString {
    append("{\"enabled\":").append(record.enabled)
    append(",\"optedOut\":").append(record.optedOut.sorted().joinToString(",", "[", "]") { jsonString(it) })
    append(",\"offered\":").append(record.offered.sorted().joinToString(",", "[", "]") { jsonString(it) })
    append(",\"fingerprint\":").append(record.registeredFingerprint?.let(::jsonString) ?: "null")
    append(",\"account\":").append(record.registeredAccount?.let(::jsonString) ?: "null")
    append(",\"installationOptedOut\":").append(record.installationOptedOut)
    append(",\"refusedTimeZone\":").append(record.refusedTimeZone?.encode()?.let(::jsonString) ?: "null")
    append(",\"refusedLocale\":").append(record.refusedLocale?.encode()?.let(::jsonString) ?: "null")
    append('}')
}

/** The stored record; a missing or unreadable value is the default record. */
internal fun decodeRecord(text: String?): PushRecord {
    if (text == null || !jsonValid(text)) return PushRecord()
    return PushRecord(
        enabled = jsonBoolean(text, "enabled"),
        optedOut = jsonStrings(text, "optedOut").split(SEPARATOR).filter { it.isNotEmpty() }.toSet(),
        offered = jsonStrings(text, "offered").split(SEPARATOR).filter { it.isNotEmpty() }.toSet(),
        registeredFingerprint = jsonString(text, "fingerprint"),
        registeredAccount = jsonString(text, "account"),
        installationOptedOut = jsonBoolean(text, "installationOptedOut"),
        refusedTimeZone = decodeRefusedValue(jsonString(text, "refusedTimeZone")),
        refusedLocale = decodeRefusedValue(jsonString(text, "refusedLocale")),
    )
}

private const val SEPARATOR = "\u0000"

private fun jsonString(value: String): String = buildString {
    append('"')
    for (c in value) {
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> append(c)
        }
    }
    append('"')
}

@JsFun("(text) => { try { const v = JSON.parse(text); return typeof v === 'object' && v !== null && !Array.isArray(v); } catch (e) { return false; } }")
private external fun jsonValid(text: String): Boolean

@JsFun("(text, key) => JSON.parse(text)[key] === true")
private external fun jsonBoolean(text: String, key: String): Boolean

@JsFun("(text, key) => { const v = JSON.parse(text)[key]; return typeof v === 'string' ? v : null; }")
private external fun jsonString(text: String, key: String): String?

@JsFun("(text, key) => { const v = JSON.parse(text)[key]; return Array.isArray(v) ? v.filter((s) => typeof s === 'string').join('\\u0000') : ''; }")
private external fun jsonStrings(text: String, key: String): String

@JsFun("(key) => { try { return globalThis.localStorage ? globalThis.localStorage.getItem(key) : null; } catch (e) { return null; } }")
private external fun storageRead(key: String): String?

@JsFun("(key, value) => { try { globalThis.localStorage.setItem(key, value); return true; } catch (e) { return false; } }")
private external fun storageWrite(key: String, value: String): Boolean

/** `localStorage` `stapel.push.offers`; where web storage is disabled the answers last for the page. */
public actual fun platformPushOfferStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushOfferStore = object : PushOfferStore {
    private var unsaved: Map<String, Long>? = null

    override suspend fun load(): Map<String, Long> = unsaved ?: decodeOffers(storageRead(KEY_OFFERS))

    override suspend fun save(answers: Map<String, Long>) {
        unsaved = if (storageWrite(KEY_OFFERS, encodeOffers(answers))) null else answers
    }
}
