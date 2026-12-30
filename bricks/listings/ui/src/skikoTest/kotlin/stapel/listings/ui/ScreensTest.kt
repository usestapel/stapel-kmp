package stapel.listings.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.listings.error.ListingsError
import stapel.listings.model.ListingAbsence
import stapel.listings.model.ListingCard
import stapel.listings.model.ListingParameter
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.listings.model.ListingText
import stapel.listings.model.ParameterValue
import stapel.listings.presentation.FavouritesIntent
import stapel.listings.presentation.FavouritesState
import stapel.listings.presentation.ListingIntent
import stapel.listings.presentation.ListingState
import stapel.mvi.paging.AppendStatus
import stapel.mvi.paging.PagingState
import stapel.result.TransportFailure
import stapel.result.state.Freshness
import stapel.result.state.Resource
import stapel.runtime.Untracked
import stapel.ui.StapelInput
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.LocalStapelBottomChromeInset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The default screens under both skins and locales: what they draw, emit and record. */
@OptIn(ExperimentalTestApi::class)
class ScreensTest {
    private val offline = ListingsError.of(TransportFailure.Offline("test"))
    private val intents = mutableListOf<ListingIntent>()
    private val listIntents = mutableListOf<FavouritesIntent>()

    private val contact = ListingContactSlot {
        listOf(
            ButtonSpec("Write", {}, testTag = "write", event = Untracked("the test's")),
            ButtonSpec("Show phone", {}, testTag = "phone", event = Untracked("the test's")),
        )
    }

    private fun card(id: Int, favourite: Boolean? = true, status: ListingStatus = ListingStatus.Published) =
        ListingCard(id, "Item $id", ListingPrice("1200", "EUR"), "/media/$id.webp", "Riverside", PUBLISHED, status, favourite)

    private fun ComposeUiTest.detail(state: ListingState, slots: ListingSlots = ListingSlots(), stage: Stage = Stage(this)): (ListingState) -> Unit {
        var shown by mutableStateOf(state)
        stage.show { ListingScreen(shown, { intents += it }, slots) }
        waitForIdle()
        return { shown = it; waitForIdle() }
    }

    private fun ready(listing: stapel.listings.model.Listing = listing()) = ListingState("7", listing, loading = false)

    private fun saved(ids: List<Int>, append: AppendStatus = AppendStatus.EndReached, freshness: Freshness = Freshness.network(0)) =
        FavouritesState(PagingState(Resource.Ready(ids.map { card(it) }, freshness), append))

    private fun ComposeUiTest.favourites(state: FavouritesState, onOpen: (ListingCard) -> Unit = {}, onSignIn: (() -> Unit)? = {}, stage: Stage = Stage(this)): Stage {
        stage.show { FavouritesScreen(state, { listIntents += it }, onOpen, onSignIn) }
        waitForIdle()
        return stage
    }

    @Test
    fun aCardSaysWhatIsOfferedAndItsHeartIsAButtonOfItsOwn() = runComposeUiTest {
        val stage = Stage(this)
        var heart by mutableStateOf(false)
        var opened = 0
        stage.show { ListingCardView(card(1), heart, { heart = !heart }, { opened++ }) }
        stage.eachVariant { variant ->
            for (text in listOf("Item 1", "1\u202F200\u00A0€", "Riverside", if (stage.locale == "ru") "4 марта 2026" else "March 4, 2026")) assertTrue(stage.shows(text), "$variant $text")
        }
        onNode(hasContentDescription("Save to favourites")).assertIsDisplayed()
        stage.tap(ListingsTestTags.heart(1))
        assertEquals(0, opened, "the heart does not open the card")
        assertTrue(heart)
        onNode(hasContentDescription("Remove from favourites")).assertIsDisplayed()
        stage.tap(ListingsTestTags.card(1))
        assertEquals(1, opened)
        assertEquals(
            listOf("listings.favourite.toggled" to mapOf("id" to "1", "saved" to "true"), "listings.card.opened" to mapOf("id" to "1")),
            stage.recorder.tracked.toList(),
        )
    }

