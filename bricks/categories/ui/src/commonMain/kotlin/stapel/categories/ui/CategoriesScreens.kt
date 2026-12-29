package stapel.categories.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.presentation.CategoryIntent
import stapel.categories.presentation.CategoryState
import stapel.categories.presentation.ShelfIntent
import stapel.categories.presentation.ShelfState
import stapel.image.StapelImage

/**
 * What a category page asks its host to list.
 *
 * @property category the category.
 * @property selected the value picked among the category's children, null for all items.
 */
public data class CategoryFeed(val category: Category, val selected: CategoryEntry.Value?)

/** Draws the items of a category: the host's search feed (this library knows no items). */
public fun interface CategoryFeedSlot {
    /** Draws [feed]; it scrolls itself. */
    @Composable
    public fun Feed(feed: CategoryFeed)
}

/**
 * Turns a category's icon reference into a picture. The reference is opaque: what it means is the
 * deployment's media layout. The default draws addresses and drops every other reference.
 */
public fun interface CategoryImages {
    /** The picture of [reference], or null to draw the tile without one. */
    public fun image(reference: String): StapelImage?

    /** Defaults. */
    public companion object {
        /** Draws `http(s)://` and host-relative addresses only. */
        public val Addresses: CategoryImages = CategoryImages { reference ->
            reference.takeIf { it.startsWith("https://") || it.startsWith("http://") || it.startsWith("/") }?.let { StapelImage.link(it, aspect = 1.0) }
        }
    }
}

/** The category pictures of the subtree ([CategoryImages.Addresses] unless a host provides its own). */
public val LocalCategoryImages: ProvidableCompositionLocal<CategoryImages> = staticCompositionLocalOf { CategoryImages.Addresses }

/**
 * The screen table: every catalogue screen as a stateless composable of its presenter's state and
 * callbacks. A project replaces one by delegation:
 * `object MyScreens : CategoriesScreens by DefaultCategoriesScreens { … }`.
 */
@Stable
public interface CategoriesScreens {
    /** The top level of the catalogue. */
    @Composable
    public fun Catalog(state: ShelfState, onIntent: (ShelfIntent) -> Unit, onOpen: (Category) -> Unit)

    /**
     * One category: a second level of tiles, or the host's feed under the path and the filter.
     *
     * @param feed the host's items; null when the host lists none.
     * @param onCatalog opens the top level.
     */
    @Composable
    public fun Category(
        state: CategoryState,
        onIntent: (CategoryIntent) -> Unit,
        onOpen: (Category) -> Unit,
        onCatalog: () -> Unit,
        feed: CategoryFeedSlot?,
    )
}

/** This library's screens. */
public object DefaultCategoriesScreens : CategoriesScreens {
    /** [CatalogScreen]. */
    @Composable
    override fun Catalog(state: ShelfState, onIntent: (ShelfIntent) -> Unit, onOpen: (Category) -> Unit) {
        CatalogScreen(state, onIntent, onOpen)
    }

    /** [CategoryScreen]. */
    @Composable
    override fun Category(
        state: CategoryState,
        onIntent: (CategoryIntent) -> Unit,
        onOpen: (Category) -> Unit,
        onCatalog: () -> Unit,
        feed: CategoryFeedSlot?,
    ) {
        CategoryScreen(state, onIntent, onOpen, onCatalog, feed)
    }
}

/** The screen table the bindings draw through; [DefaultCategoriesScreens] unless a project provides its own. */
public val LocalCategoriesScreens: ProvidableCompositionLocal<CategoriesScreens> = staticCompositionLocalOf { DefaultCategoriesScreens }

/** Stable test tags of the default screens. */
public object CategoriesTestTags {
    /** The top-level screen root. */
    public const val CATALOG: String = "categories.catalog"

    /** The category page root. */
    public const val CATEGORY: String = "categories.category"

    /** The filter row over a feed. */
    public const val FILTER: String = "categories.category.filter"

    /** A failed read. */
    public const val ERROR: String = "categories.error"

    /** The way back to the catalogue from an address with no category. */
    public const val BACK_TO_CATALOG: String = "categories.category.back_to_catalog"

    /** The tile or filter choice of the category at the address [slug]. */
    public fun entry(slug: String): String = "categories.entry.$slug"

    /** The filter choice of the value [code]. */
    public fun value(code: String): String = "categories.value.$code"

    /** The filter choice that shows everything. */
    public const val ALL: String = "categories.value"

    /** The root of the picker. */
    public const val PICKER: String = "categories.picker"

    /** Names the category the picker holds. */
    public const val PICKED: String = "categories.picker.picked"

    /** Back to the top level of the picker. */
    public const val PICKER_TOP: String = "categories.picker.top"

    /** The step [slug] of the picker's path. */
    public fun pickerStep(slug: String): String = "categories.picker.step.$slug"

    /** The row of the category [slug] in the picker. */
    public fun pickerRow(slug: String): String = "categories.picker.row.$slug"
}
