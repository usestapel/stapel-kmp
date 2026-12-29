package stapel.listings.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.listings.StapelListings
import stapel.listings.api.ListingsApiClient
import stapel.listings.api.model.FavoriteToggleResponse
import stapel.listings.api.model.ListingDetail
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.api.model.ListingStock
import stapel.listings.api.model.ListingStockSource
import stapel.listings.api.model.PaginatedListingCardList
import stapel.listings.model.ListingCard
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.NavIcons
import stapel.navigation.NavPolicy
import stapel.navigation.Navigator
import stapel.navigation.PathCodec
import stapel.navigation.Route
import stapel.navigation.StapelNavigator
import stapel.navigation.Surface
import stapel.navigation.WidthClass
import stapel.navigation.compose.StapelNavHost
import stapel.navigation.compose.navContribution
import stapel.navigation.compose.rememberStapelNavigator
import stapel.result.TransportFailure
import stapel.session.SessionState
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import stapel.wire.Decimal
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import stapel.listings.api.model.ListingCard as ApiCard

private const val DETAIL = "listings_api_v1_listings_retrieve"
private const val SAVE = "listings_api_v1_listings_favorite_create"
private const val UNSAVE = "listings_api_v1_listings_unfavorite_create"
private const val SAVED = "listings_api_v1_listings_my_favorites_list"

@Serializable
private data object ShelfRoute : Route

/** The pages over the real presenters, in a real navigation host beside a list of the host's own. */
@OptIn(ExperimentalTestApi::class)
class PagesTest {
    private val saved = mutableSetOf(8)
    private val api = FakeApiTransport().apply {
        fun id(path: List<String>) = path.first().toInt()
        on(DETAIL) { call -> FakeAnswer.Value(detail(id(call.pathParams))) }
        on(SAVE) { call -> id(call.pathParams).let { saved += it; FakeAnswer.Value(FavoriteToggleResponse(true, it)) } }
        on(UNSAVE) { call -> id(call.pathParams).let { saved -= it; FakeAnswer.Value(FavoriteToggleResponse(false, it)) } }
        on(SAVED) { FakeAnswer.Value(PaginatedListingCardList(saved.map(::row), null, null, false, false, saved.size)) }
    }

    /** The app's main dispatcher as the runtime provides it: on iOS the test occupies the main thread, so it has to be `immediate`. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessions = MutableStateFlow<SessionState>(SessionState.Authenticated(1, "u1"))
    private val cache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope, clock = Clock.System))
    private val listings = StapelListings(ListingsApiClient(api), cache, sessions, Clock.System, scope)
    private val store = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }
    private lateinit var navigator: StapelNavigator
    private var signIns = 0

    /** What the listing's page does for a heart pressed by nobody, with the page's own navigator. */
    private var signIn: (Navigator) -> Unit = { signIns++ }

    private fun detail(id: Int) = ListingDetail(
        id = id, owner = "seller-1", categoryId = "12", title = "Listing $id", description = "Works.", price = Decimal("45.00"), currency = "EUR",
        images = emptyList(), locationLabel = "Riverside", geoPrecisionKm = 1.0, features = emptyList(), featuresTitle = emptyList(),
        featuresBadges = emptyList(), featuresSearch = JsonNull, status = ListingStatusEnum.Published, stock = ListingStock(true, null, ListingStockSource.known.first()),
        publishedAt = PUBLISHED, createdAt = PUBLISHED, updatedAt = PUBLISHED, isFavorited = id in saved, viewed = false, viewCount = 3,
    )

    private fun row(id: Int) = ApiCard(
        id = id, title = "Saved $id", price = Decimal("10.00"), currency = "EUR", images = emptyList(), featuresTitle = emptyList(),
        featuresBadges = emptyList(), geoPrecisionKm = 1.0, status = ListingStatusEnum.Published, isFavorited = true, viewed = false, viewCount = 0,
    )

    /** A list the host reads itself. */
    private val shelf = navContribution("test:shelf", "0") {
        destination<ShelfRoute>(
            id = "test.shelf", path = "/shelf", labelKey = "test.shelf", icon = NavIcons.Apps, codec = PathCodec.constant(ShelfRoute),
            menuVisibleDefault = true, requiresAuth = false, surface = Surface.Public,
        ) {
            val cards = remember { listOf(ListingCard(7, "On the shelf", favourite = false)) }
            ProvideListingsPresenters(listings) {
                val hearts = rememberListingHearts(cards, onSignInRequired = { signIns++ })
                Column { for (card in cards) ListingCardView(card, hearts.saved(card), { hearts.toggle(card) }, { navigator.navigate(ListingRoute.of(card.id)) }) }
            }
        }
    }

