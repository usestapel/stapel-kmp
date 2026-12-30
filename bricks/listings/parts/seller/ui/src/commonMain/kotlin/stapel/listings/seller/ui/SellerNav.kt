package stapel.listings.seller.ui

import androidx.compose.runtime.Composable
import kotlinx.serialization.Serializable
import stapel.listings.ui.ListingsNavIds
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

/** This library's Maven coordinate, the `artifact` of its manifest. */
public const val LISTINGS_SELLER_UI_ARTIFACT: String = "io.github.usestapel:stapel-listings-seller-ui"

/** Ids of what the seller's side contributes to navigation; equal to the web pair's manifest ids. */
public object SellerNavIds {
    /** Writing a listing. */
    public val Compose: DestinationId = DestinationId("listings.compose")

    /** The seller's own listings. */
    public val Mine: DestinationId = DestinationId("listings.mine")
}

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

private val ComposeCodec: PathCodec<ComposeListingRoute> = PathCodec(
    parse = { _, query -> ComposeListingRoute(query["id"]?.firstOrNull()?.ifBlank { null }) },
    format = { r -> RouteAddress(query = r.id?.let { mapOf("id" to listOf(it)) }.orEmpty()) },
)

/**
 * The seller's navigation contribution, equal to the web pair's manifest: `listings.compose` (`/new`, top, members
 * only, order 20) and `listings.mine` (`listings` in the account section, members only, order 10).
 *
 * @param version this library's version (the manifest's `version`).
 * @param compose the form a listing is written in.
 * @param mine the seller's own listings.
 */
public fun listingsSellerNavContribution(
    version: String,
    compose: @Composable ScreenScope.(ComposeListingRoute) -> Unit,
    mine: @Composable ScreenScope.(MyListingsRoute) -> Unit,
): NavContribution = navContribution(LISTINGS_SELLER_UI_ARTIFACT, version) {
    destination<ComposeListingRoute>(
        id = SellerNavIds.Compose.value,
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
    destination<MyListingsRoute>(
        id = SellerNavIds.Mine.value,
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
