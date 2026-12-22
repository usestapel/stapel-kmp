package stapel.push

import platform.Foundation.NSUserDefaults
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

public actual fun platformPushStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushStore {
    val defaults = NSUserDefaults.standardUserDefaults
    return object : PushStore {
        override suspend fun load(): PushRecord = PushRecord(
            enabled = defaults.boolForKey(KEY_ENABLED),
            optedOut = defaults.stringSet(KEY_OPTED_OUT),
            offered = defaults.stringSet(KEY_OFFERED),
            registeredFingerprint = defaults.stringForKey(KEY_FINGERPRINT),
            registeredAccount = defaults.stringForKey(KEY_ACCOUNT),
        )

        override suspend fun save(record: PushRecord) {
            defaults.setBool(record.enabled, KEY_ENABLED)
            defaults.setObject(record.optedOut.sorted(), KEY_OPTED_OUT)
            defaults.setObject(record.offered.sorted(), KEY_OFFERED)
            setOrRemove(defaults, KEY_FINGERPRINT, record.registeredFingerprint)
            setOrRemove(defaults, KEY_ACCOUNT, record.registeredAccount)
        }
    }
}

private fun setOrRemove(defaults: NSUserDefaults, key: String, value: String?) {
    if (value == null) defaults.removeObjectForKey(key) else defaults.setObject(value, key)
}

private fun NSUserDefaults.stringSet(key: String): Set<String> =
    stringArrayForKey(key)?.mapNotNull { it as? String }?.toSet().orEmpty()

public actual fun platformPushOfferStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushOfferStore = object : PushOfferStore {
    override suspend fun load(): Map<String, Long> = decodeOffers(NSUserDefaults.standardUserDefaults.stringForKey(KEY_OFFERS))

    override suspend fun save(answers: Map<String, Long>) {
        NSUserDefaults.standardUserDefaults.setObject(encodeOffers(answers), KEY_OFFERS)
    }
}

internal actual val runsInBrowser: Boolean = false
