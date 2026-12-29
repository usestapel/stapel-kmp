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

    /** Writing a listing. */
    public val Compose: DestinationId = DestinationId("listings.compose")

    /** The seller's own listings. */
    public val Mine: DestinationId = DestinationId("listings.mine")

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

/**
 * Route of `listings.compose`.
 *
 * @property id the listing to edit, as the address spells it (`/new?id=7`); null writes a new one.
 */
@Serializable
public data class ComposeListingRoute(val id: String? = null) : Route {
    /** Builders. */
    public companion object {
        /** The route that opens the listing [id] in the form. */
        public fun of(id: Int): ComposeListingRoute = ComposeListingRoute(id.toString())
    }
}

/** Route of `listings.mine`. */
@Serializable
public data object MyListingsRoute : Route

/** Maven coordinates of this library without version (the manifest's `package`). */
public const val LISTINGS_UI_ARTIFACT: String = "io.github.usestapel:stapel-listings-ui"

private val ListingCodec: PathCodec<ListingRoute> = PathCodec(
    parse = { path, _ -> path["id"]?.let(::ListingRoute) },
    format = { r -> RouteAddress(path = mapOf("id" to r.id)) },
)

private val ComposeCodec: PathCodec<ComposeListingRoute> = PathCodec(
    parse = { _, query -> ComposeListingRoute(query["id"]?.firstOrNull()?.ifBlank { null }) },
    format = { r -> RouteAddress(query = r.id?.let { mapOf("id" to listOf(it)) }.orEmpty()) },
)

/**
 * This library's navigation contribution, equal to the web pair's manifest: `listings.detail` (`/l/:id`, top,
 * public, order 10), `listings.favorites` (`favorites` in the account section, members only, order 20) and the
 * seller's two: `listings.compose` (`/new`, top, members only, order 20) and `listings.mine` (`listings` in the
 * account section, members only, order 10).
 *
 * @param version this library's version (the manifest's `version`).
 * @param compose the form a listing is written in; null for an app nobody sells in.
 * @param mine the seller's own listings; null for an app nobody sells in.
 */
public fun listingsNavContribution(
    version: String,
    detail: @Composable ScreenScope.(ListingRoute) -> Unit,
    favourites: @Composable ScreenScope.(FavouritesRoute) -> Unit,
    compose: (@Composable ScreenScope.(ComposeListingRoute) -> Unit)? = null,
    mine: (@Composable ScreenScope.(MyListingsRoute) -> Unit)? = null,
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
    if (compose != null) {
        destination<ComposeListingRoute>(
            id = ListingsNavIds.Compose.value,
            path = "/new",
            labelKey = SellerStrings.NavCompose.key,
            icon = NavIcons.Plus,
            codec = ComposeCodec,
            placement = Placement.Top,
            menuVisibleDefault = true,
            requiresAuth = true,
            surface = Surface.Member,
            order = 20,
            shortLabelKey = SellerStrings.NavComposeShort.key,
            content = compose,
        )
    }
    if (mine != null) {
        destination<MyListingsRoute>(
            id = ListingsNavIds.Mine.value,
            path = "listings",
            labelKey = SellerStrings.NavMine.key,
            icon = NavIcons.Profile,
            codec = PathCodec.constant(MyListingsRoute),
            placement = Placement.Submenu(ListingsNavIds.AccountRoot),
            menuVisibleDefault = true,
            requiresAuth = true,
            surface = Surface.Member,
            order = 10,
            shortLabelKey = SellerStrings.NavMineShort.key,
            content = mine,
        )
    }
}