    @Test
    fun aHeartCanBeHitWithAMouseToo() = runComposeUiTest {
        val stage = Stage(this, input = StapelInput.Pointer)
        var pressed = 0
        stage.show { ListingCardView(card(1), saved = false, onFavourite = { pressed++ }, onOpen = {}) }
        stage.tap(ListingsTestTags.heart(1))
        assertEquals(1, pressed, "a layout for a pointer has no smallest touch target")
    }

    @Test
    fun aCardNamesWhatIsMissingAndInventsNothing() = runComposeUiTest {
        val stage = Stage(this)
        stage.show { ListingCardView(ListingCard(1, status = ListingStatus.Sold), saved = false, onFavourite = null, onOpen = null) }
        waitForIdle()
        for (text in listOf("Untitled listing", "Price not specified", "No photo", "Sold")) assertTrue(stage.shows(text), text)
        assertFalse(stage.exists(ListingsTestTags.heart(1)))
        assertTrue(onAllNodes(hasClickAction()).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theListingIsShownWithTheHostsBlocks() = runComposeUiTest {
        val stage = Stage(this)
        val opened = mutableListOf<String>()
        val slots = ListingSlots(
            trail = { id -> listOf(ListingCrumb("3", "Home"), ListingCrumb(id, "Lamps")) },
            onCategory = { opened += it.id },
            seller = { Box(Modifier.fillMaxWidth().height(40.dp).testTag("seller ${it.sellerId}")) },
            similar = { Box(Modifier.fillMaxWidth().height(40.dp).testTag("similar")) },
            onShare = { opened += "share ${it.id}" },
            onReport = { opened += "report ${it.id}" },
        )
        detail(ready(), slots, stage)
        stage.eachVariant { variant ->
            val ru = stage.locale == "ru"
            for (text in listOf("Desk lamp", if (ru) "1\u202F250,50\u00A0€" else "1\u202F250.50\u00A0€", "Riverside", "Works as it should.", if (ru) "Опубликовано 4 марта 2026" else "Published March 4, 2026", if (ru) "Просмотры: 12" else "Views: 12")) {
                assertTrue(stage.shows(text), "$variant $text")
            }
            assertTrue(stage.exists("seller seller-1") && stage.exists("similar"), variant)
        }
        onNodeWithTag(ListingsTestTags.crumb("12")).performScrollTo().performClick()
        onNodeWithTag(ListingsTestTags.SHARE).performScrollTo().performClick()
        onNodeWithTag(ListingsTestTags.REPORT).performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf("12", "share 7", "report 7"), opened)
        assertEquals(listOf("listings.category.opened", "listings.share.pressed", "listings.report.pressed"), stage.recorder.tracked.map { it.first })
    }

    @Test
    fun aDateIsWrittenInTheReadersTimeZone() = runComposeUiTest {
        val stage = Stage(this)
        stage.show { CompositionLocalProvider(LocalListingsTimeZone provides "Asia/Tokyo") { ListingScreen(ready(), {}, ListingSlots()) } }
        waitForIdle()
        assertTrue(stage.shows("Published March 5, 2026"))
    }

    @Test
    fun theHeartOfThePageAsksAndSaysWhyItWentBack() = runComposeUiTest {
        val stage = Stage(this)
        val set = detail(ready(), stage = stage)
        onNodeWithTag(ListingsTestTags.HEART).performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf<ListingIntent>(ListingIntent.ToggleFavourite), intents)
        set(ready().copy(favourite = true))
        onNode(hasContentDescription("Remove from favourites")).assertExists()
        assertFalse(stage.exists(ListingsTestTags.FAVOURITE_ERROR))
        set(ready().copy(favouriteError = offline))
        assertTrue(stage.exists(ListingsTestTags.FAVOURITE_ERROR))
        assertTrue(stage.shows("Desk lamp"), "the listing stays")
    }

