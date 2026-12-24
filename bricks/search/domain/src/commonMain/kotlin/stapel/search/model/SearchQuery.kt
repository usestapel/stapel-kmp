package stapel.search.model

import stapel.search.internal.addressParams
import stapel.search.internal.cutTo
import stapel.search.internal.decodeQueryString
import stapel.search.internal.encodeQueryString
import stapel.search.internal.queryFromParams

/** The orders the search serves out of the box; a deployment may add its own, so an order is plain text. */
public object SearchSorts {
    /** Best match first. */
    public const val RELEVANCE: String = "relevance"

    /** Newest first. */
    public const val NEWEST: String = "newest"

    /** Cheapest first. */
    public const val PRICE_ASC: String = "price_asc"

    /** Dearest first. */
    public const val PRICE_DESC: String = "price_desc"

    /** Nearest first; needs a point ([SearchQuery.area]). */
    public const val DISTANCE: String = "distance"

    /** All of the above, in the order a picker lists them. */
    public val all: List<String> = listOf(RELEVANCE, NEWEST, PRICE_ASC, PRICE_DESC, DISTANCE)
}

/**
 * One `from..to` narrowing; either end may be absent. The ends are text, as an address carries them.
 *
 * @property from the low end, null for none.
 * @property to the high end, null for none.
 */
public data class SearchRange(val from: String? = null, val to: String? = null) {
    /** True when there is no end at all, so nothing is narrowed. */
    val isEmpty: Boolean get() = from == null && to == null

    /** The same range with its ends the right way round: `500..100` is `100..500`. */
    public fun ordered(): SearchRange {
        val low = from?.toDoubleOrNull() ?: return this
        val high = to?.toDoubleOrNull() ?: return this
        return if (low > high) SearchRange(to, from) else this
    }

    /** Builders. */
    public companion object {
        private val number = Regex("-?\\d+(\\.\\d+)?")

        /**
         * The range a person typed: spaces dropped, a decimal comma read as a point, a point with nothing after it
         * yet ignored, an end that is no number left out.
         */
        public fun typed(from: String, to: String): SearchRange {
            fun end(text: String) = text.filterNot { it.isWhitespace() }.replace(',', '.').removeSuffix(".").takeIf(number::matches)
            return SearchRange(end(from), end(to)).ordered()
        }
    }
}

/** Where to search. */
public sealed interface SearchArea {
    /**
     * Around a point.
     *
     * @property lat latitude.
     * @property lon longitude.
     * @property radiusKm how far from the point; null leaves it to the server.
     */
    public data class Around(val lat: Double, val lon: Double, val radiusKm: Double? = null) : SearchArea

    /**
     * Inside a rectangle. [minLon] greater than [maxLon] is legal: the box crosses the antimeridian.
     *
     * @property minLat southern edge.
     * @property minLon western edge.
     * @property maxLat northern edge.
     * @property maxLon eastern edge.
     */
    public data class Box(val minLat: Double, val minLon: Double, val maxLat: Double, val maxLon: Double) : SearchArea
}

/**
 * A position inside one ordered answer.
 *
 * @property anchor the server's opaque mark.
 * @property backwards the page before the mark, not after it.
 */
public data class SearchCursor(val anchor: String, val backwards: Boolean = false)

/**
 * A search, whole and immutable: everything an address carries. Every change goes through a `with…` function,
 * and each drops [cursor]: a position belongs to one ordered answer and means nothing in another.
 *
 * [toQueryString] and [parse] are inverse, with the web's parameter names, so a web address, an app link and
 * the state are one thing. An empty value says nothing, so it is not written.
 *
 * @property type the document type searched.
 * @property text what the person typed; empty browses.
 * @property category the category's path as the server takes it (ids or slugs joined with `/`), null for all.
 * @property filters the picked values by feature: any of the values of one feature, all of the features.
 * @property ranges the numeric narrowings by feature.
 * @property sort the order ([SearchSorts]), null leaves it to the server.
 * @property area where to search, null for everywhere.
 * @property owner only this seller's documents.
 * @property language the language of [text], null leaves it to the server.
 * @property cursor where the answer starts, null for its beginning.
 */
public data class SearchQuery(
    val type: String = LISTING,
    val text: String = "",
    val category: String? = null,
    val filters: Map<String, List<String>> = emptyMap(),
    val ranges: Map<String, SearchRange> = emptyMap(),
    val sort: String? = null,
    val area: SearchArea? = null,
    val owner: String? = null,
    val language: String? = null,
    val cursor: SearchCursor? = null,
) {
    /** How many narrowings a person picked: values and ranges. The place is not one: it has a control of its own. */
    val filterCount: Int get() = filters.values.sumOf { it.size } + ranges.size

    /** This search for [text] instead, cut to what the server reads. */
    public fun withText(text: String): SearchQuery = copy(text = text.trim().cutTo(MAX_TEXT), cursor = null)

    /** This search inside [category]; null for all categories. */
    public fun withCategory(category: String?): SearchQuery = copy(category = category, cursor = null)

    /** Exactly [values] of the feature [slug]; none removes the filter. */
    public fun withValues(slug: String, values: List<String>): SearchQuery =
        copy(filters = if (values.isEmpty()) filters - slug else filters + (slug to values.distinct()), cursor = null)

    /** The feature [slug] narrowed to [range], its ends put the right way round; null or empty removes it. */
    public fun withRange(slug: String, range: SearchRange?): SearchQuery =
        copy(ranges = if (range == null || range.isEmpty) ranges - slug else ranges + (slug to range.ordered()), cursor = null)

    /** This search in the order [sort]; null leaves it to the server. */
    public fun withSort(sort: String?): SearchQuery = copy(sort = sort, cursor = null)

    /** This search in [area]; null for everywhere, which also gives up the order by distance: it needs a point. */
    public fun withArea(area: SearchArea?): SearchQuery =
        copy(area = area, sort = sort.takeUnless { it == SearchSorts.DISTANCE && area !is SearchArea.Around }, cursor = null)

    /** Without values and ranges. The text, the category, the place and the order stay. */
    public fun withoutFilters(): SearchQuery = copy(filters = emptyMap(), ranges = emptyMap(), cursor = null)

    /** The same search from its beginning. */
    public fun fromTheStart(): SearchQuery = copy(cursor = null)

    /** The parameters of an address, decoded; [type] is left out when it is [LISTING]. */
    public fun toParams(): List<Pair<String, String>> = addressParams(this)

    /** [toParams] as a query string without `?`, percent-encoded. */
    public fun toQueryString(): String = encodeQueryString(toParams())

    /** Reading an address back. */
    public companion object {
        /** The document type of listings. */
        public const val LISTING: String = "listing"

        /** The longest text the server reads by default. */
        public const val MAX_TEXT: Int = 200

        /**
         * The search in the query string of an address (a leading `?` is allowed). Never fails: a parameter that
         * cannot be read (half a point, a range without `..`, the order by distance without a point) or is no part
         * of a search is left out.
         */
        public fun parse(queryString: String): SearchQuery = fromParams(decodeQueryString(queryString))

        /** The search in decoded address parameters; the inverse of [toParams]. */
        public fun fromParams(params: List<Pair<String, String>>): SearchQuery = queryFromParams(params)
    }
}
