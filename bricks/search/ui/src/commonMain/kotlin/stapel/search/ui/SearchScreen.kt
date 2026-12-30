package stapel.search.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiStrings
import stapel.mvi.paging.AppendStatus
import stapel.result.state.Resource
import stapel.runtime.Untracked
import stapel.search.error.SearchError
import stapel.search.error.SearchErrorReason
import stapel.search.facet.ActiveFilter
import stapel.search.model.HitCount
import stapel.search.model.SearchArea
import stapel.search.model.SearchFacets
import stapel.search.model.SearchHit
import stapel.search.model.SearchSorts
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchState
import stapel.search.ui.internal.PagedGrid
import stapel.search.ui.internal.caption
import stapel.search.ui.internal.scrollsSideways
import stapel.search.ui.internal.sortName
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.HandlerRecords
import stapel.ui.PaneMeasure
import stapel.ui.PickerSheet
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
import stapel.ui.skin.ChipKind
import stapel.ui.skin.ListStatusKind
import stapel.ui.skin.ProgressKind
import stapel.ui.stapelPlural
import stapel.ui.stapelString
import stapel.ui.tracked

/** Two columns on the narrowest phone. */
internal val PhoneCell = 150.dp
internal val WideCell = 208.dp

/**
 * The search page (`search.results`, `/s`): the field with its suggestions over the results.
 *
 * @param measure how wide the page may grow.
 */
@Composable
public fun SearchScreen(
    state: SearchState,
    draft: FilterDraftState,
    onIntent: (SearchIntent) -> Unit,
    onDraft: (FilterDraftIntent) -> Unit,
    onOpen: ((SearchHit) -> Unit)?,
    card: SearchCardSlot,
    modifier: Modifier = Modifier,
    measure: PaneMeasure = PaneMeasure.Wide,
) {
    StapelPage(modifier.testTag(SearchTestTags.PAGE), measure = measure, scrollable = false) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            StapelScreenTitle(stapelString(SearchStrings.Title))
            SearchField(state, onIntent)
            Suggested(state, onIntent, Modifier.fillMaxWidth().weight(1f)) {
                SearchResults(state, draft, onIntent, onDraft, onOpen, card)
            }
        }
    }
}

/**
 * The results of a search: filters and order, what is applied, how many match, and the grid with its next
 * pages. It scrolls itself and takes the height it is given.
 *
 * @param categoryFixed the category belongs to the page around the results: it is not shown as a filter to take off.
 */
@Composable
public fun SearchResults(
    state: SearchState,
    draft: FilterDraftState,
    onIntent: (SearchIntent) -> Unit,
    onDraft: (FilterDraftIntent) -> Unit,
    onOpen: ((SearchHit) -> Unit)?,
    card: SearchCardSlot,
    modifier: Modifier = Modifier,
    categoryFixed: Boolean = false,
) {
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        Controls(state, onIntent, onDraft)
        Applied(state, state.active.filterNot { categoryFixed && it is ActiveFilter.Category }, onIntent)
        Count(state)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (val content = state.results.content) {
                Resource.Loading -> Waiting()
                is Resource.Failed -> ErrorState(
                    content.error,
                    Modifier.fillMaxWidth(),
                    retry = TrackedAction({ onIntent(SearchIntent.Retry) }, SearchUiEvents.LoadRetried.with("part" to "first")),
                    testTag = SearchTestTags.ERROR,
                )
                is Resource.Ready -> when {
                    content.data.isNotEmpty() -> Rows(state, content, onIntent, onOpen, card)
                    state.outdated || content.freshness.refreshing -> Waiting()
                    else -> Nothing(state, onIntent)
                }
            }
        }
    }
    if (draft.isOpen) FiltersSheet(draft, onDraft)
}

@Composable
private fun Waiting() {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { StapelProgress(label = stapelString(CoreUiStrings.Loading)) }
}

@Composable
private fun Controls(state: SearchState, onIntent: (SearchIntent) -> Unit, onDraft: (FilterDraftIntent) -> Unit) {
    var sorting by remember { mutableStateOf(false) }
    val filters = state.query?.filterCount ?: 0
    Row(Modifier.fillMaxWidth().scrollsSideways(), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        StapelChip(
            if (filters == 0) stapelString(SearchStrings.Filters) else stapelString(SearchStrings.FiltersCounted, "count" to filters),
            kind = ChipKind.Choice,
            selected = filters > 0,
            onClick = {
                // What is typed and not searched for yet belongs to the draft too.
                val query = state.composed
                // The filters and the count of another search say nothing about this one: the draft reads its own.
                val described = query == state.answered
                if (query != null) onDraft(FilterDraftIntent.Open(query, state.facets.takeIf { described }, if (described) state.count else HitCount.Unknown))
            },
            enabled = state.query != null,
            testTag = SearchTestTags.FILTERS,
            event = SearchUiEvents.FiltersOpened,
        )
        SortChip(state) { sorting = true }
    }
    if (sorting) SortSheet(state, onIntent) { sorting = false }
}