    @Test
    fun aListingOffTheBoardSaysSoAndOffersNoContact() = runComposeUiTest {
        val stage = Stage(this)
        val slots = ListingSlots(contact = contact, onShare = {})
        val set = detail(ready(), slots, stage)
        assertTrue(stage.exists("write"))
        assertFalse(stage.exists(ListingsTestTags.STATUS))
        for ((status, name) in listOf(ListingStatus.Archived to "Archived", ListingStatus.Blocked to "Taken down", ListingStatus.Sold to "Sold")) {
            set(ready(listing().copy(status = status)))
            assertTrue(stage.shows(name) && stage.shows("This listing is no longer published"), name)
            assertFalse(stage.exists("write"), name)
            assertFalse(stage.exists(ListingsTestTags.SHARE), name)
        }
        set(ready(listing().copy(status = ListingStatus.Other)))
        assertTrue(stage.exists("write"), "a status nobody knows is no reason to hide the seller")
    }

    @Test
    fun anAbsentListingIsExplainedAndNotRetried() = runComposeUiTest {
        val stage = Stage(this)
        val set = detail(ListingState("7", loading = false, absence = ListingAbsence.Removed), stage = stage)
        val texts = mapOf(
            ListingAbsence.Removed to "This listing was removed",
            ListingAbsence.Withdrawn to "This listing is no longer published",
            ListingAbsence.Unknown to "There is no listing at this address",
        )
        for ((absence, text) in texts) {
            set(ListingState("7", loading = false, absence = absence))
            assertTrue(stage.shows(text), text)
            assertTrue(stage.exists(ListingsTestTags.ABSENT))
            assertFalse(stage.exists(ListingsTestTags.ERROR) || stage.shows("Retry"), text)
        }
    }

    @Test
    fun aFailedReadIsRetriedAndAHeldListingStays() = runComposeUiTest {
        val stage = Stage(this)
        val set = detail(ListingState("7"), stage = stage)
        onNode(hasContentDescription("Loading the listing…")).assertExists()
        set(ListingState("7", loading = false, error = offline))
        onNode(hasClickAction() and hasAnyAncestor(hasTestTag(ListingsTestTags.ERROR))).performClick()
        set(ready().copy(error = offline))
        assertFalse(stage.exists(ListingsTestTags.ERROR))
        assertTrue(stage.shows("Desk lamp"))
        onNode(hasClickAction() and hasAnyAncestor(hasTestTag(ListingsTestTags.STALE))).performClick()
        waitForIdle()
        assertEquals(listOf<ListingIntent>(ListingIntent.Refresh, ListingIntent.Refresh), intents)
        assertEquals(listOf("first", "refresh"), stage.recorder.tracked.filter { it.first == "listings.load.retried" }.map { it.second["part"] })
        set(ready().copy(error = offline, refreshing = true))
        assertFalse(stage.exists(ListingsTestTags.STALE), "it is being read again")
    }

    @Test
    fun theContactBarStaysAtTheBottomClearOfTheChromeAndTheSystemBars() = runComposeUiTest {
        val stage = Stage(this)
        var chrome by mutableStateOf(0.dp)
        val slots = ListingSlots(contact = contact, similar = { Column { Box(Modifier.fillMaxWidth().height(900.dp)); Box(Modifier.fillMaxWidth().height(20.dp).testTag("last")) } })
        stage.show {
            CompositionLocalProvider(LocalStapelBottomChromeInset provides chrome) {
                ListingScreen(ready(), {}, slots, insets = WindowInsets(bottom = 34.dp))
            }
        }
        stage.eachVariant { variant ->
            for (room in listOf(0.dp, 64.dp)) {
                chrome = room
                waitForIdle()
                val bar = onNodeWithTag(ListingsTestTags.CONTACT).getUnclippedBoundsInRoot()
                assertTrue(bar.bottom <= 720.dp - 34.dp - room && bar.bottom > 720.dp - 34.dp - room - 24.dp, "$variant $room: ${bar.bottom}")
                val (first, second) = listOf("write", "phone").map { onNodeWithTag(it).getUnclippedBoundsInRoot() }
                if (stage.fontScale > 1f) assertTrue(second.top >= first.bottom, "$variant: large text goes under each other")
                else assertEquals(first.top.value, second.top.value, 0.5f, variant)
            }
        }
        onNodeWithTag("last").performScrollTo()
        waitForIdle()
        val bar = onNodeWithTag(ListingsTestTags.CONTACT).getUnclippedBoundsInRoot()
        assertTrue(bar.bottom > 580.dp, "the page scrolls under it, the bar stays")
        assertTrue(onNodeWithTag("last").getUnclippedBoundsInRoot().bottom <= bar.top + 1.dp, "the end of the page is not covered")
        repeat(4) { onNodeWithTag(ListingsTestTags.DETAIL).performTouchInput { swipe(Offset(centerX, height * 0.6f), Offset(centerX, 0f), durationMillis = 60) } }
        waitForIdle()
        val gap = bar.top - onNodeWithTag("last").getUnclippedBoundsInRoot().bottom
        assertTrue(gap < 40.dp, "the room of the chrome is left once, under the bar: $gap")
    }

