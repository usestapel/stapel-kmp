package stapel.listings.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.listings.model.Listing
import stapel.listings.model.ListingAbsence
import stapel.listings.model.ListingCard
import stapel.listings.model.ListingParameter
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.listings.model.ListingText
import stapel.listings.model.ParameterValue
import stapel.listings.presentation.ListingIntent
import stapel.listings.presentation.ListingState
import stapel.listings.ui.internal.stuckAt
import stapel.navigation.PathCodec
import stapel.runtime.Untracked
import stapel.ui.LocalStapelChromeTitle
import stapel.ui.StapelChromeTitle
import stapel.ui.skin.ButtonSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The other layout of a listing's page, the even card and the address with words. */
@OptIn(ExperimentalTestApi::class)
class ShowcaseTest {
    private val intents = mutableListOf<ListingIntent>()
    private val opened = mutableListOf<String>()

    private fun parameters(count: Int) = List(count) {
        ListingParameter("p$it", ListingText("name $it", isKey = false), ParameterValue.Words(listOf(ListingText("value $it", isKey = false))))
    }

    private val slots = ListingSlots(
        trail = { id -> listOf(ListingCrumb("3", "Home"), ListingCrumb("4", "Furniture and lighting"), ListingCrumb("5", "Lamps, bulbs and shades"), ListingCrumb(id, "Lamps")) },
        onCategory = { opened += it.id },
        seller = { Box(Modifier.fillMaxWidth().height(60.dp).testTag("seller")) },
        contact = { listOf(ButtonSpec("Write", {}, testTag = "write", event = Untracked("the test's"))) },
        similar = { Column { Box(Modifier.fillMaxWidth().height(1200.dp).testTag("similar")) } },
        onShare = { opened += "share" },
        onReport = { opened += "report" },
    )

    private val questions = ListingSlot { Box(Modifier.fillMaxWidth().height(40.dp).testTag("questions")) }

    private fun ComposeUiTest.page(listing: Listing, mine: Boolean = false, stage: Stage = Stage(this)): Stage {
        stage.show { ListingShowcase(ListingState("7", listing, loading = false), { intents += it }, slots, mine = mine, questions = questions) }
        waitForIdle()
        return stage
    }

    private fun ComposeUiTest.top(tag: String): Dp = onNodeWithTag(tag).getUnclippedBoundsInRoot().top

    private fun ComposeUiTest.topOf(text: String): Dp = onNode(hasText(text), useUnmergedTree = true).getUnclippedBoundsInRoot().top

    @Test
    fun aPhoneReadsFromTheTitleToTheSeller() = runComposeUiTest {
        val stage = page(listing().copy(parameters = parameters(20), publishedAt = Clock.System.now()))
        stage.eachVariant { variant ->
            val ru = stage.locale == "ru"
            val order = listOf(
                topOf("Desk lamp"), top(ListingsTestTags.PRICE), topOf(if (ru) "Riverside · сегодня · 12\u00a0просмотров" else "Riverside · today · 12\u00a0views"),
                top(ListingsTestTags.crumb("12")), topOf("Works as it should."), topOf("name 0"), top(ListingsTestTags.PARAMETERS_ALL),
                top("seller"), top("questions"), top("similar"), top(ListingsTestTags.REPORT),
            )
            assertEquals(order.sortedBy { it.value }, order, variant)
            assertTrue(stage.exists("write"), variant)
        }
        val price = onNodeWithTag(ListingsTestTags.PRICE).getUnclippedBoundsInRoot()
        for (tag in listOf(ListingsTestTags.HEART, ListingsTestTags.SHARE)) {
            val button = onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue(button.left >= price.right && button.top < price.bottom && button.right - button.left >= 44.dp, tag)
        }
        onNodeWithTag(ListingsTestTags.HEART).performScrollTo()
        stage.tap(ListingsTestTags.SHARE)
        stage.tap(ListingsTestTags.HEART)
        stage.tap(ListingsTestTags.crumb("3"))
        assertEquals(listOf("share", "3"), opened)
        assertEquals(listOf<ListingIntent>(ListingIntent.ToggleFavourite), intents)
        assertEquals(
            listOf("listings.share.pressed", "listings.favourite.toggled", "listings.category.opened"), stage.recorder.tracked.map { it.first },
        )
    }

