package stapel.search.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.mvi.paging.AppendStatus
import stapel.mvi.paging.PagingState
import stapel.result.TransportFailure
import stapel.result.state.Freshness
import stapel.result.state.Resource
import stapel.result.text.ErrorTextResolver
import stapel.search.error.SearchError
import stapel.search.model.FacetGroup
import stapel.search.model.HitCount
import stapel.search.model.RangeAxis
import stapel.search.model.SearchFacets
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchText
import stapel.search.model.SectionCount
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchState
import stapel.search.ui.internal.BackThroughSearches
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelErrorText
import stapel.ui.StapelInput
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.skin.LocalStapelTopChromeInset
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The filters beside the results against a host that searches for what it is sent, and what Back makes of quick changes. */
@OptIn(ExperimentalTestApi::class)
class RailTest {
    private val names = SearchCategoryNames { mapOf("8" to "Transport", "8/48" to "Cars", "8/48/306" to "Used cars")[it] }
    private val price = RangeAxis("price", SearchText("Price", false), 5.0, 900.0, core = true, order = 1)
    private val year = RangeAxis("year", SearchText("Year", false), 1990.0, 2026.0, order = 2)
    private val size = FacetGroup("size", label = SearchText("Size", false), counts = mapOf("s" to 4), order = 4)
    private val cars = SearchFacets(listOf(size), listOf(price, year), sections = listOf(SectionCount("8/48/306", 50)), sectionsComplete = true, within = "8/48/306")
    private val used = SearchQuery(category = "8/48/306")
    private val typedYear = mapOf("year" to SearchRange("2015"))
    private val typedPrice = mapOf("price" to SearchRange("500"))

    private var width by mutableStateOf(1024.dp)
    private var input by mutableStateOf(StapelInput.Touch)
    private var bar by mutableStateOf(0.dp)
    private var state by mutableStateOf(SearchState())
    private val opened = mutableListOf<SearchQuery>()
    private val drafts = mutableListOf<FilterDraftIntent>()

    private fun rows(count: Int) = PagingState(
        Resource.Ready((1..count).map { SearchHit("$it", JsonObject(mapOf("title" to JsonPrimitive("Item $it")))) }, Freshness.network(0)), AppendStatus.EndReached,
    )

    private fun found(query: SearchQuery, facets: SearchFacets = cars, count: Int = 2) =
        SearchState(query, query, rows(count), HitCount.Exact(count), facets, sort = "relevance", input = query.text)