    @Test
    fun inAWideWindowTheContactStandsBesideThePhotos() = runComposeUiTest {
        val stage = Stage(this, width = 1000.dp)
        detail(ready(), ListingSlots(contact = contact), stage)
        val photos = onNodeWithTag(ListingsTestTags.GALLERY).getUnclippedBoundsInRoot()
        val bar = onNodeWithTag(ListingsTestTags.CONTACT).getUnclippedBoundsInRoot()
        assertTrue(bar.left >= photos.right && bar.top < photos.bottom)
    }

    @Test
    fun aParameterIsWrittenByItsKind() = runComposeUiTest {
        val stage = Stage(this)
        fun literal(text: String) = ListingText(text, isKey = false)
        fun row(slug: String, value: ParameterValue, name: ListingText? = literal("$slug name")) = ListingParameter(slug, name, value)
        val parameters = listOf(
            row("key", ParameterValue.Words(listOf(ListingText("listings.nav.detail", isKey = true))), ListingText("listings.detail.views", isKey = true)),
            row("untranslated", ParameterValue.Words(listOf(ListingText("app.missing", isKey = true, fallback = "spare")))),
            row("literal", ParameterValue.Words(listOf(literal("listings.nav.detail")))),
            row("set", ParameterValue.Words(listOf(literal("a"), literal("b")))),
            row("path", ParameterValue.Words(listOf(literal("make"), literal("model")), path = true)),
            row("mileage", ParameterValue.Number("125000", grouped = true, unit = literal("km"))),
            row("year", ParameterValue.Number("2019", grouped = false)),
            row("yes", ParameterValue.Flag(true)),
            row("own", ParameterValue.Flag(false, literal("never"))),
            row("day", ParameterValue.Day(PUBLISHED)),
            row("colour", ParameterValue.Colour(literal("Teal"), "#008080")),
            row("hidden", ParameterValue.Withheld),
            row("head", ParameterValue.Heading),
            row("prices", ParameterValue.Group(listOf(listOf(row("from", ParameterValue.Number("10", grouped = true)))))),
        )
        detail(ready(listing().copy(parameters = parameters)), stage = stage)
        for (text in listOf(
            "Listing", "spare", "listings.nav.detail", "a, b", "make / model", "125\u202F000\u00A0km", "2019", "Yes", "never", "March 4, 2026", "Teal",
            "Provided, not shown", "head name", "prices name", "from name", "10", "Views",
        )) assertTrue(stage.shows(text), text)
        stage.locale = "ru"
        waitForIdle()
        for (text in listOf("Объявление", "Да", "4 марта 2026", "Просмотры")) assertTrue(stage.shows(text), text)
    }

