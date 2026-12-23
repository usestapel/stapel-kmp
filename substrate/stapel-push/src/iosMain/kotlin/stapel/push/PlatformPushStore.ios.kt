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
            sessionAccount = defaults.stringForKey(KEY_SESSION_ACCOUNT),
            installationOptedOut = defaults.boolForKey(KEY_INSTALLATION_OPTED_OUT),
            refusedTimeZone = decodeRefusedValue(defaults.stringForKey(KEY_REFUSED_TIME_ZONE)),
            refusedLocale = decodeRefusedValue(defaults.stringForKey(KEY_REFUSED_LOCALE)),
        )

        override suspend fun save(record: PushRecord) {
            defaults.setBool(record.enabled, KEY_ENABLED)
            defaults.setObject(record.optedOut.sorted(), KEY_OPTED_OUT)
            defaults.setObject(record.offered.sorted(), KEY_OFFERED)
            setOrRemove(defaults, KEY_FINGERPRINT, record.registeredFingerprint)
            setOrRemove(defaults, KEY_ACCOUNT, record.registeredAccount)
            setOrRemove(defaults, KEY_SESSION_ACCOUNT, record.sessionAccount)
            setOrRemove(defaults, KEY_REFUSED_TIME_ZONE, record.refusedTimeZone?.encode())
            setOrRemove(defaults, KEY_REFUSED_LOCALE, record.refusedLocale?.encode())
            if (record.installationOptedOut) defaults.setBool(true, KEY_INSTALLATION_OPTED_OUT) else defaults.removeObjectForKey(KEY_INSTALLATION_OPTED_OUT)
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
