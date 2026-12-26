package stapel.push

import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import kotlin.time.Instant

/**
 * The platform's [PushStore]: on Android and iOS a file of the device-only store `stapel-push` (in no device backup:
 * the record names accounts and what this device registered), desktop memory (push is unsupported there). What an
 * earlier build kept in `SharedPreferences` / `NSUserDefaults` moves over once, every choice in it kept, without the
 * registration fingerprint. Only [PushStore.rememberTurnedOff]'s boolean stays in those preferences. Never a secret: the
 * record holds a fingerprint, not a token.
 */
public expect fun platformPushStore(platform: PlatformContext, dispatchers: StapelDispatchers): PushStore

internal const val KEY_ENABLED = "stapel.push.enabled"
internal const val KEY_OPTED_OUT = "stapel.push.opted_out_accounts"
internal const val KEY_OFFERED = "stapel.push.offered_accounts"
internal const val KEY_FINGERPRINT = "stapel.push.registered_fingerprint"
internal const val KEY_ACCOUNT = "stapel.push.registered_account"
internal const val KEY_SESSION_ACCOUNT = "stapel.push.session_account"
internal const val KEY_REFUSED_TIME_ZONE = "stapel.push.refused_time_zone"
internal const val KEY_REFUSED_LOCALE = "stapel.push.refused_locale"

/**
 * The installation-wide boolean opt-out of the earlier store format. Read into
 * [PushRecord.installationOptedOut] and kept until the controller hands it to an account, then removed.
 */
internal const val KEY_INSTALLATION_OPTED_OUT = "stapel.push.opted_out"

/** [PushPreferences.turnedOff]: the one push key that stays in the preferences and travels in a device backup. */
internal const val KEY_TURNED_OFF = "stapel.push.turned_off"

/** Every key of the record in the preferences of earlier builds. */
internal val RECORD_KEYS: List<String> = listOf(
    KEY_ENABLED, KEY_OPTED_OUT, KEY_OFFERED, KEY_FINGERPRINT, KEY_ACCOUNT, KEY_SESSION_ACCOUNT,
    KEY_REFUSED_TIME_ZONE, KEY_REFUSED_LOCALE, KEY_INSTALLATION_OPTED_OUT,
)

/**
 * [RefusedValue] as one printable stored string: `<epoch ms>|<app version>|<value>`, with `%` and `|` inside the
 * two texts written as `%25` and `%7C` (SharedPreferences keeps strings in an XML file, where control
 * characters are not well-formed).
 */
internal fun RefusedValue.encode(): String = "${at.toEpochMilliseconds()}|${escape(appVersion.orEmpty())}|${escape(value)}"

/** The [RefusedValue] [raw] holds, or null when there is none or it is not one; the NUL-separated form an earlier build wrote reads too. */
internal fun decodeRefusedValue(raw: String?): RefusedValue? {
    raw ?: return null
    val nul = '\u0000' in raw
    val parts = raw.split(if (nul) '\u0000' else '|', limit = 3).takeIf { it.size == 3 } ?: return null
    val at = parts[0].toLongOrNull() ?: return null
    val app = if (nul) parts[1] else unescape(parts[1]) ?: return null
    val value = if (nul) parts[2] else unescape(parts[2]) ?: return null
    if (value.isEmpty()) return null
    return RefusedValue(value = value, at = Instant.fromEpochMilliseconds(at), appVersion = app.ifEmpty { null })
}

private fun escape(text: String): String = text.replace("%", "%25").replace("|", "%7C")

private fun unescape(text: String): String? {
    if ('|' in text) return null
    val out = StringBuilder()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c != '%') {
            out.append(c)
            i++
            continue
        }
        when (text.substring(i, minOf(i + 3, text.length))) {
            "%25" -> out.append('%')
            "%7C" -> out.append('|')
            else -> return null
        }
        i += 3
    }
    return out.toString()
}

/**
 * The platform's [PushOfferStore], for `stapel-push-ui`'s `PushOffers`, next to [platformPushStore]'s record: Android and
 * iOS the same device-only store, the browser's `localStorage`, desktop memory.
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
