package stapel.search.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiStrings
import stapel.result.state.Resource
import stapel.runtime.Untracked
import stapel.search.facet.ActiveFilter
import stapel.search.facet.FilterItem
import stapel.search.facet.FoundSection
import stapel.search.facet.choose
import stapel.search.facet.enter
import stapel.search.facet.found
import stapel.search.facet.narrow
import stapel.search.facet.panel
import stapel.search.model.HitCount
import stapel.search.model.SearchArea
import stapel.search.model.SearchFacets
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.model.SearchSorts
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchState
import stapel.search.ui.internal.BackThroughSearches
import stapel.search.ui.internal.BarLine
import stapel.search.ui.internal.BarLineRoom
import stapel.search.ui.internal.PagedGrid
import stapel.search.ui.internal.RailGap
import stapel.search.ui.internal.RailTyping
import stapel.search.ui.internal.RailWidth
import stapel.search.ui.internal.barLineTop
import stapel.search.ui.internal.caption
import stapel.search.ui.internal.placeCaption
import stapel.search.ui.internal.scrollsSideways
import stapel.search.ui.internal.words
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.PaneMeasure
import stapel.ui.StapelButton
import stapel.ui.StapelChip
import stapel.ui.StapelIconIds
import stapel.ui.StapelListStatus
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelPullToRefresh
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelSizeClass
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ListStatusKind
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.skin.LocalStapelTopChromeInset
import stapel.ui.skin.ProgressKind
import stapel.ui.skin.SkeletonShape
import stapel.ui.stapelString
import stapel.ui.tracked

/** Features of the category offered in the row over the results, after the price; the rest are among all the filters. */
private const val QUICK = 3

/** Categories offered over the results. */
private const val MOST_FOUND = 8

/** Cards drawn in the place of the results while they are read for the first time. */
private const val WAITING = 8

/** The page has room for the filters beside the results: a tablet on its side, less a scroll bar. */
private val RoomForRail = 1000.dp

/**
 * The search page of an app that types on a page of its own ([SearchStart]): a button with the text, a row of the
 * filters used most, what the results are of and how many there are, and the results. All of it scrolls together.
 *
 * Unlike [SearchScreen] nothing is typed here. Every filter, place and order applied is one step for Back, which
 * undoes them one at a time before it leaves the page; the filters applied together from their sheet are one step.
 * A page of a tablet on its side or wider has all the filters beside the results; they scroll with the page.
 *
 * @param onField opens the page to type on with the search as it stands.
 * @param measure how wide the page may grow.
 * @param barStart the room at the start of the first line for the back button of a bar floating over the page: the field
 *   shares the bar's line then. Null keeps the field under the bar.
 */
@Composable
public fun SearchBoard(
    state: SearchState,
    draft: FilterDraftState,
    onIntent: (SearchIntent) -> Unit,
    onDraft: (FilterDraftIntent) -> Unit,
    onOpen: ((SearchHit) -> Unit)?,
    card: SearchCardSlot,
    onField: (SearchQuery) -> Unit,
    modifier: Modifier = Modifier,
    measure: PaneMeasure = PaneMeasure.Wide,
    barStart: Dp? = null,
) {
    BoxWithConstraints(modifier.testTag(SearchTestTags.PAGE)) {
        BoardOf(state, draft, onIntent, onDraft, onOpen, card, onField, measure, barStart, beside = maxWidth >= RoomForRail)
    }
}

