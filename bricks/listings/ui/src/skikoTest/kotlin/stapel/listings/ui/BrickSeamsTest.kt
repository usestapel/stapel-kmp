package stapel.listings.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import stapel.app.di.BrickContext
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.image.StapelImage
import stapel.listings.StapelListings
import stapel.listings.api.ListingsApiClient
import stapel.listings.model.ListingCard
import stapel.listings.presentation.FavouritesIntent
import stapel.listings.presentation.FavouritesState
import stapel.listings.presentation.ListingState
import stapel.listings.ui.di.ListingsBrick
import stapel.listings.ui.internal.listingsScreens
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.runtime.TimeZoneProvider
import stapel.session.SessionState
import stapel.testing.FakeApiTransport
import stapel.ui.PaneMeasure
import stapel.ui.STAPEL_PAGE_CONTENT_TAG
import stapel.wire.WireJson
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

/** What an app gives its listings brick holds for a card on any page of the app. */
@OptIn(ExperimentalTestApi::class)
class BrickSeamsTest {
    private val zone = MutableStateFlow("Asia/Tokyo")
    private val card = ListingCard(7, "Desk lamp", photo = "listing/7", date = PUBLISHED)

    /** The factory of another brick, installed after this one: it stands in front. */
    private class Other(private val next: PresenterFactory) : PresenterFactory {
        override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = next.create(type, context, args)
    }

    private object Nobody : PresenterFactory {
        override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = error("nobody creates ${type.simpleName}")
    }

