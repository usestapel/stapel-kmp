package stapel.search.ui.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.image.ImageRequest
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
import stapel.search.model.SearchArea
import stapel.search.model.SearchCategory
import stapel.search.model.SearchFacets
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchSuggestions
import stapel.search.model.SearchText
import stapel.search.model.SectionCount
import stapel.search.model.SuggestedCategory
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchBoxState
import stapel.search.presentation.SearchState
import stapel.search.ui.FilterPanel
import stapel.search.ui.LocalSearchCategoryNames
import stapel.search.ui.SearchBoard
import stapel.search.ui.SearchBoxContent
import stapel.search.ui.SearchCard
import stapel.search.ui.SearchCardSlot
import stapel.search.ui.SearchCategoryNames
import stapel.search.ui.SearchResults
import stapel.search.ui.SearchScreen
import stapel.search.ui.SearchStartContent
import stapel.search.ui.SearchUiBundle
import stapel.search.ui.searchErrorCatalogs
import stapel.showcase.CanvasOptions
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import stapel.ui.LocalStapelErrorText
import stapel.ui.LocalStapelImages
import stapel.ui.PaneMeasure
import stapel.ui.StapelImageState
import stapel.ui.StapelImages
import stapel.ui.StapelPage
import stapel.ui.StapelTheme

private val ru = StoryState("ru", "Russian", locale = "ru")
private val wide = StoryState("wide", "Wide window", width = 1024.dp)

/** Wider than any measure but `PaneMeasure.Full` lets a page grow. */
private val desktop = StoryState("desktop", "Desktop window", width = 1440.dp)

private fun story(id: String, title: String, vararg states: StoryState, screen: String? = "Results", height: Dp? = null, content: @Composable StoryScope.() -> Unit): Story = Story(
    id, title, "Search", StoryKind.Screen,
    states = if (states.isEmpty()) emptyList() else listOf(StoryState.Default) + states,
    covers = setOfNotNull(screen?.let(StoryTarget::Screen)), canvas = CanvasOptions(height = height), content = content,
)

private fun hit(id: String, title: String, price: String?, place: String, km: Double? = null, promoted: Boolean = false, picture: Boolean = false) = SearchHit(
    id = id,
    card = JsonObject(
        buildMap {
            put("title", JsonPrimitive(title))
            if (price != null) put("price", JsonPrimitive(price))
            put("currency", JsonPrimitive("EUR"))
            put("location_label", JsonPrimitive(place))
            if (picture) put("image", JsonPrimitive("/media/$id.webp"))
        },
    ),
    promoted = promoted,
    distanceKm = km,
)

private fun sample(picture: Boolean = false) = listOf(
    hit("1", "Desk lamp with a brass arm", "45.00", "Riverside", 0.8, promoted = true, picture = picture),
    hit("2", "Garden bench, oak", "120.00", "Old Town", 2.4, picture = picture),
    hit("3", "Bicycle, 28 inch, serviced this spring and ready to ride", "1250.50", "Hillside", 3.0, picture = picture),
    hit("4", "Bookshelf", "60.00", "Riverside", 4.6, picture = picture),
    hit("5", "Kitchen table", "210.00", "Harbour", 11.2, picture = picture),
    hit("6", "Tent for four", "95.00", "Lakeside", 14.0, picture = picture),
)

private val facets = SearchFacets(
    groups = listOf(
        FacetGroup(
            "brand", label = SearchText("Brand", false), order = 2,
            counts = mapOf("Northwind" to 14, "Acorn" to 9, "Lumen" to 7, "Oakline" to 5, "Fernway" to 3, "Pebble" to 2, "Tern" to 1, "Willow" to 1),
        ),
        FacetGroup("series", label = SearchText("Series", false), dependsOn = "brand", gated = true, order = 3),
        FacetGroup("condition", label = SearchText("Condition", false), counts = mapOf("Used" to 42), order = 4),
    ),
    axes = listOf(RangeAxis("price", SearchText("search.range.price", true), 5.0, 1250.0, core = true, order = 1, currency = "EUR")),
)

