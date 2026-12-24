package stapel.search.repo

import stapel.result.StapelResult
import stapel.search.api.SearchApi
import stapel.search.api.model.SearchResponse
import stapel.search.error.SearchError
import stapel.search.internal.hitCount
import stapel.search.internal.toDomain
import stapel.search.internal.wire
import stapel.search.model.HitCount
import stapel.search.model.SearchAnswer
import stapel.search.model.SearchArea
import stapel.search.model.SearchFacets
import stapel.search.model.SearchQuery
import stapel.search.model.SearchSuggestions

/**
 * The searches of the backend: public, and nothing is cached: an answer is a moment, and a count read from an
 * earlier one would be wrong.
 *
 * @param api the generated client.
 */
public class SearchRepository(private val api: SearchApi) {
    /** The page of [query] at its cursor, [limit] rows long. */
    public suspend fun page(query: SearchQuery, limit: Int = PAGE_SIZE): StapelResult<SearchAnswer, SearchError> =
        ask(query, limit, facets = null).map { it.toDomain() }

    /**
     * How many documents [query] has, without reading them. The contract has no endpoint for a count alone, so this
     * is the smallest page with its facets switched off; the order and the position do not change a count and are
     * not sent.
     */
    public suspend fun count(query: SearchQuery): StapelResult<HitCount, SearchError> =
        ask(query.withSort(null), limit = 1, facets = "off").map { it.hitCount() }

    /** [count] together with what [query] can be narrowed by: for a choice that opens another filter. */
    public suspend fun countWithFacets(query: SearchQuery): StapelResult<Pair<HitCount, SearchFacets>, SearchError> =
        ask(query.withSort(null), limit = 1, facets = null).map { answer -> answer.toDomain().let { it.count to it.facets } }

    /** What to offer for the [text] typed so far, among documents of [type]: at most [limit] categories and as many texts. */
    public suspend fun suggest(
        text: String,
        type: String = SearchQuery.LISTING,
        language: String? = null,
        limit: Int = SUGGESTIONS,
    ): StapelResult<SearchSuggestions, SearchError> = api.getSuggest(lang = language, limit = limit, q = text, type = type).map { it.toDomain() }

    private suspend fun ask(query: SearchQuery, limit: Int, facets: String?): StapelResult<SearchResponse, *> {
        val around = query.area as? SearchArea.Around
        return api.getQuery(
            anchor = query.cursor?.anchor,
            bbox = (query.area as? SearchArea.Box)?.wire(),
            category = query.category,
            direction = query.cursor?.let { if (it.backwards) "prev" else "next" },
            fBySlug = query.filters,
            facets = facets,
            lang = query.language,
            lat = around?.lat,
            limit = limit,
            lon = around?.lon,
            owner = query.owner,
            q = query.text.takeIf { it.isNotEmpty() },
            rBySlug = query.ranges.filterValues { !it.isEmpty }.mapValues { listOf(it.value.wire()) },
            radiusKm = around?.radiusKm,
            sort = query.sort,
            type = query.type,
        )
    }

    private inline fun <T, R> StapelResult<T, *>.map(transform: (T) -> R): StapelResult<R, SearchError> = when (this) {
        is StapelResult.Ok -> StapelResult.Ok(transform(value))
        is StapelResult.Err -> StapelResult.Err(SearchError.of(error))
    }

    /** The sizes asked for. */
    public companion object {
        /** Rows on a page: the server's own default. */
        public const val PAGE_SIZE: Int = 24

        /** Suggestions of each kind. */
        public const val SUGGESTIONS: Int = 8
    }
}
