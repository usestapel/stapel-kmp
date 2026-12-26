package stapel.push

import android.content.Context
import android.content.SharedPreferences
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.application
import stapel.runtime.deviceOnlyStore

public actual fun platformPushStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushStore =
    DeviceOnlyPushStore(deviceOnlyStore(platform, dispatchers, PUSH_DIRECTORY), PreferencesPushStore(platform.application), dispatchers.io)

public actual fun platformPushOfferStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushOfferStore =
    DeviceOnlyPushOfferStore(deviceOnlyStore(platform, dispatchers, PUSH_DIRECTORY), PreferencesPushStore(platform.application), dispatchers.io)

/** What earlier builds kept in `SharedPreferences` `stapel.push`: read once, removed. */
internal class PreferencesPushStore(context: Context) : EarlierPushStore {
    private val prefs: SharedPreferences = context.getSharedPreferences("stapel.push", Context.MODE_PRIVATE)

    override fun record(): PushRecord? {
        if (RECORD_KEYS.none(prefs::contains)) return null
        return PushRecord(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            optedOut = prefs.getStringSet(KEY_OPTED_OUT, null).orEmpty().toSet(),
            offered = prefs.getStringSet(KEY_OFFERED, null).orEmpty().toSet(),
            registeredFingerprint = prefs.getString(KEY_FINGERPRINT, null),
            registeredAccount = prefs.getString(KEY_ACCOUNT, null),
            sessionAccount = prefs.getString(KEY_SESSION_ACCOUNT, null),
            installationOptedOut = prefs.getBoolean(KEY_INSTALLATION_OPTED_OUT, false),
            refusedTimeZone = decodeRefusedValue(prefs.getString(KEY_REFUSED_TIME_ZONE, null)),
            refusedLocale = decodeRefusedValue(prefs.getString(KEY_REFUSED_LOCALE, null)),
        )
    }

    override fun removeRecord() {
        prefs.edit().apply { RECORD_KEYS.forEach(::remove) }.commit()
    }

    override fun offers(): String? = prefs.getString(KEY_OFFERS, null)

    override fun removeOffers() {
        prefs.edit().remove(KEY_OFFERS).commit()
    }
}
