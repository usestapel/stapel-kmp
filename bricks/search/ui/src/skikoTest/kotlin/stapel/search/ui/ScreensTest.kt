package stapel.search.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.i18n.CoreUiBundle
import stapel.i18n.CoreUiStrings
import stapel.i18n.StapelStrings
import stapel.mvi.paging.AppendStatus
import stapel.mvi.paging.PagingState
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.ServerRefusal
import stapel.result.TransportFailure
import stapel.result.state.Freshness
import stapel.result.state.Resource
import stapel.result.text.ErrorTextResolver
import stapel.runtime.Analytics
import stapel.search.error.SearchError
import stapel.search.facet.ActiveFilter
import stapel.search.facet.toggle
import stapel.search.model.FacetGroup
import stapel.search.model.HitCount
import stapel.search.model.RangeAxis
import stapel.search.model.SearchArea
import stapel.search.model.SearchCategory
import stapel.search.model.SearchFacets
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchSuggestions
import stapel.search.model.SearchText
import stapel.search.model.SuggestedCategory
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchIntent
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The default screens under both skins and locales: what they draw, emit and record. */
@OptIn(ExperimentalTestApi::class)
class ScreensTest {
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
    private val intents = mutableListOf<SearchIntent>()
    private val drafts = mutableListOf<FilterDraftIntent>()

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        key(material, locale) {
            val strings = remember { StapelStrings { initialLocale = locale; register(CoreUiBundle); register(SearchUiBundle) } }
            val layout = stapelLayout(StapelDefaultTokens, 360.dp, input = StapelInput.Touch, platformTouchFloor = 48.dp)
            CompositionLocalProvider(
                LocalStapelErrorText provides ErrorTextResolver(searchErrorCatalogs()),
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalStapelAnalytics provides recorder,
            ) {
                val body: @Composable () -> Unit = { Box(Modifier.size(360.dp, 720.dp)) { content() } }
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

    private fun ComposeUiTest.showSearch(
        initial: SearchState,
        draft: FilterDraftState = FilterDraftState(),
        onOpen: ((SearchHit) -> Unit)? = {},
        card: SearchCardSlot = SearchCardSlot.Default,
    ): (SearchState) -> Unit {
        var state by mutableStateOf(initial)
        show { SearchScreen(state, draft, { intents += it }, { drafts += it }, onOpen, card) }
        return { state = it; waitForIdle() }
    }

    @Test
    fun resultsAreCountedAndACardOpensOnce() = runComposeUiTest {
        val opened = mutableListOf<SearchHit>()
        showSearch(state(), onOpen = { opened += it })
        eachVariant { variant ->
            assertTrue(exists(SearchTestTags.hit("1")) && shows("Item 1"), variant)
            assertTrue(shows(if (locale == "ru") "2 объявления" else "2 results"), variant)
        }
        fontScale = 1f
        waitForIdle()
        tap(SearchTestTags.hit("1"))
        assertEquals(listOf("1"), opened.map { it.id })
        assertEquals(listOf("search.result.opened" to mapOf("id" to "1", "promoted" to "false")), recorder.tracked.toList())
    }

    @Test
    fun aFloorIsWrittenAsOneAndAnUnknownCountIsNotWritten() = runComposeUiTest {
        val set = showSearch(state(count = HitCount.AtLeast(1000)))
        assertTrue(shows("1000+ results"))
        set(state(count = HitCount.Unknown))
        assertFalse(exists(SearchTestTags.COUNT))
        set(state().copy(query = SearchQuery(text = "next")))
        assertFalse(exists(SearchTestTags.COUNT), "a count of the previous search is not shown for this one")
    }

    @Test
    fun aPaidPlacementSaysSoAndOnlyIt() = runComposeUiTest {
        val results = PagingState(Resource.Ready(listOf(hit("1", promoted = true), hit("2")), Freshness.network(0)), AppendStatus.EndReached)
        showSearch(state(results = results))
        assertEquals(1, onAllNodes(hasText("Promoted"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun theHostsCardGetsTheRow() = runComposeUiTest {
        val opened = mutableListOf<String>()
        showSearch(
            state(), onOpen = { opened += it.id },
            card = { hit, onOpen ->
                StapelText("mine ${hit.field("price")} ${hit.id}")
                if (hit.id == "2") onOpen?.invoke()
            },
        )
        assertTrue(shows("mine 1200 1"))
        assertEquals("2", opened.first())
        assertFalse(exists(SearchTestTags.hit("1")))
    }

    @Test
    fun typingAndTheSearchKeyReachThePresenter() = runComposeUiTest {
        val set = showSearch(state())
        val field = onNode(hasSetTextAction())
        field.performTextInput("lamp")
        waitForIdle()
        assertEquals(SearchIntent.Type("lamp"), intents.last())
        field.performImeAction()
        waitForIdle()
        assertEquals(SearchIntent.Submit("lamp"), intents.last())
        set(state().copy(input = "la"))
        assertTrue(shows("lamp"), "a state behind the typing does not touch the field")
        set(state().copy(input = "chair", inputEdition = 1))
        assertTrue(shows("chair"))
        assertEquals(SearchIntent.Submit("lamp"), intents.last(), "text set from outside is not typed")
    }

    @Test
    fun suggestionsLeadToATextOrACategoryAndCanBePutAway() = runComposeUiTest {
        val section = SuggestedCategory(7, "Lamps", listOf("Home", "Lamps"), "3/7", "", 21)
        val offered = state().copy(suggestions = SearchSuggestions(listOf(section), listOf("lamp shade")))
        showSearch(offered)
        eachVariant { variant ->
            assertTrue(exists(SearchTestTags.SUGGESTIONS) && shows("Home"), variant)
            assertTrue(shows(if (locale == "ru") "21 объявление" else "21 listings"), variant)
        }
        fontScale = 1f
        waitForIdle()
        onNodeWithTag(SearchTestTags.category(7)).performClick()
        onNodeWithTag(SearchTestTags.term(0)).performClick()
        waitForIdle()
        assertEquals(listOf(SearchIntent.Enter(section), SearchIntent.Submit("lamp shade")), intents.toList())
        assertEquals(listOf("category", "text"), recorder.tracked.map { it.second["kind"] })
    }

    @Test
    fun everyAppliedFilterIsAChipThatComesOffAlone() = runComposeUiTest {
        val query = SearchQuery(
            filters = mapOf("brand" to listOf("b1")), ranges = mapOf("price" to SearchRange("10", null)), area = SearchArea.Around(1.0, 2.0, 5.0),
        )
        showSearch(state(query))
        eachVariant { variant ->
            assertTrue(shows("Brand: b1"), variant)
            assertTrue(shows(if (locale == "ru") "Цена: от 10" else "Price: from 10"), variant)
            assertTrue(shows(if (locale == "ru") "В радиусе 5 км" else "Within 5 km"), variant)
        }
        locale = "en"
        fontScale = 1f
        waitForIdle()
        onNode(hasContentDescription("Remove filter Brand: b1")).performClick()
        waitForIdle()
        assertEquals(SearchIntent.Remove(ActiveFilter.Value("brand", "b1", SearchText("b1", false))), intents.single())
        assertEquals(listOf("search.filter.removed" to mapOf("filter" to "brand")), recorder.tracked.toList())
        onNodeWithTag(SearchTestTags.CLEAR_ALL).performScrollTo().performClick()
        waitForIdle()
        assertEquals(SearchIntent.ClearFilters, intents.last())
    }

    @Test
    fun theCategoryOfASearchIsAChipAndTheOneOfAPageIsNot() = runComposeUiTest {
        val query = SearchQuery(category = "3/7")
        var state by mutableStateOf(state(query))
        var feed by mutableStateOf(false)
        var named by mutableStateOf(false)
        val names = SearchCategoryNames { path -> if (path == "3/7") "Lamps & lights" else null }
        show {
            CompositionLocalProvider(LocalSearchCategoryNames provides if (named) names else SearchCategoryNames.None) {
                if (feed) DefaultSearchScreens.Feed(state, FilterDraftState(), { intents += it }, { drafts += it }, null, SearchCardSlot.Default)
                else DefaultSearchScreens.Results(state, FilterDraftState(), { intents += it }, { drafts += it }, null, SearchCardSlot.Default)
            }
        }
        assertTrue(shows("Category: 3/7"), "nobody named it yet")
        state = state.copy(category = SearchCategory("3/7", listOf("home", "lamps")))
        eachVariant { variant -> assertTrue(shows(if (locale == "ru") "Категория: lamps" else "Category: lamps"), variant) }
        locale = "en"
        fontScale = 1f
        waitForIdle()
        onNode(hasContentDescription("Remove filter Category: lamps")).performClick()
        waitForIdle()
        assertEquals("3/7", ((intents.single() as SearchIntent.Remove).filter as ActiveFilter.Category).category)
        assertEquals(listOf("search.filter.removed" to mapOf("filter" to "category")), recorder.tracked.toList())
        named = true
        waitForIdle()
        assertTrue(shows("Category: Lamps & lights"), "an app with a catalogue names it")
        feed = true
        waitForIdle()
        assertFalse(exists(SearchTestTags.CATEGORY))
        assertTrue(exists(SearchTestTags.GRID))
    }

    @Test
    fun theOrderIsChosenAndDistanceNeedsAPoint() = runComposeUiTest {
        val set = showSearch(state())
        tap(SearchTestTags.SORT)
        assertTrue(shows("Newest first"))
        assertFalse(shows("Nearest first"))
        onNode(hasClickAction() and hasText("Newest first")).performClick()
        waitForIdle()
        assertEquals(SearchIntent.Sort("newest"), intents.single())
        assertEquals(listOf("search.sort.chosen" to mapOf("sort" to "newest")), recorder.tracked.toList())
        set(state(SearchQuery(area = SearchArea.Around(1.0, 2.0))))
        tap(SearchTestTags.SORT)
        assertTrue(shows("Nearest first"))
    }

    @Test
    fun theFiltersOpenOverTheSearchOnScreen() = runComposeUiTest {
        val query = SearchQuery(text = "lamp")
        val set = showSearch(state(query))
        tap(SearchTestTags.FILTERS)
        assertEquals(listOf<FilterDraftIntent>(FilterDraftIntent.Open(query, facets, HitCount.Exact(2))), drafts.toList())
        set(state(query).copy(input = "lamp sha"))
        tap(SearchTestTags.FILTERS)
        assertEquals(FilterDraftIntent.Open(SearchQuery(text = "lamp sha"), null), drafts.last(), "text not searched for yet is part of the draft")
        set(state(query).copy(answered = SearchQuery()))
        tap(SearchTestTags.FILTERS)
        assertEquals(FilterDraftIntent.Open(query, null), drafts.last(), "the filters of another search are not handed over")
        val failed = PagingState<SearchHit>(Resource.Failed(SearchError.of(TransportFailure.Offline("test"))))
        set(state(query, failed).copy(answered = SearchQuery()))
        tap(SearchTestTags.FILTERS)
        assertEquals(listOf<FilterDraftIntent>(FilterDraftIntent.Open(query, null)), drafts.drop(3))
    }

    @Test
    fun aSheetWithoutFiltersSaysWhyAndAsksAgain() = runComposeUiTest {
        val query = SearchQuery(filters = mapOf("size" to listOf("s")))
        var draft by mutableStateOf(FilterDraftState(query, query, describing = true))
        show { FilterPanel(draft, { drafts += it }) }
        waitForIdle()
        assertFalse(exists(SearchTestTags.option("size", "s")) || shows("This search offers no filters"))
        draft = FilterDraftState(query, query, error = SearchError.of(TransportFailure.Offline("test")))
        waitForIdle()
        assertTrue(exists(SearchTestTags.FILTERS_ERROR) && exists(SearchTestTags.option("size", "s")))
        onNode(hasText(StapelStrings { initialLocale = "en"; register(CoreUiBundle) }.t(CoreUiStrings.Retry))).performClick()
        waitForIdle()
        assertEquals(listOf<FilterDraftIntent>(FilterDraftIntent.Retry), drafts.toList())
        assertEquals("search.load.retried" to mapOf("part" to "filters"), recorder.tracked.single())
    }

    @Test
    fun theSheetEditsADraftAndNamesItsCount() = runComposeUiTest {
        val query = SearchQuery()
        var draft by mutableStateOf(FilterDraftState(query, query, facets, HitCount.Exact(21)))
        show {
            SearchScreen(
                state(query), draft, { intents += it },
                { intent ->
                    drafts += intent
                    if (intent is FilterDraftIntent.Toggle) draft = draft.copy(draft = facets.toggle(draft.draft, intent.slug, intent.value), counting = true)
                },
                {}, SearchCardSlot.Default,
            )
        }
        eachVariant { variant ->
            assertTrue(exists(SearchTestTags.SHEET), variant)
            assertTrue(shows(if (locale == "ru") "Показать 21 объявление" else "Show 21 results"), variant)
            assertTrue(shows(if (locale == "ru") "Сначала выберите: Brand" else "Choose Brand first"), variant)
            val checked = onAllNodes(isToggleable()).fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.ToggleableState)?.name }
            assertTrue(checked.isNotEmpty() && checked.all { it == "Off" }, "$variant: nothing is picked beforehand, a lone value included")
        }
        locale = "en"
        fontScale = 1f
        waitForIdle()
        assertFalse(exists(SearchTestTags.option("brand", "b9")), "a long list is folded")
        onNodeWithTag(SearchTestTags.fold("brand")).performScrollTo().performClick()
        waitForIdle()
        onNode(hasTestTag(SearchTestTags.option("brand", "b9"))).performScrollTo().performClick()
        waitForIdle()
        assertEquals(FilterDraftIntent.Toggle("brand", "b9"), drafts.last())
        assertTrue(shows("Show results"), "no number while it is read again")
        tap(SearchTestTags.fold("brand"))
        assertTrue(exists(SearchTestTags.option("brand", "b9")), "a picked value is never folded away")
        assertEquals(emptyList(), intents.toList(), "nothing reaches the search")
        tap(SearchTestTags.APPLY)
        assertEquals(FilterDraftIntent.Confirm, drafts.last())
        assertEquals("search.filters.applied" to mapOf("count" to "1"), recorder.tracked.last())
    }

    @Test
    fun onAShortScreenTheLastFilterIsReachedAndTheButtonsStay() = runSkikoComposeUiTest(size = Size(360f, 480f), density = Density(1f)) {
        val query = SearchQuery()
        show { SearchScreen(state(query), FilterDraftState(query, query, facets, HitCount.Exact(21)), {}, {}, {}, SearchCardSlot.Default) }
        for (skin in listOf(false, true)) {
            material = skin
            waitForIdle()
            onNodeWithTag(SearchTestTags.APPLY).assertIsDisplayed()
            // The filters scroll themselves: a dialog that scrolls its content too would take the drag from them.
            val scrolls = hasAnyDescendant(hasTestTag(SearchTestTags.option("size", "s"))) and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
            assertEquals(1, onAllNodes(scrolls, useUnmergedTree = true).fetchSemanticsNodes().size, "one scroll around the filters (material=$skin)")
            onNodeWithTag(SearchTestTags.option("size", "s")).assertIsNotDisplayed()
            onNodeWithTag(SearchTestTags.option("size", "s")).performScrollTo().assertIsDisplayed()
            onNodeWithTag(SearchTestTags.APPLY).assertIsDisplayed()
        }
    }

    @Test
    fun aRangeIsNarrowedAsItIsTypedAndTheFieldsKeepThePersonsText() = runComposeUiTest {
        val query = SearchQuery()
        var draft by mutableStateOf(FilterDraftState(query, query, facets, HitCount.Exact(21)))
        show {
            FilterPanel(draft, { intent ->
                drafts += intent
                if (intent is FilterDraftIntent.Narrow) draft = draft.copy(draft = draft.draft.withRange(intent.slug, intent.range))
            })
        }
        fun field(tag: String) = onNode(hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))))
        field(SearchTestTags.from("price")).performTextInput("500")
        waitForIdle()
        field(SearchTestTags.to("price")).performTextInput("10")
        waitForIdle()
        assertEquals(SearchRange("10", "500"), draft.draft.ranges["price"], "reversed ends are read the right way round")
        assertTrue(shows("500") && shows("10"))
        draft = draft.copy(draft = SearchQuery(), edition = draft.edition + 1)
        waitForIdle()
        assertFalse(shows("500"), "clearing the draft empties the fields")
    }

    /** A price field over a draft kept as the presenter keeps it. */
    private fun ComposeUiTest.showPrice(): Pair<() -> SearchRange?, (String) -> Unit> {
        val query = SearchQuery()
        var draft by mutableStateOf(FilterDraftState(query, query, facets, HitCount.Exact(21)))
        show {
            FilterPanel(draft, { intent ->
                if (intent is FilterDraftIntent.Narrow) draft = draft.copy(draft = draft.draft.withRange(intent.slug, intent.range))
            })
        }
        val tag = hasTestTag(SearchTestTags.from("price"))
        return Pair({ draft.draft.ranges["price"] }, { text ->
            onNode(hasSetTextAction() and (tag or hasAnyAncestor(tag))).performTextInput(text)
            waitForIdle()
        })
    }

    @Test
    fun aDecimalCanBeTypedCharacterByCharacter() = runComposeUiTest {
        val (range, type) = showPrice()
        "1.5".forEach { type(it.toString()) }
        assertTrue(shows("1.5"))
        assertEquals(SearchRange("1.5", null), range())
    }

    @Test
    fun aDecimalCommaIsAcceptedAsItIsTyped() = runComposeUiTest {
        val (range, type) = showPrice()
        "1,5".forEach { type(it.toString()) }
        assertTrue(shows("1,5"))
        assertEquals(SearchRange("1.5", null), range())
    }

    @Test
    fun pastedTextThatIsNoNumberStaysAndNarrowsNothing() = runComposeUiTest {
        val (range, type) = showPrice()
        type("7")
        type(" to 9 euros")
        assertTrue(shows("7 to 9 euros"))
        assertEquals(null, range())
    }

    @Test
    fun anEmptyAnswerOffersTheWaysOutItHas() = runComposeUiTest {
        val empty = rows(emptyList())
        val set = showSearch(state(SearchQuery(text = "x"), empty, HitCount.Exact(0)))
        eachVariant { variant -> assertTrue(exists(SearchTestTags.EMPTY) && !shows("Search anywhere"), variant) }
        locale = "en"
        fontScale = 1f
        val area = SearchArea.Around(1.0, 2.0)
        set(state(SearchQuery(filters = mapOf("brand" to listOf("b1")), area = area), empty, HitCount.Exact(0)))
        onNode(hasText("Clear all filters (1)")).performClick()
        onNode(hasText("Search anywhere")).performClick()
        waitForIdle()
        assertEquals(listOf(SearchIntent.ClearFilters, SearchIntent.Remove(ActiveFilter.Place(area))), intents.toList())
        set(state(SearchQuery(text = "y"), empty).copy(answered = SearchQuery(text = "x")))
        assertFalse(exists(SearchTestTags.EMPTY), "an answer still awaited is not an empty one")
    }

    @Test
    fun failuresKeepWhatIsHeldAndOfferARetry() = runComposeUiTest {
        val offline = SearchError.of(TransportFailure.Offline("test"))
        val set = showSearch(state(results = PagingState(Resource.Failed(offline))))
        val retry = StapelStrings { initialLocale = "en"; register(CoreUiBundle) }.t(CoreUiStrings.Retry)
        assertTrue(exists(SearchTestTags.ERROR))
        onNode(hasText(retry)).performClick()
        set(state(results = rows(listOf("1"), freshness = Freshness.network(0).copy(refreshError = offline))))
        assertTrue(exists(SearchTestTags.STALE) && exists(SearchTestTags.hit("1")))
        onNode(hasText(retry)).performClick()
        set(state(results = rows(listOf("1"), AppendStatus.Failed(offline))))
        assertTrue(exists(SearchTestTags.APPEND) && exists(SearchTestTags.hit("1")))
        onNode(hasText(retry)).performClick()
        waitForIdle()
        assertEquals(List(3) { SearchIntent.Retry }, intents.toList<SearchIntent>())
        assertEquals(listOf("first", "refresh", "next"), recorder.tracked.map { it.second["part"] })
        val window = SearchError.of(ServerRefusal(ErrorEnvelope(ErrorCode("error.400.search_window_exceeded"), 400, ErrorParams(emptyMap()))))
        set(state(results = rows(listOf("1"), AppendStatus.Failed(window))))
        assertTrue(shows("This page is deeper than the search can go. Narrow the search instead of paging further."))
        assertFalse(shows(retry), "asking again would change nothing")
    }

    @Test
    fun theNextPageIsAskedForNearTheEndAndAnotherSearchStartsAtTheTop() = runComposeUiTest {
        val many = (1..60).map { "$it" }
        val plain = SearchCardSlot { hit, _ -> StapelText(hit.id, Modifier.fillMaxWidth().height(100.dp)) }
        val set = showSearch(state(SearchQuery(text = "a"), rows(many, AppendStatus.Idle)), card = plain)
        assertEquals(emptyList(), intents.toList())
        onNodeWithTag(SearchTestTags.GRID).performScrollToIndex(56)
        waitForIdle()
        assertEquals(listOf<SearchIntent>(SearchIntent.LoadMore), intents.toList())
        assertFalse(shows("2"))
        // The row it stood on is in the next answer too, further down.
        set(state(SearchQuery(text = "b"), rows(listOf("new") + many.reversed(), AppendStatus.EndReached)))
        assertTrue(shows("new"))
    }
}