private val sections = mapOf("1" to "Home", "1/3" to "Lighting", "1/3/7" to "Lamps", "1/3/8" to "Shades", "2" to "Garden", "2/9" to "Garden lamps")
private val sectioned = facets.copy(
    sections = listOf(SectionCount("1/3/7", 21), SectionCount("1/3/8", 14), SectionCount("2/9", 7)), sectionsComplete = true,
)

private val narrowed = SearchQuery(
    text = "lamp",
    filters = mapOf("brand" to listOf("Northwind", "Lumen")),
    ranges = mapOf("price" to SearchRange("20", "300")),
    area = SearchArea.Around(10.0, 20.0, 15.0),
)

private fun state(
    query: SearchQuery = SearchQuery(),
    hits: List<SearchHit> = sample(),
    append: AppendStatus = AppendStatus.EndReached,
    count: HitCount = HitCount.Exact(hits.size),
) = SearchState(
    query, query, PagingState(Resource.Ready(hits, Freshness.network(0)), append), count, facets, sort = query.sort ?: "relevance", input = query.text,
)

private val offline = SearchError.of(TransportFailure.Offline("demo"))
private val closed = FilterDraftState()

@Composable
private fun StoryScope.Screen(state: SearchState, draft: FilterDraftState = closed, measure: PaneMeasure = PaneMeasure.Wide) {
    SearchScreen(state, draft, { event(it.toString()) }, { event(it.toString()) }, { event("open ${it.id}") }, SearchCardSlot.Default, measure = measure)
}

@Composable
private fun StoryScope.Board(state: SearchState) {
    SearchBoard(state, closed, { event(it.toString()) }, { event(it.toString()) }, { event("open ${it.id}") }, SearchCardSlot.Default, { event("type") })
}

/** With the names of the categories an app with a catalogue knows. */
@Composable
private fun StoryScope.Sectioned(state: SearchState) {
    CompositionLocalProvider(LocalSearchCategoryNames provides SearchCategoryNames { sections[it] }) { Board(state.copy(facets = sectioned)) }
}

private val offers = SearchSuggestions(
    categories = listOf(
        SuggestedCategory(7, "Lamps", listOf("Home", "Lighting", "Lamps"), "1/3/7", "", 214),
        SuggestedCategory(9, "Lamps", listOf("Garden", "Lamps"), "2/9", "", 21),
    ),
    terms = listOf("lamp shade", "lamp post"),
)

/** A host's page: the field with the page's own content under it. */
@Composable
private fun StoryScope.HomePage(state: SearchBoxState) {
    StapelPage {
        Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            SearchBoxContent(state, { event(it.toString()) })
            sample().take(3).forEach { SearchCard(it, null) }
        }
    }
}

/** Draws every picture as a role colour: stories load nothing. */
@Composable
private fun SamplePictures(content: @Composable () -> Unit) {
    val picture = ColorPainter(StapelTheme.colors.info)
    val images = object : StapelImages {
        @Composable
        override fun painter(source: String): Painter = picture

        @Composable
        override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(picture)
    }
    CompositionLocalProvider(LocalStapelImages provides images, content = content)
}