/** The button that opens the choice of the order. */
@Composable
internal fun SortChip(state: SearchState, onOpen: () -> Unit) {
    StapelChip(
        state.sort?.let { sortName(it) } ?: stapelString(SearchStrings.Sort),
        kind = ChipKind.Choice,
        onClick = onOpen,
        leadingIcon = StapelIconIds.ChevronDown,
        enabled = state.query != null,
        testTag = SearchTestTags.SORT,
        event = Untracked("opens the choice; the pick records"),
    )
}

/** The choice of the order; by distance only from a point. */
@Composable
internal fun SortSheet(state: SearchState, onIntent: (SearchIntent) -> Unit, onDismiss: () -> Unit) {
    val sorts = SearchSorts.all.filter { it != SearchSorts.DISTANCE || state.query?.area is SearchArea.Around }
    val names = sorts.associateWith { sortName(it) }
    PickerSheet(
        title = stapelString(SearchStrings.Sort),
        options = sorts,
        optionLabel = { names.getValue(it) },
        selected = setOfNotNull(state.sort),
        onSelect = tracked(SearchUiEvents.SortChosen, { mapOf("sort" to it.first()) }) { picked: Set<String> -> onIntent(SearchIntent.Sort(picked.first())) },
        event = HandlerRecords,
        onDismiss = onDismiss,
        testTag = SearchTestTags.SORT_SHEET,
    )
}

/** What the search is narrowed by, each with the button that takes it off. */
@Composable
private fun Applied(state: SearchState, active: List<ActiveFilter>, onIntent: (SearchIntent) -> Unit) {
    if (active.isEmpty()) return
    val name = stapelString(SearchStrings.FiltersApplied)
    Row(
        Modifier.fillMaxWidth().semantics { contentDescription = name }.scrollsSideways(),
        horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2),
    ) {
        for (filter in active) {
            AppliedChip(filter, state.facets, onIntent)
        }
        val count = state.query?.filterCount ?: 0
        if (count > 1) {
            StapelChip(
                stapelString(SearchStrings.ClearAll, "count" to count),
                onClick = { onIntent(SearchIntent.ClearFilters) },
                testTag = SearchTestTags.CLEAR_ALL,
                event = SearchUiEvents.FiltersCleared.with("from" to "results"),
            )
        }
    }
}

/**
 * One narrowing with the button that takes it off.
 *
 * @param tags false where the same narrowing is on screen already under its tag.
 */
@Composable
internal fun AppliedChip(filter: ActiveFilter, facets: SearchFacets, onIntent: (SearchIntent) -> Unit, tags: Boolean = true) {
    val caption = caption(filter, facets)
    val (tag, feature) = when (filter) {
        is ActiveFilter.Value -> SearchTestTags.applied(filter.slug, filter.value) to filter.slug
        is ActiveFilter.Between -> SearchTestTags.appliedRange(filter.slug) to filter.slug
        is ActiveFilter.Place -> SearchTestTags.PLACE to "place"
        is ActiveFilter.Category -> SearchTestTags.CATEGORY to "category"
    }
    StapelChip(
        caption,
        kind = ChipKind.Input,
        leadingIcon = if (filter is ActiveFilter.Place) StapelIconIds.MapPin else null,
        onRemove = tracked(SearchUiEvents.FilterRemoved.with("filter" to feature)) { onIntent(SearchIntent.Remove(filter)) },
        removeLabel = stapelString(SearchStrings.FilterRemove, "filter" to caption),
        testTag = tag.takeIf { tags },
    )
}

@Composable
private fun Count(state: SearchState) {
    if (state.outdated || state.results.items.isEmpty()) return
    Counted(state.count)
}

/** How many match; nothing when the server cannot say. */
@Composable
internal fun Counted(found: HitCount) {
    val text = when (val count = found) {
        is HitCount.Exact -> stapelPlural(SearchStrings.CountExact, count.value.toLong())
        is HitCount.AtLeast -> stapelPlural(SearchStrings.CountAtLeast, count.value.toLong())
        HitCount.Unknown -> return
    }
    StapelText(text, Modifier.testTag(SearchTestTags.COUNT), style = StapelTheme.type.label, color = StapelTheme.colors.textMuted)
}

