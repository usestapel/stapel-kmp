package stapel.categories.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.presentation.CategoryIntent
import stapel.categories.presentation.CategoryState
import stapel.categories.presentation.ShelfIntent
import stapel.categories.presentation.ShelfState
import stapel.image.StapelImage
import stapel.navigation.Route
import stapel.ui.PaneMeasure

/**
 * What a category page asks its host to list, and what the page does for the feed.
 *
 * @property category the category: its [Category.id], its [Category.slug], and in [Category.path] the ids from the
 *   root to it, the form a search takes a category in.
 * @property selected the value picked among the category's children, null for all items.
 * @property params what the page's address (`/c/:slug?…`) says beside the category: the feed's own, as [onParams] got it.
 * @property onParams keeps the feed's parameters in the page's address, so they survive a reload and travel with a
 *   link; [params] has them then. Ignored while another screen is on top: a feed that is shown again hands over again.
 * @property unselect takes [selected] off, for a feed that lets a person remove it.
 * @property open opens a page of the app: an item of the feed.
 */
public data class CategoryFeed(
    val category: Category,
    val selected: CategoryEntry.Value?,
    val params: List<Pair<String, String>> = emptyList(),
    val onParams: (List<Pair<String, String>>) -> Unit = {},
    val unselect: () -> Unit = {},
    val open: (Route) -> Unit = {},
)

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
    /** [CatalogScreen], as wide as [LocalCategoriesMeasure] or `di.CategoriesBrick` lets it grow, with what the brick puts under the tiles. */
    @Composable
    override fun Catalog(state: ShelfState, onIntent: (ShelfIntent) -> Unit, onOpen: (Category) -> Unit) {
        val pages = LocalBrickPages.current
        CatalogScreen(state, onIntent, onOpen, measure = LocalCategoriesMeasure.current ?: pages.measure, below = pages.belowCatalog)
    }

    /** [CategoryScreen], as wide as [LocalCategoriesMeasure] or `di.CategoriesBrick` lets it grow, with what the brick puts under the tiles. */
    @Composable
    override fun Category(
        state: CategoryState,
        onIntent: (CategoryIntent) -> Unit,
        onOpen: (Category) -> Unit,
        onCatalog: () -> Unit,
        feed: CategoryFeedSlot?,
    ) {
        val pages = LocalBrickPages.current
        CategoryScreen(state, onIntent, onOpen, onCatalog, feed, measure = LocalCategoriesMeasure.current ?: pages.measure, below = pages.belowCategory)
    }
}

/** The screen table the bindings draw through; [DefaultCategoriesScreens] unless a project provides its own. */
public val LocalCategoriesScreens: ProvidableCompositionLocal<CategoriesScreens> = staticCompositionLocalOf { DefaultCategoriesScreens }

/**
 * How wide the default pages of a subtree may grow; null (the default) leaves it to what `di.CategoriesBrick` was
 * given, [PaneMeasure.Reading] without the brick.
 */
public val LocalCategoriesMeasure: ProvidableCompositionLocal<PaneMeasure?> = staticCompositionLocalOf { null }

/** What `di.CategoriesBrick` was told about its own pages; [LocalCategoriesMeasure] of a subtree stands over [measure]. */
internal class BrickPages(
    val measure: PaneMeasure = PaneMeasure.Reading,
    val minTileWidth: Dp = TileMinWidth,
    val belowCatalog: (@Composable () -> Unit)? = null,
    val belowCategory: (@Composable (Category) -> Unit)? = null,
)

/** The [BrickPages] on the brick's pages, the defaults elsewhere. */
internal val LocalBrickPages = staticCompositionLocalOf { BrickPages() }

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
}
