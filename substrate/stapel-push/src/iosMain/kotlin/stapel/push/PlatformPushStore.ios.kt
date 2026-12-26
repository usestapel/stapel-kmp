package stapel.push

import platform.Foundation.NSUserDefaults
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.deviceOnlyStore

public actual fun platformPushStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushStore =
    DeviceOnlyPushStore(deviceOnlyStore(platform, dispatchers, PUSH_DIRECTORY), DefaultsPushStore(NSUserDefaults.standardUserDefaults), dispatchers.io)

public actual fun platformPushOfferStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushOfferStore =
    DeviceOnlyPushOfferStore(deviceOnlyStore(platform, dispatchers, PUSH_DIRECTORY), DefaultsPushStore(NSUserDefaults.standardUserDefaults), dispatchers.io)

/** What earlier builds kept in `NSUserDefaults`: read once, removed. */
internal class DefaultsPushStore(private val defaults: NSUserDefaults) : EarlierPushStore {
    override fun record(): PushRecord? {
        if (RECORD_KEYS.none { defaults.objectForKey(it) != null }) return null
        return PushRecord(
            enabled = defaults.boolForKey(KEY_ENABLED),
            optedOut = stringSet(KEY_OPTED_OUT),
            offered = stringSet(KEY_OFFERED),
            registeredFingerprint = defaults.stringForKey(KEY_FINGERPRINT),
            registeredAccount = defaults.stringForKey(KEY_ACCOUNT),
            sessionAccount = defaults.stringForKey(KEY_SESSION_ACCOUNT),
            installationOptedOut = defaults.boolForKey(KEY_INSTALLATION_OPTED_OUT),
            refusedTimeZone = decodeRefusedValue(defaults.stringForKey(KEY_REFUSED_TIME_ZONE)),
            refusedLocale = decodeRefusedValue(defaults.stringForKey(KEY_REFUSED_LOCALE)),
        )
    }

    override fun removeRecord() = RECORD_KEYS.forEach(defaults::removeObjectForKey)

    override fun offers(): String? = defaults.stringForKey(KEY_OFFERS)

    override fun removeOffers() = defaults.removeObjectForKey(KEY_OFFERS)

    private fun stringSet(key: String): Set<String> =
        defaults.stringArrayForKey(key)?.mapNotNull { it as? String }?.toSet().orEmpty()
}
