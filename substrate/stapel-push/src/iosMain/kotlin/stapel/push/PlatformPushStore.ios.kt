package stapel.push

import platform.Foundation.NSUserDefaults
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.sdkDeviceOnlyStore

@OptIn(InternalStapelApi::class)
public actual fun platformPushStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushStore =
    DeviceOnlyPushStore(sdkDeviceOnlyStore(platform, dispatchers, PUSH_DIRECTORY), DefaultsPushStore(NSUserDefaults.standardUserDefaults), dispatchers.io)

@OptIn(InternalStapelApi::class)
public actual fun platformPushOfferStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushOfferStore =
    DeviceOnlyPushOfferStore(sdkDeviceOnlyStore(platform, dispatchers, PUSH_DIRECTORY), DefaultsPushStore(NSUserDefaults.standardUserDefaults), dispatchers.io)

/** `NSUserDefaults`: what earlier builds kept there (read once, removed), and the boolean that travels. */
internal class DefaultsPushStore(private val defaults: NSUserDefaults) : PushPreferences {
    override var turnedOff: Boolean
        get() = defaults.boolForKey(KEY_TURNED_OFF)
        set(value) = if (value) defaults.setBool(true, KEY_TURNED_OFF) else defaults.removeObjectForKey(KEY_TURNED_OFF)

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
