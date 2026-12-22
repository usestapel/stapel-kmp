package stapel.push

import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import kotlin.time.Instant

/**
 * The platform's [PushStore]: Android `SharedPreferences` (`stapel.push`), iOS `NSUserDefaults`
 * (removed with the app), desktop memory (push is unsupported there). Never a secret: the record
 * holds a fingerprint, not a token.
 */
public expect fun platformPushStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushStore

internal const val KEY_ENABLED = "stapel.push.enabled"
internal const val KEY_OPTED_OUT = "stapel.push.opted_out_accounts"
internal const val KEY_OFFERED = "stapel.push.offered_accounts"
internal const val KEY_FINGERPRINT = "stapel.push.registered_fingerprint"
internal const val KEY_ACCOUNT = "stapel.push.registered_account"
internal const val KEY_REFUSED_TIME_ZONE = "stapel.push.refused_time_zone"
internal const val KEY_REFUSED_LOCALE = "stapel.push.refused_locale"

/**
 * The installation-wide boolean opt-out of the earlier store format. Read into
 * [PushRecord.installationOptedOut] and kept until the controller hands it to an account, then removed.
 */
internal const val KEY_INSTALLATION_OPTED_OUT = "stapel.push.opted_out"

/** [RefusedValue] as one stored string: `<epoch ms> NUL <app version> NUL <value>`. */
internal fun RefusedValue.encode(): String = "${at.toEpochMilliseconds()}\u0000${appVersion.orEmpty()}\u0000$value"

/** The [RefusedValue] [raw] holds, or null when there is none or it is not one. */
internal fun decodeRefusedValue(raw: String?): RefusedValue? {
    val parts = raw?.split('\u0000', limit = 3)?.takeIf { it.size == 3 } ?: return null
    val at = parts[0].toLongOrNull() ?: return null
    return RefusedValue(value = parts[2], at = Instant.fromEpochMilliseconds(at), appVersion = parts[1].ifEmpty { null })
}

/**
 * The platform's [PushOfferStore], for `stapel-push-ui`'s `PushOffers`, next to [platformPushStore]'s record: Android `SharedPreferences`
 * (`stapel.push`), iOS `NSUserDefaults`, the browser's `localStorage`, desktop memory.
 */
public expect fun platformPushOfferStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushOfferStore

internal const val KEY_OFFERS = "stapel.push.offers"

internal fun encodeOffers(answers: Map<String, Long>): String =
    answers.entries.sortedBy { it.key }.joinToString("\n") { (k, v) -> "$k\t$v" }

internal fun decodeOffers(text: String?): Map<String, Long> =
    text.orEmpty().lines().mapNotNull { line ->
        val k = line.substringBefore('\t', "")
        val v = line.substringAfter('\t', "").toLongOrNull()
        if (k.isEmpty() || v == null) null else k to v
    }.toMap()