    /** A page of the app that is not the brick's. */
    private fun ComposeUiTest.page(brick: ListingsBrick, width: Dp = 360.dp, content: @Composable () -> Unit): Stage = Stage(this, width).also { stage ->
        stage.show {
            val scope = rememberCoroutineScope()
            val factory = remember {
                val cache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope, clock = Clock.System))
                val sessions = MutableStateFlow<SessionState>(SessionState.Unauthenticated(null))
                val koin = koinApplication {
                    modules(
                        module {
                            single { StapelListings(ListingsApiClient(FakeApiTransport()), cache, sessions, Clock.System, scope) }
                            single<TimeZoneProvider> { object : TimeZoneProvider { override val timeZoneId = zone } }
                        },
                    )
                }.koin
                Other(brick.presenters(BrickContext(koin, scope), Nobody))
            }
            CompositionLocalProvider(LocalPresenterFactory provides factory, content = content)
        }
    }

    @Test
    fun aCardAnywhereResolvesItsPhotoAndWritesItsDateAsTheBrickDoes() = runComposeUiTest {
        val asked = mutableListOf<String>()
        val stage = page(ListingsBrick(images = { asked += it; StapelImage.link("https://example.org/$it") })) { ListingCardView(card, false, {}, {}) }
        waitForIdle()
        assertTrue("listing/7" in asked)
        assertTrue(!stage.shows("No photo"))
        assertTrue(stage.shows("March 5, 2026"), "the evening of the 4th in UTC is the 5th there")
        zone.value = "America/New_York"
        waitForIdle()
        assertTrue(stage.shows("March 4, 2026"), "it follows the device")
    }

    @Test
    fun aSubtreeMayStillSayOtherwise() = runComposeUiTest {
        val asked = mutableListOf<String>()
        val stage = page(ListingsBrick(images = { asked += it; null })) {
            CompositionLocalProvider(LocalListingsTimeZone provides "UTC", LocalListingsImages provides ListingsImages { null }) { ListingCardView(card, false, {}, {}) }
        }
        waitForIdle()
        assertEquals(emptyList(), asked)
        assertTrue(stage.shows("March 4, 2026"))
    }

    @Test
    fun theScreensOfThePagesAreTheBricks() = runComposeUiTest {
        val mine = object : ListingsScreens by DefaultListingsScreens {
            @Composable
            override fun Favourites(state: FavouritesState, onIntent: (FavouritesIntent) -> Unit, onOpen: (ListingCard) -> Unit, onSignIn: (() -> Unit)?) {
                BasicText("our favourites")
            }
        }
        val stage = page(ListingsBrick(screens = mine)) { listingsScreens().Favourites(FavouritesState(), {}, {}, null) }
        waitForIdle()
        assertTrue(stage.shows("our favourites"))
    }

    /** How wide the favourites are in a window wider than any measure. */
    private fun ComposeUiTest.favouritesWidth(brick: ListingsBrick, subtree: PaneMeasure? = null): Dp {
        page(brick, width = 1600.dp) {
            CompositionLocalProvider(LocalFavouritesMeasure provides subtree) { listingsScreens().Favourites(FavouritesState(), {}, {}, null) }
        }
        waitForIdle()
        return onNodeWithTag(STAPEL_PAGE_CONTENT_TAG).getUnclippedBoundsInRoot().width
    }

    @Test
    fun theFavouritesAreAsWideAsADashboard() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        assertEquals(1200.dp, favouritesWidth(ListingsBrick()))
    }

    @Test
    fun anAppMayGiveTheFavouritesTheWholeWindow() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        assertEquals(1600.dp, favouritesWidth(ListingsBrick(favouritesMeasure = PaneMeasure.Full)))
    }

    @Test
    fun aSubtreeMayHoldTheFavouritesNarrower() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        assertEquals(720.dp, favouritesWidth(ListingsBrick(favouritesMeasure = PaneMeasure.Full), subtree = PaneMeasure.Reading))
    }

    /** How wide a listing's page is in a window wider than any measure. */
    private fun ComposeUiTest.listingWidth(brick: ListingsBrick, subtree: PaneMeasure? = null): Dp {
        page(brick, width = 1600.dp) {
            CompositionLocalProvider(LocalListingMeasure provides subtree) { listingsScreens().Detail(ListingState("7"), {}, ListingSlots()) }
        }
        waitForIdle()
        return onNodeWithTag(STAPEL_PAGE_CONTENT_TAG).getUnclippedBoundsInRoot().width
    }

    @Test
    fun aListingIsAsWideAsADashboard() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        assertEquals(1200.dp, listingWidth(ListingsBrick()))
    }

    @Test
    fun anAppMayGiveAListingTheWholeWindow() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        assertEquals(1600.dp, listingWidth(ListingsBrick(listingMeasure = PaneMeasure.Full)))
    }

    @Test
    fun aSubtreeMayHoldAListingNarrower() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        assertEquals(720.dp, listingWidth(ListingsBrick(listingMeasure = PaneMeasure.Full), subtree = PaneMeasure.Reading))
    }

    @Test
    fun withoutTheBrickTheDefaultsHold() = runComposeUiTest {
        val stage = Stage(this)
        stage.show { CompositionLocalProvider(LocalPresenterFactory provides Nobody) { ListingCardView(card, false, {}, {}) } }
        waitForIdle()
        assertTrue(stage.shows("March 4, 2026"))
    }

    @Test
    fun theViewerCountsInTheHostsPhotos() = runComposeUiTest {
        val turned = mutableListOf<Int>()
        val stage = Stage(this)
        stage.show { ListingPhotosViewer(listOf("opaque", "/media/a.webp", "/media/b.webp"), start = 1, onPhoto = { turned += it }, onClose = {}) }
        waitForIdle()
        assertTrue(stage.viewerShows(1, of = 2), "the photo asked for, not the one after it")
        onNodeWithTag(ListingsTestTags.VIEWER).performTouchInput { swipe(Offset(width * 0.95f, centerY), Offset(width * 0.05f, centerY), durationMillis = 40) }
        waitForIdle()
        assertTrue(stage.viewerShows(2, of = 2))
        assertEquals(2, turned.last())
    }

    @Test
    fun aPhotoThatCannotBeDrawnGivesWayToTheNextOne() = runComposeUiTest {
        val stage = Stage(this)
        stage.show { ListingPhotosViewer(listOf("/media/a.webp", "opaque", "/media/b.webp", "opaque"), start = 1, onPhoto = {}, onClose = {}) }
        waitForIdle()
        assertTrue(stage.viewerShows(2, of = 2))
    }

    @Test
    fun aStartPastTheLastPhotoOpensTheLastOne() = runComposeUiTest {
        val stage = Stage(this)
        stage.show { ListingPhotosViewer(listOf("/media/a.webp", "/media/b.webp", "opaque"), start = 2, onPhoto = {}, onClose = {}) }
        waitForIdle()
        assertTrue(stage.viewerShows(2, of = 2))
    }
}