/** @param beside the filters stand beside the results: they apply as they are touched, and the row over the results is shorter. */
@Composable
private fun BoardOf(
    state: SearchState,
    draft: FilterDraftState,
    onIntent: (SearchIntent) -> Unit,
    onDraft: (FilterDraftIntent) -> Unit,
    onOpen: ((SearchHit) -> Unit)?,
    card: SearchCardSlot,
    onField: (SearchQuery) -> Unit,
    measure: PaneMeasure,
    barStart: Dp?,
    beside: Boolean,
) {
    val typing = remember { RailTyping() }
    BackThroughSearches(state.query, joined = beside) {
        typing.drop()
        onIntent(it)
    }
    var only by rememberSaveable { mutableStateOf<String?>(null) }
    val steps = BoardSteps(state, typing, onIntent)
    val sheet = FilterSheets(steps, onDraft) { only = it }
    val ready = state.results.content as? Resource.Ready
    val spacing = StapelTheme.spacing
    StapelPage(measure = measure, scrollable = false, edgeToEdge = true) {
        // The page names itself: a bar has nothing to add to the field and the heading.
        if (barStart != null) StapelScreenTitle("") else StapelScreenTitle(stapelString(SearchStrings.Title))
        StapelPullToRefresh(
            refreshing = ready?.freshness?.refreshing == true && !state.outdated,
            onRefresh = { onIntent(SearchIntent.Refresh) },
            modifier = Modifier.fillMaxSize(),
            event = SearchUiEvents.Refreshed,
        ) {
            val hits = ready?.data.orEmpty()
            val named = LocalSearchCategoryNames.current !== SearchCategoryNames.None
            val gutter = StapelTheme.layout.pageGutter
            val field = @Composable {
                BarLine(if (beside) 0.dp else barStart ?: 0.dp) {
                    SearchFieldButton({ onField(steps.query() ?: SearchQuery()) }, text = state.query?.text.orEmpty())
                }
            }
            PagedGrid.Foundation.Grid(
                items = hits,
                key = { it.id },
                minCell = if (StapelTheme.layout.sizeClass == StapelSizeClass.Phone) PhoneCell else WideCell,
                resetKey = state.answered,
                canLoadMore = state.results.canLoadMore && hits.isNotEmpty(),
                onLoadMore = { onIntent(SearchIntent.LoadMore) },
                modifier = Modifier.fillMaxSize(),
                footer = { if (hits.isNotEmpty()) Append(state.results.append, onIntent) },
                head = {
                    wide("field") { if (beside) BarLineRoom() else field() }
                    wide("quick") { QuickFilters(state, steps, sheet, beside) }
                    wide("heading") { Heading(state, steps) }
                    if (!beside && named) {
                        val found = foundIn(state)
                        if (found.isNotEmpty()) wide("found") { Found(found, state, steps) }
                    }
                    // Beside the filters the row over the results has them already: a first one picked there pushes nothing down.
                    val rest = if (beside) emptyList() else rest(state, beside)
                    if (rest.isNotEmpty()) wide("applied") { AppliedRest(rest, state, steps) }
                    body(state, onIntent, steps, beside)
                },
                contentPadding = PaddingValues(
                    start = gutter + if (beside) RailWidth + RailGap else 0.dp, end = StapelTheme.layout.pageGutter,
                    top = barLineTop(shared = barStart != null), bottom = LocalStapelBottomChromeInset.current + spacing.s4,
                ),
                rail = if (!beside) null else PagedGrid.Rail(gutter, RailWidth, top = maxOf(LocalStapelTopChromeInset.current, spacing.s2), first = field) { FilterRail(state, typing, onIntent) },
            ) { hit -> card.Card(hit, onOpen?.let { open -> { open(hit) } }) }
        }
    }
    if (draft.isOpen) FiltersSheet(draft, onDraft, only, sections = true)
}

/** The changes made to the search from the page itself. What is typed beside the results and not searched for yet goes first. */
private class BoardSteps(private val state: SearchState, private val typing: RailTyping, private val onIntent: (SearchIntent) -> Unit) {
    /** The search as it stands, with what was waiting in it. */
    fun query(): SearchQuery? {
        val next = typing.over(state)
        typing.settle(state, onIntent)
        return next
    }

    /** Goes on to what [change] makes of the search. */
    fun search(change: SearchFacets.(SearchQuery) -> SearchQuery) {
        typing.take(state)?.let { onIntent(SearchIntent.Open(state.facets.change(it))) }
    }

    /** Sends an [intent] that is about the search the presenter has. */
    fun send(intent: SearchIntent) {
        typing.settle(state, onIntent)
        onIntent(intent)
    }

    /** Whether the filters and the count on screen are about [query]. */
    fun describes(query: SearchQuery): Boolean = query == state.answered

    val facets: SearchFacets get() = state.facets

    val count: HitCount get() = state.count
}

/** Opens the sheet of all the filters, or of one. */
private class FilterSheets(private val steps: BoardSteps, private val onDraft: (FilterDraftIntent) -> Unit, private val choose: (String?) -> Unit) {
    fun open(slug: String?) {
        val query = steps.query() ?: return
        // The filters and the count of another search say nothing about this one: the draft reads its own.
        val described = steps.describes(query)
        choose(slug)
        onDraft(FilterDraftIntent.Open(query, steps.facets.takeIf { described }, if (described) steps.count else HitCount.Unknown))
    }
}

/** A row of the grid across all its columns. */
private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) {
    item(key = "stapel.search.$key", span = { GridItemSpan(maxLineSpan) }, contentType = "stapel.search.head") { content() }
}