    @Test
    fun everyStepOfALongPathIsInSight() = runComposeUiTest {
        val stage = page(listing())
        val page = onNodeWithTag(ListingsTestTags.PRICE).getUnclippedBoundsInRoot().left
        stage.eachVariant { variant ->
            for (id in listOf("3", "4", "5", "12")) {
                val step = onNodeWithTag(ListingsTestTags.crumb(id)).performScrollTo().getUnclippedBoundsInRoot()
                assertTrue(step.left >= page && step.right <= 360.dp, "$variant $id $step")
            }
        }
    }

    @Test
    fun theChromeNamesThePageOnceItsTitleIsOutOfSight() = runComposeUiTest {
        val stage = Stage(this)
        val chrome = StapelChromeTitle()
        val listing = listing().copy(parameters = parameters(20))
        stage.show {
            CompositionLocalProvider(LocalStapelChromeTitle provides chrome) {
                ListingShowcase(ListingState("7", listing, loading = false), {}, slots, titleOnScroll = true)
            }
        }
        waitForIdle()
        assertEquals("", chrome.current, "the title is on the page")
        onNodeWithTag("similar").performScrollTo()
        waitForIdle()
        assertTrue(chrome.current.orEmpty().any { it.isDigit() }, "the price: ${chrome.current}")
        assertEquals("Desk lamp", chrome.spec?.subtitle)
        onNode(hasText("Desk lamp")).performScrollTo()
        waitForIdle()
        assertEquals("", chrome.current, "back at the top")
    }

    @Test
    fun aPhoneHasRoomForTwoWaysToReachTheSeller() = reaching(390.dp, together = true)

    @Test
    fun theNarrowSideOfAnUprightTabletHasThemUnderEachOther() = reaching(768.dp, together = false)

    @Test
    fun aTabletOnItsSideHasThemOnOneLine() = reaching(1024.dp, together = true)

    private fun reaching(width: Dp, together: Boolean) = runComposeUiTest {
        val stage = Stage(this, width = width, height = 760.dp)
        val two = ListingSlots(contact = { listOf("write", "phone").map { ButtonSpec(it, {}, testTag = it, event = Untracked("the test's")) } })
        stage.show { ListingShowcase(ListingState("7", listing(), loading = false), {}, two) }
        waitForIdle()
        assertEquals(together, top("write") == top("phone"), "$width")
    }

    @Test
    fun aLongTitleIsCutAfterAWord() {
        assertEquals("Desk lamp", shortened("Desk lamp", 28))
        assertEquals("Desk lamp, brass, with a…", shortened("Desk lamp, brass, with a green shade", 28))
        assertEquals("Desk lamp…", shortened("Desk lamp, brass", 10))
        assertEquals("abcde…", shortened("abcdefgh", 5))
    }

    @Test
    fun longParametersAreFoldedAndShortOnesAreNot() = runComposeUiTest {
        val stage = Stage(this)
        var count by mutableStateOf(20)
        stage.show { ListingShowcase(ListingState("7", listing().copy(parameters = parameters(count)), loading = false), {}, ListingSlots()) }
        waitForIdle()
        assertTrue(stage.shows("name 7") && !stage.shows("name 8"))
        onNodeWithTag(ListingsTestTags.PARAMETERS_ALL).performScrollTo()
        stage.tap(ListingsTestTags.PARAMETERS_ALL)
        assertTrue(stage.shows("name 19"))
        assertFalse(stage.exists(ListingsTestTags.PARAMETERS_ALL))
        assertEquals(listOf("listings.parameters.unfolded" to mapOf("id" to "7")), stage.recorder.tracked.toList())
    }

    @Test
    fun aButtonForTwoMoreRowsIsNotWorthIt() = runComposeUiTest {
        val stage = Stage(this)
        stage.show { ListingShowcase(ListingState("7", listing().copy(parameters = parameters(10)), loading = false), {}, ListingSlots()) }
        waitForIdle()
        assertTrue(stage.shows("name 9"))
        assertFalse(stage.exists(ListingsTestTags.PARAMETERS_ALL))
    }

