package stapel.search.facet

import stapel.search.internal.PRICE
import stapel.search.model.SearchFacets
import stapel.search.model.SearchQuery

/**
 * A category a search can go to.
 *
 * @property category the ids from the root to it joined with `/`.
 * @property count how many of the results it holds; null when the answer does not say.
 */
public data class FoundSection(val category: String, val count: Int?)

/**
 * Where a search stands in the tree of categories and where it can go from there.
 *
 * @property path the categories from the root to the one searched in, that one last; empty for all of them.
 * @property below the categories with results one level down, the fullest first.
 */
public data class SectionSteps(val path: List<String>, val below: List<FoundSection>) {
    /** True when there is nowhere to go. */
    val isEmpty: Boolean get() = path.isEmpty() && below.isEmpty()
}

/**
 * The steps [query] can take in the tree. A level with one way on is no choice, so it is passed over: with every result
 * in one leaf that leaf is offered at once. Both that and the numbers need an answer that accounts for every result.
 */
public fun SearchFacets.steps(query: SearchQuery): SectionSteps {
    val here = here(query).orEmpty()
    // A category holding results of its own beside its children's is no step down from itself.
    val rows = sections.map { it.category.split('/') to it.count }.filter { (path, _) -> path.size > here.size && path.subList(0, here.size) == here }
    val groups = rows.groupBy { (path, _) -> path[here.size] }.values
    val below = groups.map { group ->
        val paths = group.map { it.first }
        val depth = if (groups.size > 1 || !sectionsComplete) here.size + 1 else paths.first().indices.takeWhile { i -> paths.all { it.getOrNull(i) == paths.first()[i] } }.size
        FoundSection(paths.first().take(depth).joinToString("/"), group.sumOf { it.second }.takeIf { sectionsComplete })
    }
    return SectionSteps(here.indices.map { here.take(it + 1).joinToString("/") }, below.sortedByDescending { it.count ?: 0 })
}

/** The categories the results of [query] lie in, as deep as they go, the fullest first, each with what lies under it; without the one searched in. */
public fun SearchFacets.found(query: SearchQuery): List<FoundSection> {
    val here = here(query)?.joinToString("/")
    return sections.filter { it.category != here }
        .map { at -> FoundSection(at.category, at.count + sections.filter { it.category.startsWith(at.category + "/") }.sumOf { it.count }) }
        .sortedByDescending { it.count }
}

/**
 * [query] inside [category], null for all of them. A step down keeps every filter: they fit there too. Any other step
 * leaves the features of the old category behind; the text, the place and the ranges every document has stay, the price also
 * while no answer says what those are.
 */
public fun SearchFacets.enter(query: SearchQuery, category: String?): SearchQuery {
    val here = here(query)
    if (category != null && (here == null || category.startsWith(here.joinToString("/") + "/"))) return query.withCategory(category)
    val core = axes.filter { it.core }.map { it.slug }.toSet() + PRICE
    return query.withCategory(category).copy(filters = emptyMap(), ranges = query.ranges.filterKeys { slugOf(it) in core })
}

/** The ids of the category [query] is in, from the root; one asked for in words or by its own id is known by what the server made of it. */
private fun SearchFacets.here(query: SearchQuery): List<String>? {
    val asked = query.category ?: return null
    val ids = asked.split('/')
    val answered = within?.split('/')
    if (ids.any { id -> id.isEmpty() || id.any { it !in '0'..'9' } }) return answered
    return answered?.takeIf { it.takeLast(ids.size) == ids } ?: ids
}