/** What stands where the results do while there are none, and what a failed refresh says over them. */
private fun LazyGridScope.body(state: SearchState, onIntent: (SearchIntent) -> Unit, steps: BoardSteps, beside: Boolean) {
    when (val content = state.results.content) {
        Resource.Loading -> waiting()
        is Resource.Failed -> wide("error") {
            ErrorState(
                content.error,
                Modifier.fillMaxWidth(),
                retry = TrackedAction({ onIntent(SearchIntent.Retry) }, SearchUiEvents.LoadRetried.with("part" to "first")),
                testTag = SearchTestTags.ERROR,
            )
        }
        is Resource.Ready -> when {
            content.data.isEmpty() -> if (state.outdated || content.freshness.refreshing) waiting() else wide("nothing") { NothingFound(state, steps, beside) }
            content.freshness.refreshError != null && !content.freshness.refreshing -> wide("stale") {
                StapelListStatus(
                    ListStatusKind.Stale,
                    stapelString(CoreUiStrings.ShowingSavedData),
                    actionLabel = stapelString(CoreUiStrings.Retry),
                    onAction = { onIntent(SearchIntent.Retry) },
                    event = SearchUiEvents.LoadRetried.with("part" to "refresh"),
                    testTag = SearchTestTags.STALE,
                )
            }
        }
    }
}

private fun LazyGridScope.waiting() {
    items(WAITING, key = { "stapel.search.waiting.$it" }, contentType = { "stapel.search.waiting" }) {
        Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            StapelProgress(ProgressKind.Skeleton, Modifier.fillMaxWidth().aspectRatio(1f), label = stapelString(CoreUiStrings.Loading), skeleton = SkeletonShape.Block)
            StapelProgress(ProgressKind.Skeleton, Modifier.fillMaxWidth(), lines = 2)
        }
    }
}

/** The controls offered over the results: the price, then the first features of the category that can be picked from now. */
internal fun quickItems(state: SearchState): List<FilterItem> {
    val query = state.query ?: return emptyList()
    val panel = state.facets.panel(query)
    val price = panel.filter { it is FilterItem.Between && it.axis.core }
    return price + (panel - price.toSet()).filter { it !is FilterItem.Choice || it.waitsFor == null }.take(QUICK)
}

/** What the search is narrowed by and the row over the results does not show. */
private fun rest(state: SearchState, beside: Boolean): List<ActiveFilter> {
    // A counted number with a range has two controls of one name, and the row may have room for the first only.
    val shown = if (beside) emptySet() else quickItems(state).map { (it is FilterItem.Between) to it.slug }.toSet()
    return state.active.filter {
        when (it) {
            is ActiveFilter.Category, is ActiveFilter.Place -> false
            is ActiveFilter.Value -> (false to state.facets.slugOf(it.slug)) !in shown
            is ActiveFilter.Between -> (true to state.facets.slugOf(it.slug)) !in shown
        }
    }
}

@Composable
private fun QuickFilters(state: SearchState, steps: BoardSteps, sheet: FilterSheets, beside: Boolean) {
    var sorting by remember { mutableStateOf(false) }
    val query = state.query
    val filters = query?.filterCount ?: 0
    Row(
        Modifier.fillMaxWidth().scrollsSideways(),
        horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!beside) StapelChip(
            if (filters == 0) stapelString(SearchStrings.Filters) else stapelString(SearchStrings.FiltersCounted, "count" to filters),
            selected = filters > 0,
            onClick = { sheet.open(null) },
            enabled = query != null,
            testTag = SearchTestTags.FILTERS,
            event = SearchUiEvents.FiltersOpened,
        )
        if (query != null) PlaceChip(query.area) { area -> steps.search { it.around(area) } }
        if (query != null && !(beside && query.category == null)) SectionChip(state, query, steps) { sheet.open(SECTION) }
        // What is picked stands before what may be: on a phone the end of the row is out of sight.
        val (picked, free) = if (beside) emptyList<FilterItem>() to emptyList() else quickItems(state).partition { it.isPicked }
        for (item in picked) QuickFilter(item, state, steps) { sheet.open(item.slug) }
        SortChip(state) { sorting = true }
        for (item in free) QuickFilter(item, state, steps) { sheet.open(item.slug) }
        if (beside) for (filter in rest(state, beside)) AppliedChip(filter, state.facets, steps::send)
    }
    if (sorting) SortSheet(state, steps::send) { sorting = false }
}