    @Test
    fun theReadersOwnListingSaysSoAndOffersNoHeartAndNoWayToWrite() = runComposeUiTest {
        val stage = page(listing(), mine = true)
        assertTrue(stage.shows("This is your listing") && stage.shows("Published"))
        for (tag in listOf(ListingsTestTags.HEART, ListingsTestTags.REPORT, ListingsTestTags.CONTACT, "write", "questions")) assertFalse(stage.exists(tag), tag)
        assertTrue(stage.exists(ListingsTestTags.SHARE))
    }

    @Test
    fun anOwnListingOffTheBoardNamesItsStatus() = runComposeUiTest {
        val stage = page(listing().copy(status = ListingStatus.Pending), mine = true)
        assertTrue(stage.shows("This is your listing") && stage.shows("Awaiting review"))
        assertFalse(stage.exists(ListingsTestTags.SHARE))
    }

    @Test
    fun onATabletTheFactsStayBesideThePhotosWhileThePageScrolls() = runComposeUiTest {
        val stage = Stage(this, width = 768.dp, height = 700.dp)
        page(listing().copy(parameters = parameters(9), description = "Works. ".repeat(500)), stage = stage)
        val photos = onNodeWithTag(ListingsTestTags.GALLERY).getUnclippedBoundsInRoot()
        val price = onNodeWithTag(ListingsTestTags.PRICE).getUnclippedBoundsInRoot()
        assertTrue(price.left >= photos.right && price.top < photos.bottom)
        assertTrue((photos.right - photos.left) / 768.dp in 0.5f..0.6f, "${photos.right - photos.left}")
        onNode(hasText("name 8"), useUnmergedTree = true).performScrollTo()
        waitForIdle()
        assertTrue(onNodeWithTag(ListingsTestTags.GALLERY).getUnclippedBoundsInRoot().bottom < 0.dp, "the photos are gone")
        assertTrue(top(ListingsTestTags.PRICE) in 0.dp..200.dp, "the price is still there: ${top(ListingsTestTags.PRICE)}")
        onNodeWithTag("similar").performScrollTo()
        waitForIdle()
        assertTrue(onNodeWithTag("write").getUnclippedBoundsInRoot().bottom <= top("similar"), "the facts leave with their columns")
    }

    @Test
    fun aSideTallerThanTheWindowStopsAtItsEnd() {
        assertEquals(0, stuckAt(y = 100, stop = 60, room = 500))
        assertEquals(260, stuckAt(y = -200, stop = 60, room = 500))
        assertEquals(500, stuckAt(y = -900, stop = 60, room = 500))
        assertEquals(0, stuckAt(y = -200, stop = -300, room = 500), "its end is not in sight yet")
        assertEquals(100, stuckAt(y = -400, stop = -300, room = 500))
    }

    @Test
    fun theFirstReadKeepsThePlaceOfThePhotosAndAnAbsenceIsSaid() = runComposeUiTest {
        val stage = Stage(this)
        var state by mutableStateOf(ListingState("7"))
        stage.show { ListingShowcase(state, {}, ListingSlots()) }
        waitForIdle()
        assertTrue(stage.exists(ListingsTestTags.PLACEHOLDER))
        val place = onNodeWithTag(ListingsTestTags.PLACEHOLDER).getUnclippedBoundsInRoot()
        state = ListingState("7", listing(photos = 1), loading = false)
        waitForIdle()
        assertEquals(place, onNodeWithTag(ListingsTestTags.GALLERY).getUnclippedBoundsInRoot(), "nothing jumps")
        state = ListingState("7", loading = false, absence = ListingAbsence.Removed)
        waitForIdle()
        assertTrue(stage.exists(ListingsTestTags.ABSENT) && !stage.exists(ListingsTestTags.PLACEHOLDER))
    }

