package stapel.search.ui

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
import stapel.search.model.SearchQuery

/** Ids of what this library contributes to navigation; equal to the web pair's manifest ids. */
public object SearchNavIds {
    /** The search page. */
    public val Results: DestinationId = DestinationId("search.results")
}

/**
 * Route of `search.results`: a whole search as its address has it.
 *
 * @property address the search as a query string ([SearchQuery.toQueryString]); empty for everything.
 */
@Serializable
public data class SearchRoute(val address: String = "") : Route {
    /** The search. */
    val query: SearchQuery get() = SearchQuery.parse(address)

    /** Builders. */
    public companion object {
        /** The route that shows [query]. */
        public fun of(query: SearchQuery): SearchRoute = SearchRoute(query.toQueryString())
    }
}

/** Maven coordinates of this library without version (the manifest's `package`). */
public const val SEARCH_UI_ARTIFACT: String = "io.github.usestapel:stapel-search-ui"

private val SearchCodec: PathCodec<SearchRoute> = PathCodec(
    parse = { _, query -> SearchRoute.of(SearchQuery.fromParams(query.flatMap { (name, values) -> values.map { name to it } })) },
    format = { route -> RouteAddress(query = route.query.toParams().groupBy({ it.first }, { it.second })) },
)

/**
 * This library's navigation contribution: `search.results` (`/s`, top, public, order 10), equal to the web
 * pair's manifest entry; every part of a search is in the address, under the web's names.
 *
 * @param version this library's version (the manifest's `version`).
 */
public fun searchNavContribution(
    version: String,
    results: @Composable ScreenScope.(SearchRoute) -> Unit,
): NavContribution = navContribution(SEARCH_UI_ARTIFACT, version) {
    destination<SearchRoute>(
        id = SearchNavIds.Results.value,
        path = "/s",
        labelKey = SearchStrings.Title.key,
        icon = NavIcons.Search,
        codec = SearchCodec,
        placement = Placement.Top,
        menuVisibleDefault = false,
        requiresAuth = false,
        surface = Surface.Public,
        order = 10,
        content = results,
    )
}
