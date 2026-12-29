package stapel.search.facet

import stapel.search.model.FacetGroup
import stapel.search.model.RangeAxis
import stapel.search.model.SearchArea
import stapel.search.model.SearchCategory
import stapel.search.model.SearchFacets
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchText

/**
 * One value of a [FilterItem.Choice].
 *
 * @property value the value as a search sends it.
 * @property label its caption.
 * @property count how many documents picking it would leave.
 * @property selected whether the search has it.
 */
public data class FilterOption(val value: String, val label: SearchText, val count: Int, val selected: Boolean)

/** One control of a filter panel. */
public sealed interface FilterItem {
    /** The feature. */
    public val slug: String

    /** The heading. */
    public val label: SearchText

    /**
     * Values to pick from, any number of them.
     *
     * @property options the values, in the order to list them.
     * @property waitsFor the heading of the filter to pick from first; null when this one is open.
     */
    public data class Choice(
        override val slug: String,
        override val label: SearchText,
        val options: List<FilterOption>,
        val waitsFor: SearchText? = null,
    ) : FilterItem

    /**
     * A number between two ends.
     *
     * @property axis the feature with its measured ends.
     * @property range what the search has, null for no narrowing.
     */
    public data class Between(
        val axis: RangeAxis,
        val range: SearchRange?,
    ) : FilterItem {
        /** The axis's slug. */
        override val slug: String get() = axis.slug

        /** The axis's heading. */
        override val label: SearchText get() = axis.label
    }
}

/** One narrowing of a search, to be shown and removed on its own. */
public sealed interface ActiveFilter {
    /**
     * One picked value.
     *
     * @property slug the name the search has the feature under.
     * @property value the value.
     * @property label its caption, the value itself while nobody named it.
     */
    public data class Value(val slug: String, val value: String, val label: SearchText) : ActiveFilter

    /**
     * One range.
     *
     * @property slug the name the search has the feature under.
     * @property label the feature's heading, null while nobody named it.
     * @property range the ends.
     * @property unit what the numbers are measured in.
     * @property currency the ISO 4217 code when the numbers are money.
     */
    public data class Between(
        val slug: String,
        val label: SearchText?,
        val range: SearchRange,
        val unit: String?,
        val currency: String? = null,
    ) : ActiveFilter

    /**
     * The place.
     *
     * @property area where.
     */
    public data class Place(val area: SearchArea) : ActiveFilter

    /**
     * The category.
     *
     * @property category the category as the search has it.
     * @property resolved what the server says it is, null while it has not answered.
     */
    public data class Category(val category: String, val resolved: SearchCategory? = null) : ActiveFilter
}

/** The values [query] has for [group], under its slug or its short name. */
private fun SearchFacets.picked(query: SearchQuery, group: FacetGroup): List<String> =
    query.filters.filterKeys { slugOf(it) == group.slug }.values.flatten().distinct()

private fun SearchFacets.rangeOf(query: SearchQuery, slug: String): SearchRange? =
    query.ranges.entries.firstOrNull { slugOf(it.key) == slug }?.value

/**
 * The controls of a filter panel over [query], in the server's order (a filter without a place comes last).
 *
 * - Nothing is ever picked for the person, a lone value included: an option is selected when [query] has it.
 * - A value no document has is left out unless picked, and so is a filter with nothing left to offer; what
 *   [query] narrows by always keeps the control that takes it off.
 * - A feature nobody named is left out unless picked: its slug is no heading.
 * - A numeric feature with counted values has the one control, the values; a core column keeps its range.
 */
public fun SearchFacets.panel(query: SearchQuery): List<FilterItem> {
    val choices = groups.mapNotNull { choice(it, query) } + orphanChoices(query)
    val drawn = choices.map { it.first.slug }.toSet()
    val ranges = axes.filter { it.core || it.slug !in drawn || rangeOf(query, it.slug) != null }.map { FilterItem.Between(it, rangeOf(query, it.slug)) to it.order }
    val known = axes.map { it.slug }.toSet()
    val orphanRanges = query.ranges.keys.map(::slugOf).distinct().filter { it !in known }.map { slug ->
        val heading = groups.firstOrNull { it.slug == slug }?.label ?: SearchText(slug, isKey = false)
        FilterItem.Between(RangeAxis(slug, heading), rangeOf(query, slug)) to null
    }
    // Without a stated place: the core columns, the values, then the other numbers.
    fun tier(item: FilterItem) = if (item is FilterItem.Between) (if (item.axis.core) 0 else 2) else 1
    return (choices + ranges + orphanRanges)
        .sortedWith(compareBy({ it.second ?: Int.MAX_VALUE }, { tier(it.first) }))
        .map { it.first }
}