    @Test
    fun aListingWithoutPhotosOrTextsLeavesNoGap() = runComposeUiTest {
        val stage = Stage(this)
        detail(ready(listing(photos = 0).copy(title = null, price = null, description = null, inStock = false)), stage = stage)
        for (text in listOf("No photo", "Untitled listing", "Price not specified", "Out of stock")) assertTrue(stage.shows(text), text)
        for (text in listOf("Description", "Details", "Similar listings")) assertFalse(stage.shows(text), text)
        assertFalse(stage.exists(ListingsTestTags.GALLERY))
        assertFalse(stage.exists(ListingsTestTags.CONTACT))
    }

    @Test
    fun favouritesAreOpenedAndTakenOut() = runComposeUiTest {
        val opened = mutableListOf<Int>()
        val stage = favourites(saved(listOf(1, 2)), onOpen = { opened += it.id })
        stage.eachVariant { variant -> assertTrue(stage.shows("Item 1") && stage.shows(if (stage.locale == "ru") "Избранное" else "Favourites"), variant) }
        stage.tap(ListingsTestTags.card(2))
        stage.tap(ListingsTestTags.heart(1))
        assertEquals(listOf(2), opened)
        assertEquals(listOf<FavouritesIntent>(FavouritesIntent.Remove(1)), listIntents)
    }

    @Test
    fun nothingSavedIsSaidOnlyWhenThatIsKnown() = runComposeUiTest {
        var state by mutableStateOf(saved(emptyList()))
        val stage = Stage(this)
        stage.show { FavouritesScreen(state, { listIntents += it }, {}, {}) }
        waitForIdle()
        assertTrue(stage.exists(ListingsTestTags.EMPTY))
        state = saved(emptyList(), append = AppendStatus.Loading)
        waitForIdle()
        assertFalse(stage.exists(ListingsTestTags.EMPTY), "the next page is still being read")
        state = saved(emptyList(), append = AppendStatus.Failed(offline))
        waitForIdle()
        assertFalse(stage.exists(ListingsTestTags.EMPTY))
        onNode(hasClickAction() and hasAnyAncestor(hasTestTag(ListingsTestTags.APPEND))).performClick()
        assertEquals(listOf<FavouritesIntent>(FavouritesIntent.Retry), listIntents)
    }

    @Test
    fun withoutASessionTheFavouritesOfferTheSignIn() = runComposeUiTest {
        var asked = 0
        val stage = favourites(FavouritesState(signInRequired = true), onSignIn = { asked++ })
        assertTrue(stage.exists(ListingsTestTags.SIGN_IN))
        onNode(hasClickAction() and hasText("Sign in")).performClick()
        waitForIdle()
        assertEquals(1, asked)
        assertEquals(listOf("listings.sign_in.opened"), stage.recorder.tracked.map { it.first })
    }

    @Test
    fun failedFavouritesAreRetriedAndHeldOnesStay() = runComposeUiTest {
        var state by mutableStateOf(FavouritesState(PagingState(Resource.Failed(offline))))
        val stage = Stage(this)
        stage.show { FavouritesScreen(state, { listIntents += it }, {}, {}) }
        waitForIdle()
        onNode(hasClickAction() and hasAnyAncestor(hasTestTag(ListingsTestTags.ERROR))).performClick()
        state = saved(listOf(1), freshness = Freshness.network(0).copy(refreshError = offline)).copy(favouriteError = offline)
        waitForIdle()
        assertTrue(stage.shows("Item 1") && stage.exists(ListingsTestTags.FAVOURITE_ERROR))
        onNode(hasClickAction() and hasAnyAncestor(hasTestTag(ListingsTestTags.STALE))).performClick()
        assertEquals(listOf<FavouritesIntent>(FavouritesIntent.Retry, FavouritesIntent.Retry), listIntents)
    }

    @Test
    fun theNextPageIsAskedForNearTheEnd() = runComposeUiTest {
        favourites(saved((1..40).toList(), append = AppendStatus.Idle))
        assertEquals(emptyList(), listIntents.toList())
        onNodeWithTag(ListingsTestTags.GRID).performScrollToIndex(36)
        waitForIdle()
        assertEquals(listOf<FavouritesIntent>(FavouritesIntent.LoadMore), listIntents)
    }
}