@Composable
private fun Rows(
    state: SearchState,
    content: Resource.Ready<List<SearchHit>>,
    onIntent: (SearchIntent) -> Unit,
    onOpen: ((SearchHit) -> Unit)?,
    card: SearchCardSlot,
) {
    val refreshing = content.freshness.refreshing
    StapelPullToRefresh(
        refreshing = refreshing && !state.outdated,
        onRefresh = { onIntent(SearchIntent.Refresh) },
        modifier = Modifier.fillMaxSize(),
        event = SearchUiEvents.Refreshed,
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            if (state.outdated) StapelProgress(ProgressKind.Linear, Modifier.fillMaxWidth(), label = stapelString(CoreUiStrings.Loading))
            if (content.freshness.refreshError != null && !refreshing) {
                StapelListStatus(
                    ListStatusKind.Stale,
                    stapelString(CoreUiStrings.ShowingSavedData),
                    actionLabel = stapelString(CoreUiStrings.Retry),
                    onAction = { onIntent(SearchIntent.Retry) },
                    event = SearchUiEvents.LoadRetried.with("part" to "refresh"),
                    testTag = SearchTestTags.STALE,
                )
            }
            PagedGrid.Foundation.Grid(
                items = content.data,
                key = { it.id },
                minCell = if (StapelTheme.layout.sizeClass == StapelSizeClass.Phone) PhoneCell else WideCell,
                resetKey = state.answered to content.data.first().id,
                canLoadMore = state.results.canLoadMore,
                onLoadMore = { onIntent(SearchIntent.LoadMore) },
                modifier = Modifier.fillMaxWidth().weight(1f),
                footer = { Append(state.results.append, onIntent) },
                head = {},
                contentPadding = PaddingValues(),
                rail = null,
            ) { hit -> card.Card(hit, onOpen?.let { open -> { open(hit) } }) }
        }
    }
}

/** The row after the last result. */
@Composable
internal fun Append(append: AppendStatus, onIntent: (SearchIntent) -> Unit) {
    when (append) {
        AppendStatus.Idle -> Unit
        AppendStatus.Loading -> StapelListStatus(ListStatusKind.Appending, stapelString(CoreUiStrings.LoadingMore), testTag = SearchTestTags.APPEND)
        AppendStatus.EndReached -> StapelListStatus(ListStatusKind.End, stapelString(CoreUiStrings.EndOfList), testTag = SearchTestTags.APPEND)
        is AppendStatus.Failed ->
            // The search pages no deeper: asking again changes nothing, and this is not the end either.
            if ((append.error as? SearchError)?.reason == SearchErrorReason.WindowExceeded) {
                StapelListStatus(ListStatusKind.End, stapelString(SearchStrings.WindowExceeded), testTag = SearchTestTags.APPEND)
            } else {
                StapelListStatus(
                    ListStatusKind.AppendFailed,
                    stapelString(CoreUiStrings.LoadMoreFailed),
                    actionLabel = stapelString(CoreUiStrings.Retry),
                    onAction = { onIntent(SearchIntent.Retry) },
                    event = SearchUiEvents.LoadRetried.with("part" to "next"),
                    testTag = SearchTestTags.APPEND,
                )
            }
    }
}

/** Nothing matches, with the ways out this search has. */
@Composable
private fun Nothing(state: SearchState, onIntent: (SearchIntent) -> Unit) {
    val query = state.query
    val clear = query?.filterCount?.takeIf { it > 0 }?.let { count ->
        ButtonSpec(
            stapelString(SearchStrings.ClearAll, "count" to count), { onIntent(SearchIntent.ClearFilters) },
            event = SearchUiEvents.FiltersCleared.with("from" to "empty"),
        )
    }
    val anywhere = query?.area?.let { area ->
        ButtonSpec(
            stapelString(SearchStrings.Anywhere), { onIntent(SearchIntent.Remove(ActiveFilter.Place(area))) },
            variant = if (clear == null) ButtonVariant.Primary else ButtonVariant.Secondary,
            event = SearchUiEvents.FilterRemoved.with("filter" to "place"),
        )
    }
    EmptyState(
        stapelString(SearchStrings.Empty),
        Modifier.fillMaxWidth(),
        description = if (clear != null || anywhere != null) stapelString(SearchStrings.Widen) else null,
        icon = StapelIconIds.Search,
        action = clear ?: anywhere,
        secondaryAction = if (clear != null) anywhere else null,
        testTag = SearchTestTags.EMPTY,
    )
}
