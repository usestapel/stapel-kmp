package stapel.search.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.delay
import stapel.result.state.Resource
import stapel.search.facet.FilterItem
import stapel.search.facet.choose
import stapel.search.facet.enter
import stapel.search.facet.panel
import stapel.search.facet.steps
import stapel.search.facet.toggle
import stapel.search.model.SearchFacets
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchState
import stapel.search.ui.internal.RailTyping
import stapel.ui.SectionHeader
import stapel.ui.StapelTheme
import stapel.ui.stapelString
import kotlin.time.Duration.Companion.milliseconds

/** A typed end of a range is searched for once the typing pauses. */
private val TypingPause = 600.milliseconds

/**
 * All the filters beside the results. There is no draft here: a choice is searched for at once, a typed number after a
 * pause, and at the latest when the filters leave the screen. The fields say what is searched for, whoever changed it.
 */
@Composable
internal fun FilterRail(state: SearchState, typing: RailTyping, onIntent: (SearchIntent) -> Unit) {
    val query = state.query ?: return
    val now by rememberUpdatedState(state)
    val send by rememberUpdatedState(onIntent)
    fun ranges() = typing.over(now)?.ranges.orEmpty().mapKeys { now.facets.slugOf(it.key) }
    var category by remember { mutableStateOf(query.category) }
    var written by remember { mutableStateOf(ranges()) }
    var edition by remember { mutableIntStateOf(0) }
    LaunchedEffect(query) {
        if (query.category != category) typing.leaveCategory()
        category = query.category
        val searched = ranges()
        if (searched != written) {
            written = searched
            edition++
        }
    }
    LaunchedEffect(typing.waiting) {
        if (typing.waiting.isEmpty()) return@LaunchedEffect
        delay(TypingPause)
        typing.settle(now, send)
    }
    DisposableEffect(typing) { onDispose { typing.settle(now, send) } }
    fun search(change: SearchFacets.(SearchQuery) -> SearchQuery) {
        val next = typing.take(now)?.let { now.facets.change(it) }
        if (next != null && next != now.query) send(SearchIntent.Open(next))
    }
    val offered = typing.over(state) ?: query
    val panel = FilterDraftState(query, offered, state.facets, state.count, describing = state.results.content is Resource.Loading && !state.facets.describeAny, edition = edition)
    val items = state.facets.panelKeeping(offered, typing.touched)
    // A search that failed says so beside this; what it could be narrowed by is not known.
    val unknown = state.results.content is Resource.Failed && items.isEmpty() && state.facets.steps(query).isEmpty
    Column(Modifier.fillMaxWidth().testTag(SearchTestTags.RAIL), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
        if (unknown) return@Column
        SectionHeader(stapelString(SearchStrings.Filters))
        FilterPanel(
            panel,
            onDraft = { intent ->
                when (intent) {
                    is FilterDraftIntent.Toggle -> search { toggle(it, intent.slug, intent.value) }
                    is FilterDraftIntent.Choose -> search { choose(it, intent.slug, intent.values) }
                    is FilterDraftIntent.Enter -> search { enter(it, intent.category) }
                    is FilterDraftIntent.Narrow -> {
                        typing.type(intent.slug, intent.range)
                        written = ranges()
                    }
                    else -> Unit
                }
            },
            only = null,
            sections = true,
            modifier = Modifier,
            items = items,
        )
    }
}

/** Whether there is a filter to draw. The ones in the address alone have no names yet. */
private val SearchFacets.describeAny: Boolean get() = groups.isNotEmpty() || axes.isNotEmpty() || sections.isNotEmpty()

/** The controls over [query], with the ranges of [kept] in their places though the search has none: beside counted values a range is drawn only while it narrows. */
private fun SearchFacets.panelKeeping(query: SearchQuery, kept: Set<String>): List<FilterItem> {
    val emptied = kept - query.ranges.keys.map(::slugOf).toSet()
    if (emptied.isEmpty()) return panel(query)
    return panel(query.copy(ranges = query.ranges + emptied.associateWith { SearchRange("0") }))
        .map { if (it is FilterItem.Between && it.slug in emptied) FilterItem.Between(it.axis, null) else it }
}
