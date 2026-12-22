package stapel.push

import android.content.Context
import kotlinx.coroutines.withContext
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.application

public actual fun platformPushStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushStore {
    val prefs = platform.application.getSharedPreferences("stapel.push", Context.MODE_PRIVATE)
    return object : PushStore {
        override suspend fun load(): PushRecord = withContext(dispatchers.io) {
            PushRecord(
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

        override suspend fun save(record: PushRecord) {
            withContext(dispatchers.io) {
                prefs.edit()
                    .putBoolean(KEY_ENABLED, record.enabled)
                    .putStringSet(KEY_OPTED_OUT, record.optedOut)
                    .putStringSet(KEY_OFFERED, record.offered)
                    .putString(KEY_FINGERPRINT, record.registeredFingerprint)
                    .putString(KEY_ACCOUNT, record.registeredAccount)
                    .putString(KEY_SESSION_ACCOUNT, record.sessionAccount)
                    .putString(KEY_REFUSED_TIME_ZONE, record.refusedTimeZone?.encode())
                    .putString(KEY_REFUSED_LOCALE, record.refusedLocale?.encode())
                    .apply { if (record.installationOptedOut) putBoolean(KEY_INSTALLATION_OPTED_OUT, true) else remove(KEY_INSTALLATION_OPTED_OUT) }
                    .commit()
            }
        }
    }
}

public actual fun platformPushOfferStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushOfferStore {
    val prefs = platform.application.getSharedPreferences("stapel.push", Context.MODE_PRIVATE)
    return object : PushOfferStore {
        override suspend fun load(): Map<String, Long> = withContext(dispatchers.io) { decodeOffers(prefs.getString(KEY_OFFERS, null)) }

        override suspend fun save(answers: Map<String, Long>) {
            withContext(dispatchers.io) { prefs.edit().putString(KEY_OFFERS, encodeOffers(answers)).commit() }
        }
    }
}