    private suspend fun ComposeUiTest.host(auth: NavAuthState = NavAuthState.Member) {
        if (auth == NavAuthState.Anonymous) sessions.value = SessionState.Unauthenticated(null)
        cache.setAccount((sessions.value as? SessionState.Authenticated)?.accountId)
        val pages = listingsNavContribution(
            "0",
            detail = { route -> ListingPage(listings, route, onSignInRequired = { signIn(navigator) }) },
            favourites = { FavouritesPage(listings, onSignInRequired = { signIns++ }) },
        )
        val contributions = listOf(pages, shelf)
        val source = MutableStateFlow(auth)
        setContent {
            val strings = remember { StapelStrings { initialLocale = "en"; register(CoreUiBundle); register(ListingsUiBundle) } }
            CompositionLocalProvider(LocalViewModelStoreOwner provides store) {
                StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = stapelLayout(StapelDefaultTokens, 390.dp, platformTouchFloor = 48.dp)) {
                    navigator = rememberStapelNavigator(contributions, NavPolicy(home = stapel.navigation.DestinationId("test.shelf"), signIn = null), NavAuthSource { source })
                    Box(Modifier.size(390.dp, 760.dp)) {
                        StapelNavHost(
                            navigator, contributions,
                            unavailable = { _, _ -> BasicText("unavailable") }, waiting = { BasicText("waiting") },
                            width = WidthClass.Phone, windowWidth = 390.dp,
                        )
                    }
                }
            }
        }
        awaitUntil { exists(hasText("On the shelf")) }
    }

    private fun ComposeUiTest.exists(matcher: androidx.compose.ui.test.SemanticsMatcher) = onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.full(tag: String) = exists(hasTestTag(tag) and hasContentDescription("Remove from favourites"))

    @Test
    fun theCardThePageAndTheFavouritesAgree() = runComposeUiTest {
        host()
        onNodeWithTag(ListingsTestTags.heart(7)).performClick()
        awaitUntil { full(ListingsTestTags.heart(7)) && 7 in saved }
        onNodeWithTag(ListingsTestTags.card(7)).performClick()
        awaitUntil { exists(hasText("Listing 7")) }
        assertTrue(full(ListingsTestTags.HEART))
        navigator.navigate(FavouritesRoute)
        awaitUntil { exists(hasText("Saved 7")) && exists(hasText("Saved 8")) }
        onNodeWithTag(ListingsTestTags.heart(7)).performClick()
        awaitUntil { !exists(hasText("Saved 7")) && 7 !in saved }
        navigator.back()
        awaitUntil { exists(hasText("Listing 7")) }
        assertTrue(!full(ListingsTestTags.HEART))
    }

    @Test
    fun aSavedListingOpensFromTheFavourites() = runComposeUiTest {
        host()
        navigator.navigate(FavouritesRoute)
        awaitUntil { exists(hasTestTag(ListingsTestTags.card(8))) }
        onNodeWithTag(ListingsTestTags.card(8)).performClick()
        awaitUntil { exists(hasText("Listing 8")) }
        assertEquals(ListingRoute("8"), navigator.state.value.top?.route)
    }

    @Test
    fun withoutASessionAListingIsReadAndAHeartAsksForTheSignIn() = runComposeUiTest {
        host(NavAuthState.Anonymous)
        onNodeWithTag(ListingsTestTags.heart(7)).performClick()
        awaitUntil { signIns == 1 }
        onNodeWithTag(ListingsTestTags.card(7)).performClick()
        awaitUntil { exists(hasText("Listing 7")) }
        onNodeWithTag(ListingsTestTags.HEART).performScrollTo().performClick()
        awaitUntil { signIns == 2 }
        assertTrue(!full(ListingsTestTags.HEART))
        assertEquals(0, api.calls.count { it.first == SAVE }, "nothing is asked in nobody's name")
    }

    @Test
    fun aHeartRefusedAfterThePageWasLeftOpensNoSignInOverTheNextOne() = runComposeUiTest {
        host()
        api.on(SAVE) { FakeAnswer.Failure(TransportFailure.Unauthenticated(null)) }
        signIn = { it.navigate(ListingRoute("sign-in")) }
        navigator.navigate(ListingRoute("7"))
        awaitUntil { exists(hasText("Listing 7")) }
        onNodeWithTag(ListingsTestTags.HEART).performScrollTo().performClick()
        awaitUntil { api.calls.any { it.first == SAVE } }
        navigator.navigate(FavouritesRoute)
        // Only now it is known that nobody follows, and the page, still drawn, is told to ask for the sign-in.
        sessions.value = SessionState.Unauthenticated(null)
        awaitIdle()
        assertEquals(FavouritesRoute, navigator.state.value.top?.route)
    }

    @Test
    fun aHeartPressedByNobodyOpensTheSignInOverItsPage() = runComposeUiTest {
        host(NavAuthState.Anonymous)
        signIn = { it.navigate(ListingRoute("sign-in")) }
        navigator.navigate(ListingRoute("7"))
        awaitUntil { exists(hasText("Listing 7")) }
        onNodeWithTag(ListingsTestTags.HEART).performScrollTo().performClick()
        awaitUntil { navigator.state.value.top?.route == ListingRoute("sign-in") }
    }

    @Test
    fun anAddressThatIsNoListingSaysSo() = runComposeUiTest {
        host()
        navigator.navigate(ListingRoute("lamp"))
        awaitUntil { exists(hasTestTag(ListingsTestTags.ABSENT)) }
        assertEquals(0, api.calls.count { it.first == DETAIL })
    }
}
