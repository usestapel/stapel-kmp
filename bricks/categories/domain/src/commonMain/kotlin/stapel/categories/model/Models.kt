package stapel.categories.model

/** How a category asks for its children to be presented (`children_as`). */
public enum class ChildrenPresentation {
    /** Real subcategories. */
    Tiles,

    /** A partition of one attribute: the children are values of one axis. */
    Chips,

    /** Browsing skips this level: its children are drawn in its place. */
    Transparent,

    /** A presentation this library does not know; treated as [Tiles]. */
    Other,
}

/**
 * One category of the catalogue.
 *
 * @property id the server's id.
 * @property name the name as the server sent it; a translation key when [nameIsKey].
 * @property nameIsKey whether [name] is a translation key.
 * @property slug the address of the category (`/c/:slug`).
 * @property icon the catalogue icon reference, null when none is set.
 * @property carouselIcon the reference of the picture for a featured shelf, null when none is set.
 * @property parentId the parent category, null for a root.
 * @property ancestorIds the ancestors, root first.
 * @property childIds the children a reader can see, in display order.
 * @property childCount how many child rows a reader can see; 0 when the children are values ([expandBy]).
 * @property childrenAs how the children are presented, null when the server says nothing.
 * @property axisLabel the name of the axis the children split on, null when nobody named it.
 * @property expandBy the feature whose values are this category's children, null when they are rows.
 * @property hidden whether the row is deleted or switched off.
 */
public data class Category(
    val id: Int,
    val name: String,
    val nameIsKey: Boolean,
    val slug: String,
    val icon: String? = null,
    val carouselIcon: String? = null,
    val parentId: Int? = null,
    val ancestorIds: List<Int> = emptyList(),
    val childIds: List<Int> = emptyList(),
    val childCount: Int = childIds.size,
    val childrenAs: ChildrenPresentation? = null,
    val axisLabel: String? = null,
    val expandBy: String? = null,
    val hidden: Boolean = false,
) {
    /** True for a top-level category. */
    val isRoot: Boolean get() = parentId == null && ancestorIds.isEmpty()

    /** True when the children are values of one feature ([CategoryEntry.Value]), not categories. */
    val isExpanded: Boolean get() = expandBy != null

    /** True when a reader can see at least one subcategory. The server never counts pointers here. */
    val hasSubcategories: Boolean get() = childCount > 0 && !isExpanded

    /** True when there are children to read: subcategories, or the values of an expanded category. */
    val hasChildren: Boolean get() = hasSubcategories || isExpanded

    /** The ids from the root to this category joined with `/`: the form a search takes a category in. */
    val path: String get() = (ancestorIds + id).joinToString("/")
}

/** One entry among a category's children. */
public sealed interface CategoryEntry {
    /** The text to show; a translation key when [nameIsKey]. */
    public val name: String

    /** Whether [name] is a translation key; a key nobody translated is shown as it is. */
    public val nameIsKey: Boolean

    /** A real subcategory. */
    public data class Row(
        /** The subcategory. */
        val category: Category,
    ) : CategoryEntry {
        /** The category's name. */
        override val name: String get() = category.name

        /** The category's flag. */
        override val nameIsKey: Boolean get() = category.nameIsKey
    }

    /** A pointer: drawn among these children, living elsewhere in the catalogue. */
    public data class Link(
        /** The category it leads to. */
        val target: Category,
    ) : CategoryEntry {
        /** The pointer's own label when it has one, else the target's name. */
        override val name: String get() = target.name

        /** The target's flag. */
        override val nameIsKey: Boolean get() = target.nameIsKey
    }

    /** One value of an expanded branch: no category stands behind it, only a filter on the parent. */
    public data class Value(
        /** The label of the value. */
        override val name: String,
        /** The option code. */
        val value: String,
        /** The `{feature slug: value}` pairs that select this value's items on the parent category. */
        val filter: Map<String, String>,
    ) : CategoryEntry {
        /** Always true: the contract sends a value's label as a key. */
        override val nameIsKey: Boolean get() = true
    }
}

/** A flat shelf of categories. */
public enum class CategoryShelf {
    /** The top level of the catalogue. */
    Roots,

    /** The categories the operator featured. */
    Featured,
}
