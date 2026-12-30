package stapel.search.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.mvi.paging.AppendStatus
import stapel.mvi.paging.PagingState
import stapel.result.StapelResult
import stapel.result.state.Freshness
import stapel.result.state.Resource
import stapel.result.text.ErrorTextResolver
import stapel.runtime.Analytics
import stapel.search.facet.ActiveFilter
import stapel.search.model.FacetGroup
import stapel.search.model.HitCount
import stapel.search.model.RangeAxis
import stapel.search.model.SearchArea
import stapel.search.model.SearchFacets
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchSuggestions
import stapel.search.model.SearchText
import stapel.search.model.SectionCount
import stapel.search.model.SuggestedCategory
import stapel.search.place.HereAnswer
import stapel.search.place.PlaceChoice
import stapel.search.place.SearchPlace
import stapel.search.place.SearchPlaces
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchBoxIntent
import stapel.search.presentation.SearchBoxState
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchPlaceIntent
import stapel.search.presentation.SearchPlaceState
import stapel.search.presentation.SearchState
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelErrorText
import stapel.ui.StapelInput
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.material3.StapelMaterialTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout

/** The board and the page to type on, under both skins and locales: what they draw, emit and record. */
@OptIn(ExperimentalTestApi::class)
class BoardTest {
    private class Recorder : Analytics {
        val tracked = mutableListOf<Pair<String, Map<String, String>>>()
        override fun track(event: String, props: Map<String, String>) {
            tracked += event to props
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    private val recorder = Recorder()
    private var material by mutableStateOf(false)
    private var locale by mutableStateOf("en")
    private var fontScale by mutableStateOf(1f)
    private var width by mutableStateOf(360.dp)
    private val intents = mutableListOf<SearchIntent>()
    private val drafts = mutableListOf<FilterDraftIntent>()

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        key(material, locale) {
            val strings = remember { StapelStrings { initialLocale = locale; register(CoreUiBundle); register(SearchUiBundle) } }
            val layout = stapelLayout(StapelDefaultTokens, width, input = StapelInput.Touch, platformTouchFloor = 48.dp)
            CompositionLocalProvider(
                LocalStapelErrorText provides ErrorTextResolver(searchErrorCatalogs()),
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalStapelAnalytics provides recorder,
            ) {
                val body: @Composable () -> Unit = { Box(Modifier.size(width, 720.dp)) { content() } }
                if (material) StapelMaterialTheme(mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
                else StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
            }
        }
    }

    private fun ComposeUiTest.eachVariant(block: (String) -> Unit) {
        for (m in listOf(false, true)) for (l in listOf("en", "ru")) for (scale in listOf(1f, 2f)) {
            material = m
            locale = l
            fontScale = scale
            waitForIdle()
            block("material=$m $l x$scale")
        }
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    private fun hit(id: String, promoted: Boolean = false) =
        SearchHit(id, JsonObject(mapOf("title" to JsonPrimitive("Item $id"), "price" to JsonPrimitive("1200"), "currency" to JsonPrimitive("EUR"))), promoted)

    private fun rows(ids: List<String>, append: AppendStatus = AppendStatus.EndReached, freshness: Freshness = Freshness.network(0)) =
        PagingState(Resource.Ready(ids.map { hit(it) }, freshness), append)

    private val facets = SearchFacets(
        groups = listOf(
            FacetGroup("brand", label = SearchText("Brand", false), counts = (1..9).associate { "b$it" to 10 - it }, order = 2),
            FacetGroup("model", label = SearchText("Model", false), dependsOn = "brand", gated = true, order = 3),
            FacetGroup("size", label = SearchText("Size", false), counts = mapOf("s" to 4), order = 4),
        ),
        axes = listOf(RangeAxis("price", SearchText("search.range.price", true), 5.0, 900.0, core = true, order = 1)),
    )

    private fun state(query: SearchQuery = SearchQuery(), results: PagingState<SearchHit> = rows(listOf("1", "2")), count: HitCount = HitCount.Exact(2)) =
        SearchState(query, query, results, count, facets, sort = query.sort ?: "relevance", input = query.text)

    private fun ComposeUiTest.board(initial: SearchState, draft: FilterDraftState = FilterDraftState(), onField: (SearchQuery) -> Unit = {}): (SearchState) -> Unit {
        var state by mutableStateOf(initial)
        show { SearchBoard(state, draft, { intents += it }, { drafts += it }, {}, SearchCardSlot.Default, onField) }
        return { state = it; waitForIdle() }
    }

    private fun ComposeUiTest.plain() {
        locale = "en"
        material = false
        fontScale = 1f
        waitForIdle()
    }

    @Test
    fun theBoardSaysWhatItFoundAndTheFieldLeadsToThePageToTypeOn() = runComposeUiTest {
        val opened = mutableListOf<SearchQuery>()
        val set = board(state(SearchQuery(text = "lamp"))) { opened += it }
        eachVariant { variant ->
            assertFalse(exists(SearchTestTags.HEADING), "$variant: the field says the words already")
            assertTrue(shows(if (locale == "ru") "2 объявления" else "2 results"), variant)
            assertFalse(onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty(), variant)
        }
        plain()
        tap(SearchTestTags.FIELD_BUTTON)
        assertEquals(listOf(SearchQuery(text = "lamp")), opened)
        assertEquals("search.field.opened", recorder.tracked.single().first)
        val before = onNodeWithTag(SearchTestTags.hit("1")).getUnclippedBoundsInRoot().top
        set(state().copy(query = SearchQuery(text = "next")))
        assertFalse(exists(SearchTestTags.COUNT), "the number of the previous search is not shown for this one")
        assertEquals(before, onNodeWithTag(SearchTestTags.hit("1")).getUnclippedBoundsInRoot().top, "nothing moves while the next one is read")
        set(state())
        assertTrue(shows("All listings"))
    }

    @Test
    fun aQuickFilterOpensAloneAndComesOffAtOnePress() = runComposeUiTest {
        val query = SearchQuery(filters = mapOf("brand" to listOf("b1", "b2")), ranges = mapOf("price" to SearchRange("10", null)))
        val set = board(state())
        assertTrue(shows("Price") && shows("Brand") && shows("Size"))
        assertFalse(shows("Model"), "nothing to pick from before its brand")
        onNodeWithTag(SearchTestTags.quick("brand")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(SearchQuery(), (drafts.single() as FilterDraftIntent.Open).query)
        set(state(query))
        assertTrue(shows("Price: from 10") && shows("Brand: 2") && shows("Filters (3)"))
        val order = listOf(SearchTestTags.FILTERS, SearchTestTags.quick("price"), SearchTestTags.quick("brand"), SearchTestTags.SORT, SearchTestTags.quick("size"))
        assertEquals(order, order.sortedBy { onNodeWithTag(it).getUnclippedBoundsInRoot().left }, "what is picked comes first")
        onNode(hasContentDescription("Remove filter Brand: 2")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(SearchIntent.Open(query.copy(filters = emptyMap())), intents.single())
        tap(SearchTestTags.RESET_ALL)
        assertEquals(SearchIntent.Open(SearchQuery()), intents.last())
    }

    @Test
    fun theSheetOfOneFilterShowsOnlyIt() = runComposeUiTest {
        var draft by mutableStateOf(FilterDraftState())
        show {
            SearchBoard(
                state(), draft, {}, { if (it is FilterDraftIntent.Open) draft = FilterDraftState(applied = it.query, draft = it.query, facets = facets) },
                {}, SearchCardSlot.Default, {},
            )
        }
        onNodeWithTag(SearchTestTags.quick("size")).performScrollTo().performClick()
        waitForIdle()
        assertTrue(exists(SearchTestTags.option("size", "s")))
        assertFalse(exists(SearchTestTags.option("brand", "b1")))
        draft = FilterDraftState()
        waitForIdle()
        onNodeWithTag(SearchTestTags.FILTERS).performScrollTo().performClick()
        waitForIdle()
        assertTrue(exists(SearchTestTags.option("brand", "b1")))
    }

    @Test
    fun aPlaceIsAlwaysInSightByNameAndComesOffAtOnePress() = runComposeUiTest {
        val area = SearchArea.Around(1.0, 2.0, 25.0)
        val query = SearchQuery(area = area, sort = "distance", filters = mapOf("size" to listOf("s")))
        val remembered = mutableListOf<PlaceChoice?>()
        val places = object : SearchPlaces {
            override suspend fun find(text: String) = StapelResult.Ok(emptyList<SearchPlace>())
            override suspend fun here(): HereAnswer = HereAnswer.Denied
            override suspend fun nameOf(area: SearchArea.Around): String? = "Northport"
            override fun last(): PlaceChoice? = null
            override fun remember(choice: PlaceChoice?) {
                remembered += choice
            }
        }
        var known by mutableStateOf(false)
        show {
            CompositionLocalProvider(LocalSearchPlaces provides if (known) places else null) {
                SearchBoard(state(query), FilterDraftState(), { intents += it }, {}, {}, SearchCardSlot.Default, {})
            }
        }
        assertTrue(shows("Within 25 km"))
        known = true
        waitForIdle()
        assertTrue(shows("Northport, 25 km around"))
        onNode(hasContentDescription("Remove filter Northport, 25 km around")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(SearchIntent.Open(query.withArea(null).withSort(null)), intents.single())
        assertEquals(listOf<PlaceChoice?>(null), remembered)
        tap(SearchTestTags.RESET_ALL)
        assertEquals(SearchIntent.Open(SearchQuery()), intents.last(), "an order by distance goes with the place")
    }

    @Test
    fun nothingFoundNamesWhatToLoosenThePlaceFirst() = runComposeUiTest {
        val area = SearchArea.Around(1.0, 2.0, 25.0)
        val query = SearchQuery(text = "lamp", area = area, filters = mapOf("size" to listOf("s")))
        val nothing = rows(emptyList())
        val set = board(state(query, nothing, HitCount.Exact(0)))
        eachVariant { variant -> assertTrue(shows(if (locale == "ru") "Рядом ничего нет: В радиусе 25 км" else "Nothing around here: Within 25 km"), variant) }
        plain()
        val inside = hasAnyAncestor(hasTestTag(SearchTestTags.EMPTY))
        assertEquals(1, onAllNodes(inside and hasText("Size: s")).fetchSemanticsNodes().size)
        onNode(hasClickAction() and hasText("Search anywhere")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(SearchIntent.Open(query.withArea(null)), intents.single())
        set(state(query.withArea(null), nothing, HitCount.Exact(0)))
        assertTrue(shows("Take off one of these:"))
        set(state(SearchQuery(text = "lamp"), nothing, HitCount.Exact(0)))
        assertTrue(shows("Check the spelling or use fewer words"))
    }

    @Test
    fun aPlaceIsChosenByNameOrByTheDeviceAndEveryRefusalSaysWhatToDo() = runComposeUiTest {
        val north = SearchPlace("Northport", 60.0, 30.0, "North")
        val taken = mutableListOf<PlaceChoice?>()
        val placed = mutableListOf<SearchPlaceIntent>()
        var state by mutableStateOf(SearchPlaceState())
        show { PlaceSheetContent(state, { placed += it }, { taken += it }, {}) }
        tap(SearchTestTags.PLACE_HERE)
        assertEquals(SearchPlaceIntent.Here, placed.last())
        val sentences = listOf(HereAnswer.Denied, HereAnswer.SwitchedOff, HereAnswer.TimedOut, HereAnswer.NoCity).map {
            state = state.copy(trouble = it)
            waitForIdle()
            onNode(hasTestTag(SearchTestTags.PLACE_TROUBLE) or hasAnyAncestor(hasTestTag(SearchTestTags.PLACE_TROUBLE)) and hasText("above", substring = true), useUnmergedTree = true)
                .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { t -> t.text }
        }
        assertEquals(4, sentences.toSet().size)
        onNode(hasSetTextAction()).performTextReplacement("nor")
        waitForIdle()
        assertEquals(SearchPlaceIntent.Type("nor"), placed.last())
        state = SearchPlaceState(input = "nor", found = listOf(north))
        waitForIdle()
        assertTrue(shows("North"))
        tap(SearchTestTags.place(0))
        assertEquals(SearchPlaceIntent.Pick(north), placed.last())
        state = SearchPlaceState(input = "Northport", inputEdition = 1, place = north, radiusKm = 7.0)
        waitForIdle()
        assertTrue(shows("7 km"), "a radius that came with a link")
        onNodeWithTag(SearchTestTags.radius("50")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(SearchPlaceIntent.Radius(50.0), placed.last())
        tap(SearchTestTags.PLACE_APPLY)
        tap(SearchTestTags.PLACE_EVERYWHERE)
        assertEquals(listOf(PlaceChoice(north, 7.0), null), taken)
        assertEquals(listOf("search.place.asked", "search.place.chosen", "search.place.chosen"), recorder.tracked.map { it.first })
    }

    @Test
    fun numbersAreGroupedOnceTheFieldIsLeftAndFiltersThatLeaveNothingAreAQuietButton() = runComposeUiTest {
        var draft by mutableStateOf(FilterDraftState(SearchQuery(), SearchQuery(), facets, HitCount.Exact(5)))
        val sent = mutableListOf<FilterDraftIntent>()
        show { SearchBoard(state(), draft, {}, { sent += it }, {}, SearchCardSlot.Default, {}) }
        assertTrue(shows("Show 5 results"))
        fun written(tag: String) = onNode(hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        val from = SearchTestTags.from("price")
        onNode(hasSetTextAction() and (hasTestTag(from) or hasAnyAncestor(hasTestTag(from)))).performTextInput("20000")
        waitForIdle()
        assertEquals("20000", written(from), "nothing moves under the caret")
        onNode(hasSetTextAction() and (hasTestTag(SearchTestTags.to("price")) or hasAnyAncestor(hasTestTag(SearchTestTags.to("price"))))).performClick()
        waitForIdle()
        assertEquals("20\u202F000", written(from))
        assertEquals(FilterDraftIntent.Narrow("price", SearchRange("20000", null)), sent.last())
        assertEquals(1, sent.size, "the spaces are no change of the search")
        val to = onNode(hasSetTextAction() and (hasTestTag(SearchTestTags.to("price")) or hasAnyAncestor(hasTestTag(SearchTestTags.to("price")))))
        to.performTextInput("25000,5")
        onNode(hasSetTextAction() and (hasTestTag(from) or hasAnyAncestor(hasTestTag(from)))).performClick()
        waitForIdle()
        assertEquals("25\u202F000.5", written(SearchTestTags.to("price")), "a comma is as good as a point")
        assertEquals(FilterDraftIntent.Narrow("price", SearchRange("20000", "25000.5")), sent.last())
        draft = draft.copy(count = HitCount.Exact(0))
        waitForIdle()
        assertTrue(shows("Nothing found"))
        onNodeWithTag(SearchTestTags.APPLY).performClick()
        assertEquals(FilterDraftIntent.Confirm, sent.last())
    }

    @Test
    fun aWideWindowHasTheFiltersBesideTheResultsAndTheyApplyAsTheyAreTouched() = runComposeUiTest {
        width = 1024.dp
        val set = board(state())
        assertTrue(exists(SearchTestTags.RAIL))
        val first = onNodeWithTag(SearchTestTags.hit("1")).getUnclippedBoundsInRoot().top
        assertFalse(exists(SearchTestTags.FILTERS) || exists(SearchTestTags.quick("brand")), "the row does not repeat them")
        onNodeWithTag(SearchTestTags.GRID).performTouchInput { swipeUp(startY = 600f, endY = 300f, durationMillis = 1_000) }
        waitForIdle()
        tap(SearchTestTags.option("size", "s"))
        val sized = SearchQuery(filters = mapOf("size" to listOf("s")))
        assertEquals(SearchIntent.Open(sized), intents.single())
        set(state(sized))
        assertTrue(exists(SearchTestTags.applied("size", "s")), "what is picked is over the results too")
        assertEquals(first, onNodeWithTag(SearchTestTags.hit("1")).getUnclippedBoundsInRoot().top, "and pushes nothing down")
        onNodeWithTag(SearchTestTags.from("price")).performTextInput("1")
        mainClock.advanceTimeBy(200)
        onNodeWithTag(SearchTestTags.from("price")).performTextInput("0")
        mainClock.advanceTimeBy(200)
        assertEquals(1, intents.size, "nothing while the typing goes on")
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(SearchIntent.Open(sized.copy(ranges = mapOf("price" to SearchRange("10", null)))), intents.last())
        assertEquals(2, intents.size)
        assertTrue(drafts.isEmpty())
    }

    @Test
    fun theFiltersBesideTheResultsScrollWithThePage() = runComposeUiTest {
        width = 1024.dp
        val set = board(state(results = rows((1..60).map { "$it" })))
        fun top(tag: String) = onNodeWithTag(tag).getUnclippedBoundsInRoot().top
        val rail = top(SearchTestTags.RAIL)
        val hit = top(SearchTestTags.hit("1"))
        onNodeWithTag(SearchTestTags.GRID).performTouchInput { swipeUp(startY = 600f, endY = 500f, durationMillis = 1_000) }
        waitForIdle()
        assertTrue(top(SearchTestTags.RAIL) < rail)
        assertEquals((hit - top(SearchTestTags.hit("1"))).value, (rail - top(SearchTestTags.RAIL)).value, 1f)
        onNodeWithTag(SearchTestTags.GRID).performScrollToIndex(40)
        repeat(12) { onNodeWithTag(SearchTestTags.GRID).performTouchInput { swipeDown() } }
        waitForIdle()
        assertEquals(rail.value, top(SearchTestTags.RAIL).value, 1f, "back at the top with the page")
        // Two results are shorter than the filters: the page still goes on to the last of them.
        set(state())
        repeat(6) { onNodeWithTag(SearchTestTags.GRID).performTouchInput { swipeUp() } }
        waitForIdle()
        assertTrue(onNodeWithTag(SearchTestTags.RAIL).getUnclippedBoundsInRoot().bottom <= 720.dp)
    }

    private val names = SearchCategoryNames { mapOf("1" to "Home", "1/12" to "Furniture", "1/12/67" to "Sofas", "2/5" to "Shops")[it] }
    private val sectioned = facets.copy(sections = listOf(SectionCount("1/12/67", 7), SectionCount("2/5", 2)), sectionsComplete = true)

    private fun ComposeUiTest.sections(initial: SearchState, draft: FilterDraftState = FilterDraftState()): (SearchState) -> Unit {
        var state by mutableStateOf(initial)
        show {
            CompositionLocalProvider(LocalSearchCategoryNames provides names) {
                SearchBoard(state, draft, { intents += it }, { drafts += it }, {}, SearchCardSlot.Default, {})
            }
        }
        return { state = it; waitForIdle() }
    }

    @Test
    fun whereTheResultsLieIsOfferedOverThemUntilACategoryIsChosen() = runComposeUiTest {
        val text = SearchQuery(text = "sofa")
        val set = sections(state(text).copy(facets = sectioned))
        assertTrue(shows("Sofas 7") && shows("Shops 2") && shows("Section"))
        tap(SearchTestTags.found("1/12/67"))
        val sofas = text.copy(category = "1/12/67")
        assertEquals(SearchIntent.Open(sofas), intents.single())
        val inside = SearchQuery(text = "sofa", category = "1/12/67", filters = mapOf("size" to listOf("s")))
        set(state(inside).copy(facets = sectioned))
        assertFalse(exists(SearchTestTags.found("2/5")))
        assertTrue(shows("Sofas"))
        onNodeWithContentDescription("Remove filter Sofas").performClick()
        waitForIdle()
        assertEquals(SearchIntent.Open(text), intents.last(), "its own filters go with it")
        set(state(SearchQuery()).copy(facets = sectioned))
        assertFalse(exists(SearchTestTags.found("1/12/67")), "nothing was searched for: the sections wait among the filters")
    }

    @Test
    fun theFiltersBeginWithTheWayThroughTheCategories() = runComposeUiTest {
        width = 1024.dp
        val set = sections(state().copy(facets = sectioned))
        assertFalse(exists(SearchTestTags.section(null)))
        assertTrue(exists(SearchTestTags.section("1")) && exists(SearchTestTags.section("2")) && shows("7"))
        tap(SearchTestTags.section("1"))
        assertEquals(SearchIntent.Open(SearchQuery(category = "1")), intents.last())
        val part = facets.copy(sections = listOf(SectionCount("1/12/67", 70)), within = "1/12")
        set(state(SearchQuery(category = "1/12")).copy(facets = part))
        assertFalse(shows("70"), "a number that leaves results out is not shown")
        tap(SearchTestTags.section("1"))
        assertEquals(SearchIntent.Open(SearchQuery(category = "1")), intents.last(), "a step up")
        tap(SearchTestTags.section("1/12/67"))
        assertEquals(SearchIntent.Open(SearchQuery(category = "1/12/67")), intents.last())
        tap(SearchTestTags.section(null))
        assertEquals(SearchIntent.Open(SearchQuery()), intents.last())
        assertTrue(exists(SearchTestTags.SECTION), "and it can be taken off over the results")
    }

    @Test
    fun theSheetHasTheCategoriesOverTheOtherFilters() = runComposeUiTest {
        val draft = FilterDraftState(SearchQuery(), SearchQuery(), sectioned, HitCount.Exact(9))
        sections(state().copy(facets = sectioned), draft)
        assertTrue(exists(SearchTestTags.section("1")) && exists(SearchTestTags.from("price")))
        tap(SearchTestTags.section("2"))
        assertEquals(FilterDraftIntent.Enter("2"), drafts.last())
    }

    private fun ComposeUiTest.start(
        initial: SearchBoxState = SearchBoxState(), within: SearchQuery = SearchQuery(), recent: List<String> = emptyList(),
        boxes: MutableList<SearchBoxIntent> = mutableListOf(), searched: MutableList<SearchQuery> = mutableListOf(), onForget: () -> Unit = {},
    ): (SearchBoxState) -> Unit {
        var state by mutableStateOf(initial)
        show { SearchStartContent(state, within, { boxes += it }, { searched += it }, {}, recent = recent, onForget = onForget) { StapelText("ideas") } }
        waitForIdle()
        return { state = it; waitForIdle() }
    }

    @Test
    fun thePageToTypeOnIsReadyForTypingAndOffersWhatWasSearchedFor() = runComposeUiTest {
        val searched = mutableListOf<SearchQuery>()
        var forgotten = 0
        start(within = SearchQuery(category = "3/7"), recent = listOf("lamp", "chair"), searched = searched) { forgotten++ }
        onNode(hasSetTextAction()).assertIsFocused()
        eachVariant { variant -> assertTrue(shows("lamp") && shows("ideas") && shows(if (locale == "ru") "Недавние запросы" else "Recent searches"), variant) }
        plain()
        tap(SearchTestTags.recent(1))
        assertEquals(listOf(SearchQuery(text = "chair", category = "3/7")), searched)
        onNode(hasClickAction() and hasText("Clear")).performClick()
        waitForIdle()
        assertEquals(1, forgotten)
        assertEquals(listOf("search.recent.taken", "search.recent.cleared"), recorder.tracked.map { it.first })
    }

    @Test
    fun whileTypingTextsAndCategoriesStandApart() = runComposeUiTest {
        val section = SuggestedCategory(7, "Lamps", listOf("Home", "Lamps"), "3/7", "", 21)
        val boxes = mutableListOf<SearchBoxIntent>()
        val searched = mutableListOf<SearchQuery>()
        val within = SearchQuery(text = "old", category = "3/7", filters = mapOf("size" to listOf("s")))
        val set = start(SearchBoxState("old"), within, listOf("chair"), boxes, searched)
        assertFalse(shows("chair") || shows("ideas"), "the text of the search is being changed")
        onNode(hasSetTextAction()).performTextReplacement("lamp")
        waitForIdle()
        assertEquals(SearchBoxIntent.Type("lamp"), boxes.last())
        val first = onNodeWithTag(SearchTestTags.START_TEXT).getUnclippedBoundsInRoot().top
        set(SearchBoxState("lamp", suggestions = SearchSuggestions(listOf(section, section.copy(id = 9, count = 0), section.copy(id = 8, path = listOf("Home", "Garden", "Lamps"), count = 3), section.copy(id = 6, path = listOf("Home", "Kitchen", "Lamps"), count = 2)), listOf("lamp", "lamp shade"))))
        assertEquals(first, onNodeWithTag(SearchTestTags.START_TEXT).getUnclippedBoundsInRoot().top, "the offers push nothing")
        assertTrue(shows("lamp shade") && shows("Sections") && shows("21 listings · Home") && shows("3 listings · Garden") && shows("2 listings · Kitchen"))
        assertFalse(exists(SearchTestTags.category(9)), "a section with nothing in it is no way on")
        tap(SearchTestTags.term(0))
        tap(SearchTestTags.category(7))
        tap(SearchTestTags.START_TEXT)
        assertEquals(listOf(SearchBoxIntent.Submit("lamp shade"), SearchBoxIntent.Enter(section), SearchBoxIntent.Submit("lamp")), boxes.takeLast(3))
        tap(SearchTestTags.START_EVERYWHERE)
        assertEquals(listOf(SearchQuery(text = "lamp")), searched)
        tap(SearchTestTags.CLEAR)
        assertTrue(shows("chair") && shows("ideas"))
        onNode(hasSetTextAction()).performImeAction()
        waitForIdle()
        assertEquals(SearchBoxIntent.Submit(""), boxes.last())
    }
}
