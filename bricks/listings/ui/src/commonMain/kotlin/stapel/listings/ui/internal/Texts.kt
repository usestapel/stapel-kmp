package stapel.listings.ui.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingText
import stapel.listings.model.ParameterValue
import stapel.listings.ui.ListingsStrings
import stapel.runtime.systemClock
import stapel.ui.LocalStapelStrings
import stapel.ui.stapelString

/** Keep an amount, its currency and its unit on one line. */
private const val THIN_SPACE = "\u202F"
private const val SPACE = "\u00A0"

private val AMOUNT = Regex("(-?)(\\d+)(?:\\.(\\d+))?")

/** A plain decimal number with its thousands set apart; anything else stays as it is. */
internal fun groupedAmount(amount: String): String {
    val (sign, whole, fraction) = AMOUNT.matchEntire(amount)?.destructured ?: return amount
    val grouped = whole.reversed().chunked(3).joinToString(THIN_SPACE).reversed()
    return sign + grouped + if (fraction.isEmpty()) "" else ".$fraction"
}

/** An amount of money; cents are written only when there are any. */
internal fun money(price: ListingPrice): String {
    val fraction = price.amount.substringAfter('.', "")
    val amount = if (fraction.all { it == '0' }) price.amount.substringBefore('.') else price.amount
    return listOfNotNull(groupedAmount(amount), price.currency?.let { SYMBOLS[it.uppercase()] ?: it }).joinToString(SPACE)
}

/** Signs that name one currency; `$` and the like stand for the most used one, the others keep their code. */
private val SYMBOLS = mapOf("USD" to "$", "EUR" to "€", "GBP" to "£", "RUB" to "₽", "KZT" to "₸", "UAH" to "₴", "TRY" to "₺", "INR" to "₹", "ILS" to "₪", "GEL" to "₾")

/** [instant] as a date in the reader's time zone. */
@Composable
internal fun day(instant: Instant): String {
    val date = instant.toLocalDateTime(zone(listingsTimeZone())).date
    val month = stapelString(ListingsStrings.Months[date.month.ordinal])
    return stapelString(ListingsStrings.Date, "day" to date.day, "month" to month, "year" to date.year)
}

/** [instant] as short as it can be said on the day of [now]: today, yesterday, a date without its year, or the whole date. */
@Composable
internal fun shortDay(instant: Instant, now: Instant = systemClock().now()): String {
    val zone = zone(listingsTimeZone())
    val date = instant.toLocalDateTime(zone).date
    val today = now.toLocalDateTime(zone).date
    return when {
        date == today -> stapelString(ListingsStrings.Today)
        date == today.minus(1, DateTimeUnit.DAY) -> stapelString(ListingsStrings.Yesterday)
        date.year == today.year -> stapelString(ListingsStrings.DateOfYear, "day" to date.day, "month" to stapelString(ListingsStrings.Months[date.month.ordinal]))
        else -> day(instant)
    }
}

private fun zone(id: String): TimeZone = try {
    TimeZone.of(id)
} catch (_: IllegalArgumentException) {
    TimeZone.UTC
}

/** The words of [text]: a key is looked up in the app's strings, and falls back when nobody translated it. */
@Composable
internal fun words(text: ListingText): String {
    val strings = LocalStapelStrings.current
    val locale by strings.locale.collectAsState()
    return if (text.isKey) locale.let { strings.lookup(text.text) } ?: text.fallback ?: text.text else text.text
}

/** The one line [value] is read as; null for a value that is not a line. */
@Composable
internal fun line(value: ParameterValue): String? = when (value) {
    is ParameterValue.Words ->
        affixed(value.prefix, value.words.map { words(it) }.joinToString(if (value.path) " / " else ", "), value.unit)
    is ParameterValue.Number -> affixed(value.prefix, if (value.grouped) groupedAmount(value.amount) else value.amount, value.unit)
    is ParameterValue.Flag -> value.label?.let { words(it) } ?: stapelString(if (value.on) ListingsStrings.Yes else ListingsStrings.No)
    is ParameterValue.Day -> day(value.instant)
    is ParameterValue.Colour -> words(value.label)
    ParameterValue.Withheld -> stapelString(ListingsStrings.Withheld)
    ParameterValue.Heading, is ParameterValue.Group -> null
}

@Composable
private fun affixed(prefix: ListingText?, body: String, unit: ListingText?): String =
    listOfNotNull(prefix?.let { words(it) }, body, unit?.let { words(it) }).joinToString(SPACE)
