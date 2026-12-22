package stapel.push

import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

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

/**
 * The platform's [PushOfferStore], next to [platformPushStore]'s record: Android `SharedPreferences`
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

/** True in a browser: the install steps of [PushOffers] apply. */
internal expect val runsInBrowser: Boolean