/**
 * What the category searched in is called, null while its name is being read. A host that names none gets what the
 * server or the address says.
 */
@Composable
private fun SearchState.categoryName(asked: String): String? {
    val names = LocalSearchCategoryNames.current
    val resolved = category?.takeIf { answered?.category == asked }
    return names.name(resolved?.path ?: asked) ?: if (names === SearchCategoryNames.None) resolved?.slugs?.lastOrNull() ?: asked else null
}

/** The category searched in, with the button that leaves it; before that the way to choose one. */
@Composable
private fun SectionChip(state: SearchState, query: SearchQuery, steps: BoardSteps, onOpen: () -> Unit) {
    // Without names there is nothing to choose from.
    val named = LocalSearchCategoryNames.current !== SearchCategoryNames.None
    val category = query.category
    if (category == null && (!named || state.facets.sections.isEmpty())) return
    val text = category?.let { state.categoryName(it) } ?: stapelString(SearchStrings.Section)
    StapelChip(
        text,
        selected = category != null,
        onClick = onOpen.takeIf { named },
        onRemove = if (category == null) null else tracked(SearchUiEvents.FilterRemoved.with("filter" to "category")) { steps.search { enter(it, null) } },
        removeLabel = stapelString(SearchStrings.FilterRemove, "filter" to text),
        testTag = SearchTestTags.SECTION,
        event = SearchUiEvents.FiltersOpened,
    )
}

/** The categories offered over the results of a text searched for everywhere. */
private fun foundIn(state: SearchState): List<FoundSection> {
    val query = state.query ?: return emptyList()
    if (query.text.isEmpty() || query.category != null) return emptyList()
    return state.facets.found(query).take(MOST_FOUND)
}

/** Where the results lie, one press to stay there. */
@Composable
private fun Found(found: List<FoundSection>, state: SearchState, steps: BoardSteps) {
    val names = LocalSearchCategoryNames.current
    val label = stapelString(SearchStrings.SectionsFound)
    Row(
        Modifier.fillMaxWidth().scrollsSideways().semantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2), verticalAlignment = Alignment.CenterVertically,
    ) {
        for (section in found) key(section.category) {
            val name = names.name(section.category) ?: NOT_YET
            StapelChip(
                stapelString(SearchStrings.SectionFound, "name" to name, "count" to (section.count ?: 0)),
                onClick = { steps.search { enter(it, section.category) } },
                testTag = SearchTestTags.found(section.category),
                event = SearchUiEvents.SectionEntered,
            )
        }
    }
}

private val FilterItem.isPicked: Boolean
    get() = when (this) {
        is FilterItem.Choice -> options.any { it.selected }
        is FilterItem.Between -> range != null
    }

/** One filter: its name while nothing is picked, what is picked with the button that takes it off afterwards. */
@Composable
private fun QuickFilter(item: FilterItem, state: SearchState, steps: BoardSteps, onOpen: () -> Unit) {
    val name = words(item.label)
    val (text, applied) = when (item) {
        is FilterItem.Choice -> {
            val picked = item.options.filter { it.selected }
            val value = if (picked.size == 1) words(picked.first().label) else picked.size.toString()
            if (picked.isEmpty()) name to false
            else stapelString(SearchStrings.FilterPair, "name" to name, "value" to value) to true
        }
        is FilterItem.Between -> {
            val range = item.range
            if (range == null) name to false
            else caption(ActiveFilter.Between(item.slug, item.label, range, item.axis.unit, item.axis.currency), state.facets) to true
        }
    }
    StapelChip(
        text,
        selected = applied,
        onClick = onOpen,
        onRemove = if (!applied) null else tracked(SearchUiEvents.FilterRemoved.with("filter" to item.slug)) {
            steps.search { if (item is FilterItem.Between) narrow(it, item.slug, null) else choose(it, item.slug, emptyList()) }
        },
        removeLabel = stapelString(SearchStrings.FilterRemove, "filter" to text),
        testTag = SearchTestTags.quick(item.slug),
        event = SearchUiEvents.FiltersOpened,
    )
}

/**
 * How many results there are and the way to take everything off, on one line; over it what they are of, unless the field over
 * the results says it in the person's own words. As tall while they are read as afterwards.
 */
