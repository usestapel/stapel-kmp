package stapel.search.ui.internal

import androidx.compose.runtime.Composable
import stapel.i18n.StringKey
import stapel.search.facet.ActiveFilter
import stapel.search.model.SearchArea
import stapel.search.model.SearchFacets
import stapel.search.model.SearchRange
import stapel.search.model.SearchSorts
import stapel.search.model.SearchText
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
        val range = range(filter.range) + filter.unit?.let { " $it" }.orEmpty()
        filter.label?.let { pair(words(it), range) } ?: range
    }
    is ActiveFilter.Place -> (filter.area as? SearchArea.Around)?.radiusKm
        ?.let { stapelString(SearchStrings.Radius, "km" to plainNumber(it)) }
        ?: stapelString(SearchStrings.Place)
}

@Composable
private fun pair(name: String, value: String) = stapelString(SearchStrings.FilterPair, "name" to name, "value" to value)

@Composable
private fun range(range: SearchRange): String {
    val from = range.from
    val to = range.to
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

/** An amount as stored with its thousands set apart: `12500.50` is `12 500.50`; anything else stays as it is. */
internal fun groupedAmount(amount: String): String {
    if (!AMOUNT.matches(amount)) return amount
    val whole = amount.substringBefore('.')
    val cents = amount.substringAfter('.', "").takeIf { it.any { digit -> digit != '0' } }
    val grouped = whole.reversed().chunked(3).joinToString(THIN_SPACE).reversed()
    return if (cents == null) grouped else "$grouped.$cents"
}

private val AMOUNT = Regex("\\d+(\\.\\d+)?")

/** Does not break a line, so an amount stays in one piece. */
private const val THIN_SPACE = "\u202F"
