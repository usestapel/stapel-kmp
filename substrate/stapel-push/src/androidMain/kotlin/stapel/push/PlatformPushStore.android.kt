package stapel.push

import android.content.Context
import android.content.SharedPreferences
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.application
import stapel.runtime.sdkDeviceOnlyStore

@OptIn(InternalStapelApi::class)
public actual fun platformPushStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushStore =
    DeviceOnlyPushStore(sdkDeviceOnlyStore(platform, dispatchers, PUSH_DIRECTORY), PreferencesPushStore(platform.application), dispatchers.io)

@OptIn(InternalStapelApi::class)
public actual fun platformPushOfferStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushOfferStore =
    DeviceOnlyPushOfferStore(sdkDeviceOnlyStore(platform, dispatchers, PUSH_DIRECTORY), PreferencesPushStore(platform.application), dispatchers.io)

/** `SharedPreferences` `stapel.push`: what earlier builds kept there (read once, removed), and the boolean that travels. */
internal class PreferencesPushStore(context: Context) : PushPreferences {
    private val prefs: SharedPreferences = context.getSharedPreferences("stapel.push", Context.MODE_PRIVATE)

    override var turnedOff: Boolean
        get() = prefs.getBoolean(KEY_TURNED_OFF, false)
        set(value) {
            prefs.edit().apply { if (value) putBoolean(KEY_TURNED_OFF, true) else remove(KEY_TURNED_OFF) }.commit()
        }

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