private val stories: List<Story> = listOf(
    story("results.ready", "Results", ru, wide) { Screen(state()) },
    Story(
        "results.full", "Results over the whole window", "Search", StoryKind.Screen, states = listOf(desktop), covers = setOf(StoryTarget.Screen("Results")),
    ) { Screen(state(), measure = PaneMeasure.Full) },
    story("results.pictures", "Results with pictures") { SamplePictures { Screen(state(hits = sample(picture = true))) } },
    story("results.narrowed", "Results of a narrowed search", ru, wide) {
        Screen(state(narrowed.copy(category = "3/7"), count = HitCount.AtLeast(1000)).copy(category = SearchCategory("3/7", listOf("home", "lighting"))))
    },
    story("results.suggestions", "Suggestions while typing", ru, wide) {
        Screen(state(SearchQuery(text = "lamp")).copy(suggestions = offers))
    },
    story("results.changing", "The next search is being read") { Screen(state().copy(query = SearchQuery(text = "bench"), input = "bench")) },
    story("results.loading", "The first search is being read") { Screen(SearchState(SearchQuery())) },
    story("results.empty", "Nothing found", ru) { Screen(state(narrowed, hits = emptyList(), count = HitCount.Exact(0))) },
    story("results.offline", "Offline", ru) { Screen(SearchState(SearchQuery(), results = PagingState(Resource.Failed(offline)))) },
    story("results.append_failed", "The next page failed", wide) { Screen(state(hits = sample().take(2), append = AppendStatus.Failed(offline), count = HitCount.Exact(48))) },
    story("board.ready", "Results under a button that opens the page to type on", ru, wide, desktop) { Board(state(SearchQuery(text = "lamp"))) },
    story("board.narrowed", "The same, narrowed", ru, wide, desktop) { Board(state(narrowed)) },
    story("board.loading", "The same, being read") { Board(SearchState(SearchQuery(text = "lamp"))) },
    story("board.empty", "The same, nothing found around a place", ru) {
        Board(state(narrowed.withArea(SearchArea.Around(55.0, 37.0, 25.0)), hits = emptyList(), count = HitCount.Exact(0)))
    },
    story("board.sections", "Where the results lie", ru, desktop) { Sectioned(state(SearchQuery(text = "lamp"), count = HitCount.Exact(42))) },
    story("board.section", "Inside a category", ru, desktop) { Sectioned(state(SearchQuery(text = "lamp", category = "1/3"), count = HitCount.Exact(35))) },
    story("start.recent", "The page to type on, with recent searches", ru, wide, screen = null) {
        SearchStartContent(
            SearchBoxState(), SearchQuery(), { event(it.toString()) }, { event(it.toQueryString()) }, {},
            recent = listOf("lamp", "garden bench"), onForget = { event("forget") },
        )
    },
    story("start.suggestions", "The page to type on, suggestions", ru, wide, screen = null) {
        SearchStartContent(SearchBoxState("lamp", 0, offers), SearchQuery(), { event(it.toString()) }, { event(it.toQueryString()) }, {})
    },
    story("filters.sheet", "Filters", ru, wide, height = 844.dp) { Screen(state(), FilterDraftState(SearchQuery(), SearchQuery(), facets, HitCount.Exact(42))) },
    story("filters.changed", "Filters, some chosen", ru, height = 844.dp) {
        Screen(state(), FilterDraftState(SearchQuery(), narrowed, facets, HitCount.AtLeast(1000)))
    },
    story("filters.loading", "Filters being read") { FilterPanel(FilterDraftState(SearchQuery(), SearchQuery(), describing = true), { event(it.toString()) }) },
    story("filters.failed", "Filters that could not be read", ru) {
        val picked = SearchQuery(filters = mapOf("Condition" to listOf("Used")))
        FilterPanel(FilterDraftState(picked, picked, error = offline), { event(it.toString()) })
    },
    story("filters.panel", "Filters, the whole panel", ru) {
        FilterPanel(FilterDraftState(SearchQuery(), SearchQuery(), facets.copy(approximate = true), HitCount.Exact(42)), { event(it.toString()) })
    },
    story("box.suggestions", "The field on a host's page, suggestions over it", ru, screen = null) { HomePage(SearchBoxState("lamp", 0, offers)) },
    story("box.empty", "The field on a host's page", ru, screen = null) { HomePage(SearchBoxState()) },
    story("feed.ready", "Results on a host's page", wide, screen = "Feed") {
        StapelPage(measure = PaneMeasure.Wide, scrollable = false) {
            SearchResults(state(), closed, { event(it.toString()) }, { event(it.toString()) }, { event("open ${it.id}") }, SearchCardSlot.Default)
        }
    },
)

/** The stories of the search screens. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "search",
    title = "Search",
    stories = stories,
    environment = StoryEnvironment(
        bundles = listOf(SearchUiBundle),
        locales = listOf("en", "ru"),
        provide = { content ->
            CompositionLocalProvider(LocalStapelErrorText provides ErrorTextResolver(searchErrorCatalogs())) { content() }
        },
    ),
)
