package stapel.categories.ui

import androidx.compose.runtime.Composable
import kotlinx.serialization.Serializable
import stapel.navigation.DestinationId
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.Placement
import stapel.navigation.Route
import stapel.navigation.RouteAddress
import stapel.navigation.Surface
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.ScreenScope
import stapel.navigation.compose.navContribution

/** Ids of what this library contributes to navigation; equal to the web pair's manifest ids. */
public object CategoriesNavIds {
    /** The top level of the catalogue. */
    public val Catalog: DestinationId = DestinationId("categories.catalog")

    /** One category. */
    public val Category: DestinationId = DestinationId("categories.category")
}

/** Route of `categories.catalog`. */
@Serializable
public data object CatalogRoute : Route

/**
 * Route of `categories.category`.
 *
 * @property slug the category's address.
 * @property params the parameters of the address: they belong to the feed of the page ([CategoryFeed.params]).
 */
@Serializable
public data class CategoryRoute(val slug: String, val params: Map<String, List<String>> = emptyMap()) : Route

/** Maven coordinates of this library without version (the manifest's `package`). */
public const val CATEGORIES_UI_ARTIFACT: String = "io.github.usestapel:stapel-categories-ui"

private val CategoryCodec: PathCodec<CategoryRoute> = PathCodec(
    parse = { path, query -> path["slug"]?.let { CategoryRoute(it, query) } },
    format = { r -> RouteAddress(path = mapOf("slug" to r.slug), query = r.params) },
)

/**
 * This library's navigation contribution, equal to the web pair's manifest: `categories.catalog` (`/c`,
 * top, public, in the menu, order 5) and `categories.category` (`/c/:slug`, top, public, order 6).
 *
 * @param version this library's version (the manifest's `version`).
 */
public fun categoriesNavContribution(
    version: String,
    catalog: @Composable ScreenScope.(CatalogRoute) -> Unit,
    category: @Composable ScreenScope.(CategoryRoute) -> Unit,
): NavContribution = navContribution(CATEGORIES_UI_ARTIFACT, version) {
    destination<CatalogRoute>(
        id = CategoriesNavIds.Catalog.value,
        path = "/c",
        labelKey = CategoriesStrings.CatalogTitle.key,
        icon = NavIcons.Apps,
        codec = PathCodec.constant(CatalogRoute),
        placement = Placement.Top,
        menuVisibleDefault = true,
        requiresAuth = false,
        surface = Surface.Public,
        order = 5,
        content = catalog,
    )
    destination<CategoryRoute>(
        id = CategoriesNavIds.Category.value,
        path = "/c/:slug",
        labelKey = CategoriesStrings.CategoryTitle.key,
        icon = NavIcons.FolderOpen,
        codec = CategoryCodec,
        placement = Placement.Top,
        menuVisibleDefault = false,
        requiresAuth = false,
        surface = Surface.Public,
        order = 6,
        content = category,
    )
}