    private fun ComposeUiTest.show(locale: String = "en", content: @Composable () -> Unit) = setContent {
        val strings = remember { StapelStrings { initialLocale = locale; register(CoreUiBundle); register(SearchUiBundle) } }
        CompositionLocalProvider(LocalStapelErrorText provides ErrorTextResolver(searchErrorCatalogs())) {
            val layout = stapelLayout(StapelDefaultTokens, width, input = input, platformTouchFloor = 48.dp)
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout) { Box(Modifier.size(width, 720.dp)) { content() } }
        }
    }

    @Composable
    private fun Board(named: Boolean = true, onField: (SearchQuery) -> Unit = {}) {
        CompositionLocalProvider(LocalStapelTopChromeInset provides bar, LocalSearchCategoryNames provides if (named) names else SearchCategoryNames.None) {
            SearchBoard(state, FilterDraftState(), ::take, { drafts += it }, {}, SearchCardSlot.Default, onField)
        }
    }

    /** The search is on screen as soon as it is asked for, its answer with it. */
    private fun take(intent: SearchIntent) {
        val next = when (intent) {
            is SearchIntent.Open -> intent.query
            is SearchIntent.Sort -> state.query!!.withSort(intent.sort)
            else -> return
        }
        opened += next
        state = state.copy(query = next, answered = next)
    }

    private fun ComposeUiTest.field(tag: String) = onNode(hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))))

    private fun ComposeUiTest.written(tag: String) = field(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.pass(millis: Long) {
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    private val fromYear = SearchTestTags.from("year")
    private val fromPrice = SearchTestTags.from("price")

    @Test
    fun aFieldLetsGoOfTheNumberThatWentWithItsCategory() = runComposeUiTest {
        state = found(used)
        show { Board() }
        field(fromYear).performTextInput("2015")
        pass(1_000)
        assertEquals(used.copy(ranges = typedYear), state.query)
        tap(SearchTestTags.section("8/48"))
        pass(1_000)
        assertEquals(SearchQuery(category = "8/48"), state.query)
        assertEquals("", written(fromYear))
        field(SearchTestTags.to("year")).performTextInput("2020")
        pass(1_000)
        assertEquals(mapOf("year" to SearchRange(null, "2020")), state.query!!.ranges, "the end that went does not come back with the other")
    }

    @Test
    fun aNumberStillWaitingGoesWithItsCategoryAndThePriceStays() = runComposeUiTest {
        state = found(used)
        show { Board() }
        for (leave in listOf<() -> Unit>({ onNodeWithTag(SearchTestTags.section(null)).performClick() }, { onNodeWithContentDescription("Remove filter Used cars").performClick() })) {
            field(fromYear).performTextInput("2015")
            field(fromPrice).performTextInput("500")
            mainClock.advanceTimeBy(200)
            leave()
            pass(2_000)
            assertEquals(SearchQuery(ranges = typedPrice), state.query)
            assertEquals("" to "500", written(fromYear) to written(fromPrice))
            state = found(used)
            waitForIdle()
            assertEquals("", written(fromPrice))
        }
    }

    @Test
    fun aNumberStillWaitingGoesWithAStepDownAndWithAnyOtherChange() = runComposeUiTest {
        state = found(SearchQuery(category = "8"))
        show { Board() }
        field(fromYear).performTextInput("2015")
        mainClock.advanceTimeBy(200)
        tap(SearchTestTags.section("8/48/306"))
        assertEquals(used.copy(ranges = typedYear), state.query)
        assertEquals("2015", written(fromYear))
        field(fromPrice).performTextInput("500")
        mainClock.advanceTimeBy(200)
        tap(SearchTestTags.option("size", "s"))
        assertEquals(used.copy(ranges = typedYear + typedPrice, filters = mapOf("size" to listOf("s"))), state.query)
        val searches = opened.size
        pass(2_000)
        assertEquals(searches, opened.size, "it is not searched for twice")
    }

    @Test
    fun thePageToTypeOnGetsTheNumberStillWaiting() = runComposeUiTest {
        val typed = mutableListOf<SearchQuery>()
        state = found(used)
        show { Board { typed += it } }
        field(fromPrice).performTextInput("500")
        mainClock.advanceTimeBy(200)
        tap(SearchTestTags.FIELD_BUTTON)
        assertEquals(listOf(used.copy(ranges = typedPrice)), typed)
    }

    @Test
    fun theFieldsFollowARangeChangedElsewhere() = runComposeUiTest {
        state = found(used.copy(ranges = typedYear))
        show { Board() }
        assertEquals("2015", written(fromYear))
        state = found(used.copy(ranges = mapOf("year" to SearchRange("2001", "2003"))))
        waitForIdle()
        assertEquals("2001" to "2003", written(fromYear) to written(SearchTestTags.to("year")))
        onNodeWithTag(SearchTestTags.RESET_ALL).assertDoesNotExist()
        state = found(used)
        pass(2_000)
        assertEquals("" to "", written(fromYear) to written(SearchTestTags.to("year")))
        assertTrue(opened.isEmpty(), "what the page wrote itself is no change of the person's")
        field(fromYear).performTextInput("19")
        state = found(used.copy(sort = "newest"))
        waitForIdle()
        assertEquals("19", written(fromYear), "a change that is not about it leaves the typing alone")
    }

    @Test
    fun aNumberTypedJustBeforeThePageIsLeftIsSearchedFor() = runComposeUiTest {
        state = found(SearchQuery())
        var away by mutableStateOf(false)
        show {
            val holder = rememberSaveableStateHolder()
            if (away) StapelText("a listing") else holder.SaveableStateProvider("board") { Board() }
        }
        field(fromPrice).performTextInput("500")
        mainClock.advanceTimeBy(200)
        away = true
        pass(1_000)
        assertEquals(SearchQuery(ranges = typedPrice), state.query)
        away = false
        pass(2_000)
        assertEquals("500", written(fromPrice))
        away = true
        waitForIdle()
        state = found(SearchQuery(ranges = mapOf("price" to SearchRange("70"))))
        away = false
        pass(2_000)
        assertEquals("70", written(fromPrice), "and what was searched for meanwhile is on it")
        assertEquals(1, opened.size)
    }

    @Test
    fun theKeyboardComesToTheFieldThenTheFiltersThenTheRowThenTheResults() = runComposeUiTest {
        state = found(SearchQuery(), count = 60)
        show { Board() }
        val order = mutableListOf<String>()
        repeat(40) {
            onRoot().performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
            var node = onAllNodes(isFocused()).fetchSemanticsNodes().firstOrNull()
            while (node != null && node.config.getOrNull(SemanticsProperties.TestTag) == null) node = node.parent
            order += node?.config?.getOrNull(SemanticsProperties.TestTag) ?: "-"
        }
        val price = order.indexOf(fromPrice)
        val option = order.indexOf(SearchTestTags.option("size", "s"))
        val field = order.indexOf(SearchTestTags.FIELD_BUTTON)
        val row = order.indexOf(SearchTestTags.SORT)
        val hit = order.indexOf(SearchTestTags.hit("1"))
        assertTrue(field in 0 until price && price < option && option < row && row < hit, order.joinToString(" "))
    }

    @Test
    fun theFieldBesideTheFiltersScrollsAwayWithTheResults() = runComposeUiTest {
        state = found(SearchQuery(), count = 60)
        show { Board() }
        fun top(tag: String) = onNodeWithTag(tag).getUnclippedBoundsInRoot().top.value
        val field = top(SearchTestTags.FIELD_BUTTON)
        val row = top(SearchTestTags.SORT)
        assertTrue(field < row, "over the row, in the room kept for it")
        // The finger starts on the field itself.
        onNodeWithTag(SearchTestTags.FIELD_BUTTON).performTouchInput { swipeUp(startY = centerY, endY = centerY - 40f, durationMillis = 1_000) }
        waitForIdle()
        val moved = field - top(SearchTestTags.FIELD_BUTTON)
        assertTrue(moved > 5f, "$moved")
        assertEquals(moved, row - top(SearchTestTags.SORT), 1f)
    }

    @Test
    fun aFailedSearchDoesNotSayThereAreNoFilters() = runComposeUiTest {
        state = SearchState(SearchQuery(text = "x"), null, PagingState(Resource.Failed(SearchError.of(TransportFailure.Offline("test")))))
        show { Board() }
        assertFalse(shows("This search offers no filters") || shows("Filters"))
        onNodeWithTag(SearchTestTags.ERROR).assertExists()
    }

    @Test
    fun besideTheFiltersNothingFoundNamesThemOnce() = runComposeUiTest {
        state = found(SearchQuery(category = "8/48/306", filters = mapOf("size" to listOf("s"))), count = 0)
        show { Board() }
        assertEquals(1, onAllNodes(hasText("Size: s")).fetchSemanticsNodes().size)
        assertTrue(shows("Try widening the search"))
        assertFalse(shows("Take off one of these"))
    }

    @Test
    fun onAPhoneAFilterIsNamedOnceAndNoneIsLeftOut() = runComposeUiTest {
        width = 360.dp
        val counted = listOf("a", "b", "km").mapIndexed { i, slug -> FacetGroup(slug, label = SearchText(slug.uppercase(), false), counts = mapOf("1" to 1), order = i + 2) }
        state = found(SearchQuery(filters = mapOf("a" to listOf("1")), ranges = mapOf("km" to SearchRange("50000"))), SearchFacets(counted, listOf(price, RangeAxis("km", SearchText("KM", false), order = 4))))
        show { Board() }
        assertEquals(1, onAllNodes(hasText("A: 1")).fetchSemanticsNodes().size, "in the row over the results, not again under it")
        onNodeWithTag(SearchTestTags.appliedRange("km")).assertExists()
    }

    @Test
    fun bothCrossesOfACategoryTakeItsFiltersAlong() = runComposeUiTest {
        width = 360.dp
        val inside = used.copy(filters = mapOf("size" to listOf("s")), ranges = typedPrice)
        show { Board() }
        for (index in 0..1) {
            state = found(inside, count = 0)
            waitForIdle()
            val crosses = onAllNodes(hasContentDescription("Used cars", substring = true))
            assertEquals(2, crosses.fetchSemanticsNodes().size)
            crosses[index].performScrollTo().performClick()
            waitForIdle()
            assertEquals(SearchQuery(ranges = typedPrice), state.query)
        }
    }

    @Test
    fun aHostWithoutNamesSaysWhichCategoryItIs() = runComposeUiTest {
        width = 360.dp
        state = found(SearchQuery(category = "1/12"))
        show { Board(named = false) }
        assertTrue(shows("1/12"))
        onNodeWithTag(SearchTestTags.SECTION).performClick()
        waitForIdle()
        assertTrue(drafts.isEmpty(), "there is nothing to choose from without names")
    }

    @Test
    fun aCommaIsReadByTheLanguageAndWhatIsAppliedIsSaid() = runComposeUiTest {
        state = found(SearchQuery())
        show { Board() }
        field(fromPrice).performTextInput("12,500")
        pass(1_000)
        assertEquals("12500", state.query!!.ranges["price"]!!.from)
        assertTrue(shows("from 12\u202F500"))
    }

    @Test
    fun inRussianACommaIsTheDecimalMark() = runComposeUiTest {
        state = found(SearchQuery())
        show("ru") { Board() }
        field(fromPrice).performTextInput("12,500")
        pass(1_000)
        assertEquals("12.5", state.query!!.ranges["price"]!!.from)
        assertTrue(shows("от 12,5"))
        field(fromPrice).performTextReplacement("1.500.000")
        pass(1_000)
        assertEquals("1500000", state.query!!.ranges["price"]!!.from)
    }

    @Test
    fun theResultsStayWhereTheyAreWhenThereIsSomethingToReset() = runComposeUiTest {
        for (by in StapelInput.entries) {
            input = by
            state = found(SearchQuery(filters = mapOf("size" to listOf("s"))))
            if (by == StapelInput.entries.first()) show { Board() }
            waitForIdle()
            val before = onNodeWithTag(SearchTestTags.hit("1")).getUnclippedBoundsInRoot().top
            onNodeWithTag(SearchTestTags.RESET_ALL).assertDoesNotExist()
            state = found(SearchQuery(filters = mapOf("size" to listOf("s")), ranges = typedPrice))
            waitForIdle()
            onNodeWithTag(SearchTestTags.RESET_ALL).assertExists()
            assertEquals(before, onNodeWithTag(SearchTestTags.hit("1")).getUnclippedBoundsInRoot().top, "$by")
        }
    }

    @Test
    fun theFiltersGoOutOfSightUnderTheBar() = runComposeUiTest {
        bar = 64.dp
        state = found(SearchQuery(), count = 60)
        show { Board() }
        val start = onNodeWithTag(SearchTestTags.RAIL).getUnclippedBoundsInRoot().top
        onNodeWithTag(SearchTestTags.GRID).performTouchInput { swipeUp(startY = 600f, endY = 500f, durationMillis = 1_000) }
        waitForIdle()
        assertTrue(onNodeWithTag(SearchTestTags.RAIL).getUnclippedBoundsInRoot().top < start)
        assertEquals(start.value, onNodeWithTag(SearchTestTags.RAIL).getBoundsInRoot().top.value, 1f)
    }

    @Test
    fun oneValueIsNoRange() = runComposeUiTest {
        state = found(SearchQuery(), cars.copy(axes = listOf(price.copy(min = 36_000.0, max = 36_000.0, currency = "RUB"))))
        show("ru") { Board() }
        assertTrue(shows("36\u202F000\u00A0₽"))
        assertFalse(shows("от 36"))
    }

    @Test
    fun aFieldBeingRetypedStaysThoughTheNumberHasCountedValues() = runComposeUiTest {
        val counted = SearchFacets(listOf(FacetGroup("km", label = SearchText("KM", false), counts = mapOf("100" to 3), order = 2)), listOf(price, RangeAxis("km", SearchText("KM", false), order = 2)))
        val from = SearchTestTags.from("km")
        state = found(SearchQuery(category = "8", ranges = mapOf("km" to SearchRange("50000"))), counted)
        show { Board() }
        field(from).performTextReplacement("")
        // Longer than the pause after which the search without it is on screen.
        pass(2_000)
        assertEquals(SearchQuery(category = "8"), state.query)
        field(from).performTextInput("70")
        pass(1_000)
        assertEquals(mapOf("km" to SearchRange("70")), state.query!!.ranges)
        state = found(SearchQuery(category = "9"), counted)
        waitForIdle()
        onNodeWithTag(from).assertDoesNotExist()
    }

    @Test
    fun typingGoesOnWhileAFailedSearchIsReadAgain() = runComposeUiTest {
        val failed = PagingState<SearchHit>(Resource.Failed(SearchError.of(TransportFailure.Offline("test"))))
        state = SearchState(SearchQuery(text = "x"), SearchQuery(), failed, facets = cars)
        show { Board() }
        field(fromPrice).performTextInput("5")
        pass(1_000)
        state = state.copy(results = PagingState(Resource.Loading))
        waitForIdle()
        field(fromPrice).performTextInput("00")
        pass(1_000)
        assertEquals("500", state.query!!.ranges["price"]!!.from)
        // Only an address is known: its filters have no names to draw.
        state = SearchState(SearchQuery(ranges = typedYear), results = PagingState(Resource.Loading))
        waitForIdle()
        onNodeWithTag(fromYear).assertDoesNotExist()
    }

    @Test
    fun aNumberStillWaitingIsDroppedByAReset() = runComposeUiTest {
        state = found(SearchQuery(filters = mapOf("size" to listOf("s")), ranges = typedPrice))
        show { Board() }
        field(fromPrice).performTextReplacement("700")
        mainClock.advanceTimeBy(200)
        tap(SearchTestTags.RESET_ALL)
        pass(3_000)
        assertEquals(SearchQuery(), state.query)
        assertEquals(1, opened.size)
        assertEquals("", written(fromPrice))
    }

    @Test
    fun aNumberStillWaitingDoesNotFollowToAnotherCategory() = runComposeUiTest {
        state = found(used)
        show { Board() }
        field(fromYear).performTextInput("2015")
        mainClock.advanceTimeBy(200)
        state = found(SearchQuery(category = "8/48"))
        pass(3_000)
        assertEquals(SearchQuery(category = "8/48"), state.query)
        assertTrue(opened.isEmpty())
        assertEquals("", written(fromYear))
    }

    @Test
    fun backDropsTheNumberStillWaiting() = runComposeUiTest {
        state = found(SearchQuery())
        show {
            val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
            remember { back.also(dispatcher::addInput) }
            Board()
        }
        waitForIdle()
        tap(SearchTestTags.option("size", "s"))
        pass(1_000)
        field(fromPrice).performTextInput("500")
        mainClock.advanceTimeBy(200)
        pressBack()
        pass(3_000)
        assertEquals(SearchQuery(), state.query)
        assertEquals("", written(fromPrice))
    }

    private val back = DirectNavigationEventInput()

    private fun ComposeUiTest.pressBack() {
        runOnIdle { back.backStarted(NavigationEvent()); back.backCompleted() }
        waitForIdle()
    }

    @Test
    fun quickChangesAreOneStepOfBackAndAChangeTakenBackIsNone() = runComposeUiTest {
        val first = SearchQuery(text = "a")
        val sized = first.withValues("size", listOf("s"))
        val priced = sized.withRange("price", SearchRange("1"))
        var query by mutableStateOf(first)
        var joined by mutableStateOf(true)
        val sent = mutableListOf<SearchQuery>()
        show {
            val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
            remember { back.also(dispatcher::addInput) }
            BackThroughSearches(query, joined) { if (it is SearchIntent.Open) { sent += it.query; query = it.query } }
        }
        fun change(vararg to: SearchQuery) = to.forEach { query = it; waitForIdle() }
        waitForIdle()
        change(sized, first)
        pressBack()
        assertTrue(sent.isEmpty(), "there is nothing to go back to")
        change(sized, priced)
        pressBack()
        assertEquals(listOf(first), sent)
        joined = false
        waitForIdle()
        change(sized, priced)
        repeat(2) { pressBack() }
        assertEquals(listOf(first, sized, first), sent)
    }
}