    @Test
    fun evenCardsAndTheirPlaceAreEquallyTall() = runComposeUiTest {
        val stage = Stage(this)
        val cards = listOf(
            ListingCard(1, "Lamp", ListingPrice("123456789", "RUB"), null, "Riverside", Clock.System.now() - 1.days, ListingStatus.Published, null),
            ListingCard(2, "A lamp with a very long name that takes more than two lines of a narrow card ".repeat(2), null, "/media/2.webp", "A place with a long name ".repeat(4)),
            ListingCard(3),
        )
        stage.show {
            Row {
                for (card in cards) Box(Modifier.width(100.dp).testTag("card${card.id}")) { ListingCardView(card, false, {}, {}, even = true) }
                Box(Modifier.width(60.dp)) {}
            }
        }
        waitForIdle()
        fun height(tag: String) = onNodeWithTag(tag).getUnclippedBoundsInRoot().let { it.bottom - it.top }
        assertEquals(1, cards.map { height("card${it.id}").value.toInt() }.distinct().size, "${cards.map { height("card${it.id}") }}")
        assertTrue(stage.shows("yesterday"))
    }

    @Test
    fun factsTakeOneLineThatACardWithoutThemCanKeep() = runComposeUiTest {
        val stage = Stage(this)
        val plain = ListingCard(1, "Lamp", photo = "/media/1.webp", photoCount = 1)
        val told = ListingCard(2, "Lamp", photo = "/media/2.webp", facts = listOf("Used", "Oval", "A very long fact ".repeat(5)), photoCount = 4)
        stage.show {
            Row {
                Box(Modifier.width(80.dp).testTag("told")) { ListingCardView(told, false, null, null, even = true) }
                Box(Modifier.width(80.dp).testTag("beside")) { ListingCardView(plain, false, null, null, even = true, factsLine = true) }
                Box(Modifier.width(80.dp).testTag("alone")) { ListingCardView(plain, false, null, null, even = true) }
                Box(Modifier.width(80.dp).testTag("place")) { ListingCardPlaceholder(factsLine = true) }
            }
        }
        waitForIdle()
        fun height(tag: String) = onNodeWithTag(tag).getUnclippedBoundsInRoot().let { (it.bottom - it.top).value }
        assertEquals(height("told"), height("beside"), 0.5f)
        assertEquals(height("told"), height("place"), 1f)
        assertTrue(height("alone") < height("told") - 8, "no room is kept where nothing was told")
        assertTrue(stage.shows("1 of 4"))
        assertFalse(stage.shows("1 of 1"))
    }

    @Test
    fun aPlaceholderIsAsTallAsTheCard() = runComposeUiTest {
        val stage = Stage(this)
        stage.show {
            Row {
                Box(Modifier.width(170.dp).testTag("card")) { ListingCardView(ListingCard(1, "Lamp", ListingPrice("1", "EUR")), false, null, null, even = true) }
                Box(Modifier.width(170.dp).testTag("place")) { ListingCardPlaceholder() }
            }
        }
        waitForIdle()
        fun height(tag: String) = onNodeWithTag(tag).getUnclippedBoundsInRoot().let { (it.bottom - it.top).value }
        assertEquals(height("card"), height("place"), 1f)
    }

    @Test
    fun aDateIsAsShortAsItCanBeAndWholeInAnotherYear() = runComposeUiTest {
        val stage = page(listing().copy(publishedAt = Instant.parse("2020-03-04T12:00:00Z"), viewCount = 1))
        assertTrue(stage.shows("Riverside · March\u00a04,\u00a02020 · 1\u00a0view"))
    }

    @Test
    fun anAddressWithWordsOpensItsListing() {
        @Suppress("UNCHECKED_CAST")
        val codec = listingsNavContribution("1", {}, {}).manifest.destinations.first { it.id == ListingsNavIds.Detail }.codec as PathCodec<ListingRoute>
        fun route(id: String) = codec.parse(mapOf("id" to id), emptyMap())
        assertEquals(ListingRoute("542"), route("542"))
        assertEquals(ListingRoute("542"), route("542-vespa-gts-300-2016"))
        assertEquals(ListingRoute("542"), route("542-"))
        assertEquals(ListingRoute("vespa-300"), route("vespa-300"), "no listing's number: the page says there is none")
        assertEquals(mapOf("id" to "542"), codec.format(ListingRoute("542")).path)
    }
}