@Composable
private fun Heading(state: SearchState, steps: BoardSteps) {
    val query = state.query
    val places = LocalSearchPlaces.current
    val title = when {
        query == null || query.text.isNotEmpty() -> null
        query.category != null -> state.categoryName(query.category!!).orEmpty()
        else -> stapelString(SearchStrings.Everything)
    }
    Column(Modifier.fillMaxWidth()) {
        if (title != null) {
            StapelText(
                // An empty line is as tall as one with words.
                title.ifEmpty { "\u00A0" }, Modifier.semantics { heading() }.testTag(SearchTestTags.HEADING),
                style = StapelTheme.type.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Box(Modifier.fillMaxWidth()) {
            Row(
                // As tall without the button as with it: the results stay where they are when it appears.
                Modifier.fillMaxWidth().heightIn(min = maxOf(StapelTheme.layout.minTouchTarget, StapelTheme.layout.controlHeight)),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(Modifier.weight(1f).semantics { if (title == null) heading() }) { if (!state.outdated && state.results.content is Resource.Ready) Counted(state.count) }
                if (query != null && query.filterCount + (if (query.area == null) 0 else 1) > 1) {
                    StapelButton(
                        stapelString(SearchStrings.ResetAll), {
                            places?.remember(null)
                            steps.search { it.unnarrowed() }
                        },
                        variant = ButtonVariant.Text, testTag = SearchTestTags.RESET_ALL, event = SearchUiEvents.FiltersCleared.with("from" to "results"),
                    )
                }
            }
            if (state.outdated && (state.results.content as? Resource.Ready)?.data?.isNotEmpty() == true) {
                StapelProgress(ProgressKind.Linear, Modifier.fillMaxWidth().align(Alignment.BottomCenter), label = stapelString(CoreUiStrings.Loading))
            }
        }
    }
}

/** The search without its filters and its place. */
private fun SearchQuery.unnarrowed(): SearchQuery = withoutFilters().around(null)

/** The search around [area]; an order by distance goes with the place. */
private fun SearchQuery.around(area: SearchArea?): SearchQuery =
    withArea(area).let { if (area == null && it.sort == SearchSorts.DISTANCE) it.withSort(null) else it }

/** What the search is narrowed by beyond the row of quick filters, each with the button that takes it off. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppliedRest(rest: List<ActiveFilter>, state: SearchState, steps: BoardSteps) {
    val name = stapelString(SearchStrings.FiltersApplied)
    FlowRow(
        Modifier.fillMaxWidth().semantics { contentDescription = name },
        horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2),
    ) { rest.forEach { AppliedChip(it, state.facets, steps::send) } }
}

/** Nothing matches: the place is named first with the way to search everywhere, then whatever else narrows the search, each with
 * the button that takes it off; else what to do with the text. [beside] the filters the row over this has them all, so they are not named twice. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NothingFound(state: SearchState, steps: BoardSteps, beside: Boolean) {
    val query = state.query ?: return
    // The place has the button; the rest are chips under it.
    val active = state.active
    val area = query.area
    val places = LocalSearchPlaces.current
    fun anywhere() {
        places?.remember(null)
        steps.search { it.around(null) }
    }
    val spacing = StapelTheme.spacing
    Column(
        Modifier.fillMaxWidth().padding(top = spacing.s4).testTag(SearchTestTags.EMPTY),
        verticalArrangement = Arrangement.spacedBy(spacing.s3), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyState(
            stapelString(SearchStrings.Empty),
            Modifier.fillMaxWidth(),
            description = when {
                area != null -> stapelString(SearchStrings.NothingAround, "place" to placeCaption(area))
                active.isEmpty() -> stapelString(SearchStrings.Typo)
                else -> stapelString(if (beside) SearchStrings.Widen else SearchStrings.Loosen)
            },
            icon = StapelIconIds.Search,
            action = when {
                area != null -> ButtonSpec(
                    stapelString(SearchStrings.Anywhere), { anywhere() },
                    event = SearchUiEvents.FilterRemoved.with("filter" to "place"),
                )
                active.isEmpty() && query.text.isNotEmpty() -> ButtonSpec(
                    stapelString(SearchStrings.ClearText), { steps.search { it.withText("") } },
                    variant = ButtonVariant.Secondary, event = Untracked("empties the search; the next one records"),
                )
                else -> null
            },
        )
        val others = if (beside) emptyList() else active.filter { it !is ActiveFilter.Place }
        if (others.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(spacing.s2, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                for (filter in others) {
                    // The same step as the button of the category in the row over the results.
                    AppliedChip(filter, state.facets, { if (filter is ActiveFilter.Category) steps.search { enter(it, null) } else steps.send(it) }, tags = false)
                }
            }
        }
    }
}
