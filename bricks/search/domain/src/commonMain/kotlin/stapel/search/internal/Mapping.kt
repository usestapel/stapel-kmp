package stapel.search.internal

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import stapel.search.api.model.Axis
import stapel.search.api.model.CategorySuggestion
import stapel.search.api.model.FacetLabels
import stapel.search.api.model.SearchItem
import stapel.search.api.model.SearchResponse
import stapel.search.api.model.SuggestResponse
import stapel.search.model.FacetGroup
import stapel.search.model.HitCount
import stapel.search.model.RangeAxis
import stapel.search.model.SearchAnswer
import stapel.search.model.SearchCategory
import stapel.search.model.SearchCursor
import stapel.search.model.SearchFacets
import stapel.search.model.SearchHit
import stapel.search.model.SearchSuggestions
import stapel.search.model.SearchText
import stapel.search.model.SectionCount
import stapel.search.model.SuggestedCategory

internal fun SearchResponse.toDomain(): SearchAnswer = SearchAnswer(
    hits = items.map { it.toDomain() },
    count = hitCount(),
    facets = toFacets(),
    sort = sort,
    next = nextCursor?.let { SearchCursor(it.text) },
    category = categoryResolved?.let { SearchCategory(it.path, it.slugs) },
)

/** Whatever the server does not call exact is a floor: the page can never contradict "at least". */
internal fun SearchResponse.hitCount(): HitCount {
    val value = count ?: return HitCount.Unknown
    return if (countIsLowerBound || !exactTotal) HitCount.AtLeast(value) else HitCount.Exact(value)
}

private fun SearchItem.toDomain() = SearchHit(
    id = key,
    card = card,
    promoted = promoted,
    ownerId = ownerKey,
    distanceKm = distanceKm,
    nearby = band?.takeIf { it.isNotEmpty() }?.let { it == "nearby" },
)

private fun SearchResponse.toFacets(): SearchFacets {
    // A gated group may be named without being counted.
    val slugs = facets.keys + facetLabels.filterValues { it.gated == true }.keys
    val core = facetMeta.coreRanges.filter { it !in facetMeta.ranges }
        .map { RangeAxis(it, SearchText("search.range.$it", isKey = true), core = true, currency = currencyOf(it)) }
    val sections = facetMeta.categories.mapNotNull { row ->
        val path = (row["category"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        (row["count"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }?.let { SectionCount(path, it) }
    }
    return SearchFacets(
        groups = slugs.map { group(it, facets[it].orEmpty(), facetLabels[it]) },
        axes = core + facetMeta.ranges.map { (slug, axis) ->
            RangeAxis(
                slug = slug,
                label = SearchText(axis.label, axis.labelTranslatable),
                min = axis.min,
                max = axis.max,
                unit = axis.unit?.takeIf { it.isNotBlank() },
                core = slug in facetMeta.coreRanges,
                order = axis.order,
                currency = currencyOf(slug),
            )
        },
        approximate = facetMeta.approximate || "exact_facet_counts" in degraded,
        // One feature may be withheld both as values and as a range.
        withheld = facetMeta.withheld.filter { it.axis !is Axis.Unknown }.map { it.slug }.distinct().size,
        sections = sections,
        sectionsComplete = (hitCount() as? HitCount.Exact)?.value == sections.sumOf { it.count },
        within = categoryResolved?.path,
    )
}

/** The answer names no currency for its price axis; its rows do. */
private fun SearchResponse.currencyOf(axis: String): String? =
    if (axis != PRICE) null else items.mapNotNull { it.toDomain().currency }.distinct().singleOrNull()

/** The range every document has, whatever its category. */
internal const val PRICE: String = "price"

private fun group(slug: String, counts: Map<String, Int>, labels: FacetLabels?) = FacetGroup(
    slug = slug,
    key = labels?.urlKey?.takeIf { it.isNotBlank() } ?: slug,
    label = labels?.label?.takeIf { it.isNotBlank() }?.let { SearchText(it, labels.labelTranslatable) },
    counts = counts,
    captions = labels?.values.orEmpty().mapValues { SearchText(it.value, labels?.translatable == true) },
    order = labels?.order,
    dependsOn = labels?.dependsOn,
    gated = labels?.gated == true,
)

internal fun SuggestResponse.toDomain(): SearchSuggestions = SearchSuggestions(
    categories = categories.filter { it.named }.map {
        SuggestedCategory(
            id = it.id,
            name = it.name,
            path = it.path,
            category = it.query["category"] ?: it.category,
            text = it.query["q"].orEmpty(),
            // Without the ancestry every count reads zero for a mechanical reason.
            count = it.count.takeUnless { "category_rollup" in degraded },
        )
    },
    terms = terms,
)

/** A row whose name the server could not resolve carries its id there: nothing a person could read. */
private val CategorySuggestion.named: Boolean get() = name.isNotBlank() && name != id.toString()