private fun SearchFacets.choice(group: FacetGroup, query: SearchQuery): Pair<FilterItem, Int?>? {
    val picked = picked(query, group)
    val label = group.label ?: if (picked.isEmpty()) return null else SearchText(group.slug, isKey = false)
    if (group.gated && picked.isEmpty()) {
        val parent = groups.firstOrNull { it.slug == group.dependsOn }?.label ?: return null
        return FilterItem.Choice(group.slug, label, emptyList(), waitsFor = parent) to group.order
    }
    val named = group.captions.keys.filter { it in group.counts }
    val rest = group.counts.entries.filter { it.key !in group.captions }.sortedByDescending { it.value }.map { it.key }
    val options = (named + rest + picked).distinct()
        .map { FilterOption(it, group.captions[it] ?: SearchText(it, isKey = false), group.counts[it] ?: 0, it in picked) }
        .filter { it.count > 0 || it.selected }
    return if (options.isEmpty()) null else FilterItem.Choice(group.slug, label, options) to group.order
}

/** The filters of [query] the answer says nothing about. */
private fun SearchFacets.orphanChoices(query: SearchQuery): List<Pair<FilterItem, Int?>> {
    val known = groups.map { it.slug }.toSet()
    return query.filters.filterKeys { slugOf(it) !in known }.map { (slug, values) ->
        val label = axes.firstOrNull { it.slug == slug }?.label ?: SearchText(slug, isKey = false)
        FilterItem.Choice(slug, label, values.map { FilterOption(it, SearchText(it, isKey = false), 0, selected = true) }) to null
    }
}

/** What [query] is narrowed by, one entry per control that takes it off: the category, the place, the values, the ranges. */
public fun SearchFacets.active(query: SearchQuery): List<ActiveFilter> = buildList {
    query.category?.let { add(ActiveFilter.Category(it)) }
    query.area?.let { add(ActiveFilter.Place(it)) }
    for ((slug, values) in query.filters) {
        val captions = groups.firstOrNull { it.slug == slugOf(slug) }?.captions.orEmpty()
        values.forEach { add(ActiveFilter.Value(slug, it, captions[it] ?: SearchText(it, isKey = false))) }
    }
    for ((slug, range) in query.ranges) {
        val axis = axes.firstOrNull { it.slug == slugOf(slug) }
        add(ActiveFilter.Between(slug, axis?.label ?: groups.firstOrNull { it.slug == slugOf(slug) }?.label, range, axis?.unit, axis?.currency))
    }
}

/** [query] with exactly [values] of the feature [slug]. The values of the features depending on it go: they belong to the old choice. */
public fun SearchFacets.choose(query: SearchQuery, slug: String, values: List<String>): SearchQuery {
    val feature = slugOf(slug)
    val aliases = query.filters.keys.filter { slugOf(it) == feature }
    val before = aliases.flatMap { query.filters.getValue(it) }.toSet()
    val stale = if (before == values.toSet()) emptySet() else dependents(feature)
    val dropped = aliases + query.filters.keys.filter { slugOf(it) in stale }
    return query.copy(filters = query.filters - dropped.toSet()).withValues(feature, values)
}

/** [query] with [value] of the feature [slug] added, or taken off when it was there. */
public fun SearchFacets.toggle(query: SearchQuery, slug: String, value: String): SearchQuery {
    val feature = slugOf(slug)
    val now = query.filters.filterKeys { slugOf(it) == feature }.values.flatten().distinct()
    return choose(query, feature, if (value in now) now - value else now + value)
}

/** [query] with the feature [slug] narrowed to [range]; null or empty takes it off. */
public fun SearchFacets.narrow(query: SearchQuery, slug: String, range: SearchRange?): SearchQuery {
    val feature = slugOf(slug)
    return query.copy(ranges = query.ranges.filterKeys { slugOf(it) != feature }).withRange(feature, range)
}

/** [query] without [filter]. */
public fun SearchFacets.remove(query: SearchQuery, filter: ActiveFilter): SearchQuery = when (filter) {
    is ActiveFilter.Value -> choose(query, filter.slug, query.filters.filterKeys { slugOf(it) == slugOf(filter.slug) }.values.flatten().distinct() - filter.value)
    is ActiveFilter.Between -> narrow(query, filter.slug, null)
    is ActiveFilter.Place -> query.withArea(null)
    is ActiveFilter.Category -> query.withCategory(null)
}

/** The features whose values hang on [slug], directly or through one another. */
private fun SearchFacets.dependents(slug: String): Set<String> {
    val found = mutableSetOf<String>()
    var last = setOf(slug)
    while (last.isNotEmpty()) {
        last = groups.filter { it.dependsOn in last && it.slug != slug && it.slug !in found }.map { it.slug }.toSet()
        found += last
    }
    return found
}

/** The filters another filter's values depend on. */
internal fun SearchFacets.parents(): Set<String> = groups.mapNotNull { it.dependsOn }.toSet()
