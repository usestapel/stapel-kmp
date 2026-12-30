package stapel.search.ui.internal

import androidx.compose.runtime.Composable
import stapel.i18n.StringKey
import stapel.search.facet.ActiveFilter
import stapel.search.model.SearchArea
import stapel.search.model.SearchFacets
import stapel.search.model.SearchRange
import stapel.search.model.SearchSorts
import stapel.search.model.SearchText
import stapel.search.ui.LocalSearchCategoryNames
import stapel.search.ui.SearchStrings
import stapel.ui.stapelString
import kotlin.math.abs
import kotlin.math.round

/** The words of [text], translated when the server sent a key. */
@Composable
internal fun words(text: SearchText): String = if (text.isKey) stapelString(StringKey(text.text)) else text.text

/** The name of an order; one this library does not know keeps its own. */
@Composable
internal fun sortName(sort: String): String = when (sort) {
    SearchSorts.RELEVANCE -> stapelString(SearchStrings.SortRelevance)
    SearchSorts.NEWEST -> stapelString(SearchStrings.SortNewest)
    SearchSorts.PRICE_ASC -> stapelString(SearchStrings.SortPriceAsc)
    SearchSorts.PRICE_DESC -> stapelString(SearchStrings.SortPriceDesc)
    SearchSorts.DISTANCE -> stapelString(SearchStrings.SortDistance)
    else -> sort
}

/** What a narrowing says: the feature with its value, or the place. */
@Composable
internal fun caption(filter: ActiveFilter, facets: SearchFacets): String = when (filter) {
    is ActiveFilter.Value -> {
        val feature = facets.groups.firstOrNull { it.slug == facets.slugOf(filter.slug) }?.label
        if (feature == null) words(filter.label) else pair(words(feature), words(filter.label))
    }
    is ActiveFilter.Between -> {
        val range = range(filter.range, amount = filter.currency != null || filter.unit != null || facets.axes.any { it.core && it.slug == facets.slugOf(filter.slug) }) + unitOf(filter.unit, filter.currency)?.let { "\u00A0$it" }.orEmpty()
        filter.label?.let { pair(words(it), range) } ?: range
    }
    is ActiveFilter.Place -> placeCaption(filter.area)
    is ActiveFilter.Category -> pair(
        stapelString(SearchStrings.Category),
        LocalSearchCategoryNames.current.name(filter.resolved?.path ?: filter.category) ?: filter.resolved?.slugs?.lastOrNull() ?: filter.category,
    )
}

/** The place by its name with the distance around it, as far as they are known. */
@Composable
internal fun placeCaption(area: SearchArea): String {
    val around = area as? SearchArea.Around ?: return stapelString(SearchStrings.Place)
    val km = around.radiusKm?.let { plainNumber(it).replace(".", stapelString(SearchStrings.DecimalPoint)) }
    val name = placeName(around)
    return when {
        name == null -> if (km == null) stapelString(SearchStrings.Place) else stapelString(SearchStrings.Radius, "km" to km)
        km == null -> name
        else -> stapelString(SearchStrings.PlaceAround, "place" to name, "km" to km)
    }
}

@Composable
private fun pair(name: String, value: String) = stapelString(SearchStrings.FilterPair, "name" to name, "value" to value)

@Composable
private fun range(range: SearchRange, amount: Boolean): String {
    val point = stapelString(SearchStrings.DecimalPoint)
    val from = range.from?.let { groupedNumber(it, amount, point) }
    val to = range.to?.let { groupedNumber(it, amount, point) }
    return when {
        from != null && to != null -> stapelString(SearchStrings.RangeBetween, "from" to from, "to" to to)
        from != null -> stapelString(SearchStrings.RangeFrom, "from" to from)
        else -> stapelString(SearchStrings.RangeTo, "to" to to.orEmpty())
    }
}

/** A number with at most one decimal and no `.0`. */
internal fun plainNumber(value: Double): String {
    val tenths = round(value * 10) / 10
    return if (tenths % 1.0 == 0.0 && abs(tenths) < 1e15) tenths.toLong().toString() else tenths.toString()
}

/** An amount as stored with its thousands set apart: `12500.50` is `12 500.50`, with the [point] of the language; anything else stays as it is. */
internal fun groupedAmount(amount: String, point: String): String {
    if (!AMOUNT.matches(amount)) return amount
    val whole = amount.substringBefore('.')
    val cents = amount.substringAfter('.', "").takeIf { it.any { digit -> digit != '0' } }
    val grouped = whole.reversed().chunked(3).joinToString(THIN_SPACE).reversed()
    return if (cents == null) grouped else "$grouped$point$cents"
}

/** A number of a range as people write it. Four digits stay together unless they are an [amount], of money or of a unit: they may be a year. */
internal fun groupedNumber(number: String, amount: Boolean, point: String): String =
    if (amount || number.substringBefore('.').length > YEAR_DIGITS) groupedAmount(number, point) else number.replace(".", point)

private const val YEAR_DIGITS = 4

/** An amount with the sign of its currency. */
@Composable
internal fun money(amount: String, currency: String?): String = listOfNotNull(groupedAmount(amount, stapelString(SearchStrings.DecimalPoint)), currency?.let(::currencySign)).joinToString("\u00A0")

/** What stands after a number: its unit, else the sign of its currency. */
internal fun unitOf(unit: String?, currency: String?): String? = unit ?: currency?.let(::currencySign)

/** The sign of an ISO 4217 [code]; the code itself for a currency without one here. */
internal fun currencySign(code: String): String = when (code.uppercase()) {
    "RUB" -> "₽"
    "USD" -> "$"
    "EUR" -> "€"
    "KZT" -> "₸"
    "BYN" -> "Br"
    "GBP" -> "£"
    else -> code
}

private val AMOUNT = Regex("\\d+(\\.\\d+)?")

/** Does not break a line, so an amount stays in one piece. */
private const val THIN_SPACE = "\u202F"
