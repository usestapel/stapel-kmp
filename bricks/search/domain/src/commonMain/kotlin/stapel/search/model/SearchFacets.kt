package stapel.search.model

/**
 * One feature with counted values, as the answer sent it.
 *
 * @property slug the feature.
 * @property key its short name in an address, equal to [slug] when it has none. An address may use either.
 * @property label the heading, null when nobody named the feature.
 * @property counts how many documents each value would leave, by value.
 * @property captions the names of the values; a value without one is shown as it is.
 * @property order its place among all filters, null for last.
 * @property dependsOn the feature whose picked value these values belong to (a model to its make).
 * @property gated held shut until [dependsOn] has a value; nothing is counted.
 */
public data class FacetGroup(
    val slug: String,
    val key: String = slug,
    val label: SearchText? = null,
    val counts: Map<String, Int> = emptyMap(),
    val captions: Map<String, SearchText> = emptyMap(),
    val order: Int? = null,
    val dependsOn: String? = null,
    val gated: Boolean = false,
)

/**
 * One numeric feature a from–to filter is drawn for.
 *
 * @property slug the feature.
 * @property label the heading.
 * @property min the lowest value among the results, measured without the range filters; null when not measured.
 * @property max the highest one.
 * @property unit what the numbers are measured in, as the catalogue wrote it; null for none.
 * @property core a column every document has (the price), offered whatever the category.
 * @property order its place among all filters, null for last.
 * @property currency the ISO 4217 code of an amount of money: the one the rows of the answer share; null for any
 *   other number, and for prices in several currencies.
 */
public data class RangeAxis(
    val slug: String,
    val label: SearchText,
    val min: Double? = null,
    val max: Double? = null,
    val unit: String? = null,
    val core: Boolean = false,
    val order: Int? = null,
    val currency: String? = null,
)

/**
 * How many results one category holds, its descendants' apart.
 *
 * @property category the ids from the root to it joined with `/`.
 * @property count the number.
 */
public data class SectionCount(val category: String, val count: Int)

/**
 * What an answer can be narrowed by.
 *
 * @property groups the features with counted values.
 * @property axes the numeric features.
 * @property approximate whether the counts come from a sample.
 * @property withheld how many filters the server planned and left out: they describe too few of the results.
 * @property sections the categories the results lie in.
 * @property sectionsComplete whether [sections] account for every result; the server names the fullest ones only.
 * @property within the category all this is about, the ids from the root to it joined with `/`; null for all of them.
 */
public data class SearchFacets(
    val groups: List<FacetGroup> = emptyList(),
    val axes: List<RangeAxis> = emptyList(),
    val approximate: Boolean = false,
    val withheld: Int = 0,
    val sections: List<SectionCount> = emptyList(),
    val sectionsComplete: Boolean = false,
    val within: String? = null,
) {
    /**
     * The feature an address name stands for: a short name, or the slug itself. A short name that is also a slug
     * here means that slug, and one claimed by two features means neither.
     */
    public fun slugOf(name: String): String {
        if (groups.any { it.slug == name }) return name
        return groups.filter { it.key == name }.map { it.slug }.distinct().singleOrNull() ?: name
    }
}
