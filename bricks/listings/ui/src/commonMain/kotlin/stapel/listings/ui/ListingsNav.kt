package stapel.listings.ui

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
public object ListingsNavIds {
    /** One listing. */
    public val Detail: DestinationId = DestinationId("listings.detail")

    /** The listings the reader saved. */
    public val Favourites: DestinationId = DestinationId("listings.favorites")

    /** The account section, a container root of the navigation: the favourites hang from it. */
    public val AccountRoot: DestinationId = DestinationId("account.root")
}

/**
 * Route of `listings.detail`.
 *
 * @property id the listing's id as the address spells it; an address can say anything.
 */
@Serializable
public data class ListingRoute(val id: String) : Route {
    /** Builders. */
    public companion object {
        /** The route of the listing [id]. */
        public fun of(id: Int): ListingRoute = ListingRoute(id.toString())
    }
}

/** Route of `listings.favorites`. */
@Serializable
public data object FavouritesRoute : Route

/** Maven coordinates of this library without version (the manifest's `package`). */
public const val LISTINGS_UI_ARTIFACT: String = "io.github.usestapel:stapel-listings-ui"

/** `<id>-<words>`: a shared address may say in words what it leads to. The id alone names the listing. */
private val WITH_WORDS = Regex("(\\d+)-.*")

private val ListingCodec: PathCodec<ListingRoute> = PathCodec(
    parse = { path, _ -> path["id"]?.let { ListingRoute(WITH_WORDS.matchEntire(it)?.groupValues?.get(1) ?: it) } },
    format = { r -> RouteAddress(path = mapOf("id" to r.id)) },
)

/**
 * This library's navigation contribution, equal to the web pair's manifest: `listings.detail` (`/l/:id`, top,
 * public, order 10; `/l/<id>-<words>` opens the same listing) and `listings.favorites` (`favorites` in the account section, members only, order 20).
 *
 * @param version this library's version (the manifest's `version`).
 */
public fun listingsNavContribution(
    version: String,
    detail: @Composable ScreenScope.(ListingRoute) -> Unit,
    favourites: @Composable ScreenScope.(FavouritesRoute) -> Unit,
): NavContribution = navContribution(LISTINGS_UI_ARTIFACT, version) {
    destination<ListingRoute>(
        id = ListingsNavIds.Detail.value,
        path = "/l/:id",
        labelKey = ListingsStrings.NavDetail.key,
        icon = NavIcons.Tag,
        codec = ListingCodec,
        placement = Placement.Top,
        menuVisibleDefault = false,
        requiresAuth = false,
        surface = Surface.Public,
        order = 10,
        content = detail,
    )
    destination<FavouritesRoute>(
        id = ListingsNavIds.Favourites.value,
        path = "favorites",
        labelKey = ListingsStrings.NavFavourites.key,
        icon = NavIcons.Heart,
        codec = PathCodec.constant(FavouritesRoute),
        placement = Placement.Submenu(ListingsNavIds.AccountRoot),
        menuVisibleDefault = true,
        requiresAuth = true,
        surface = Surface.Member,
        order = 20,
        content = favourites,
    )
}
