package stapel.categories.catalog

import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.ChildrenPresentation

/** What opening a category shows. */
public enum class BrowseStage {
    /** A grid of its children. */
    Tiles,

    /** The items of the category, with its children as a filter over them. */
    Feed,
}

/** The control a feed offers for the category's children. */
public enum class ChildControl {
    /** No control: there are no children, or browsing skips this level. */
    None,

    /** A segmented choice: the children are values of one axis. */
    Segmented,

    /** A list of subcategories. */
    List,
}

/**
 * What opening [category] shows. Only a root with subcategories opens a second level of tiles, so a person
 * sees at most two levels of tiles before a feed; values are never tiles, they filter the feed of their
 * category. A transparent level takes the stage of [parent].
 */
public fun browseStage(category: Category, parent: Category? = null): BrowseStage = when {
    category.childrenAs == ChildrenPresentation.Transparent -> parent?.let { browseStage(it) } ?: BrowseStage.Feed
    category.isRoot && category.hasSubcategories -> BrowseStage.Tiles
    else -> BrowseStage.Feed
}

/** The control a feed of [category] offers for its children. */
public fun childControl(category: Category): ChildControl = when {
    category.childrenAs == ChildrenPresentation.Transparent || !category.hasChildren -> ChildControl.None
    category.isExpanded || category.childrenAs == ChildrenPresentation.Chips -> ChildControl.Segmented
    else -> ChildControl.List
}

/**
 * The entries of [entries] browsing does not stop at: a transparent level, or a lone subcategory that
 * only wraps the next level. A pointer is never skipped (somebody placed it on purpose), and neither is
 * a category without subcategories: the values of an expanded category filter that category alone.
 */
public fun skippedLevels(entries: List<CategoryEntry>): List<Category> {
    val alone = entries.size == 1
    return entries.filterIsInstance<CategoryEntry.Row>().map { it.category }
        .filter { it.hasSubcategories && (alone || it.childrenAs == ChildrenPresentation.Transparent) }
}

/**
 * [entries] as browsing shows them: each of the [skippedLevels] is replaced, in its place, by its own
 * children. One level is skipped, never two. A level whose children [childrenOf] does not know (null)
 * keeps its own tile, and its neighbours are not affected.
 */
public fun browseEntries(entries: List<CategoryEntry>, childrenOf: (Category) -> List<CategoryEntry>?): List<CategoryEntry> {
    val skipped = skippedLevels(entries).mapTo(HashSet()) { it.id }
    if (skipped.isEmpty()) return entries
    return entries.flatMap { entry ->
        if (entry is CategoryEntry.Row && entry.category.id in skipped) childrenOf(entry.category) ?: listOf(entry) else listOf(entry)
    }
}

/**
 * [path] (root first, the category itself last) as a person walked it: an ancestor browsing skips
 * ([skippedLevels]) is left out, because it was never a stop. The last category always stays.
 *
 * @param entryCounts how many entries (subcategories and pointers) a parent shows, by id; for a parent
 *   that is absent the server's child count stands in.
 */
public fun browsePath(path: List<Category>, entryCounts: Map<Int, Int> = emptyMap()): List<Category> = path.filterIndexed { index, category ->
    val parent = path.getOrNull(index - 1)?.takeIf { it.id == category.parentId }
    val alone = parent != null && (entryCounts[parent.id] ?: parent.childCount) == 1
    index == path.lastIndex || !category.hasSubcategories ||
        !(alone || category.childrenAs == ChildrenPresentation.Transparent)
}

/** The ids of a comma-joined treenode column, in order; anything that is not a number is skipped. */
internal fun parseTreenodeIds(column: String): List<Int> = column.split(',').mapNotNull { it.trim().toIntOrNull() }
