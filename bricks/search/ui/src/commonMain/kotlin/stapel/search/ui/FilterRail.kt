package stapel.search.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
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
import stapel.search.facet.choose
import stapel.search.facet.enter
import stapel.search.facet.narrow
import stapel.search.facet.toggle
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchState
import stapel.ui.SectionHeader
import stapel.ui.SectionHeaderSize
import stapel.ui.StapelTheme
import stapel.ui.stapelString
import kotlin.time.Duration.Companion.milliseconds

/** A typed end of a range is searched for once the typing pauses. */
private val TypingPause = 600.milliseconds

/** All the filters beside the results. There is no draft here: a choice is searched for at once, a typed number after a pause. */
@Composable
internal fun FilterRail(state: SearchState, onIntent: (SearchIntent) -> Unit) {
    val query = state.query ?: return
    // What the rail itself asked for last: any other search moves the typed numbers along.
    var own by remember { mutableStateOf(query) }
    var edition by remember { mutableIntStateOf(0) }
    var typed by remember { mutableStateOf(emptyMap<String, SearchRange>()) }
    val now by rememberUpdatedState(state)
    fun search(next: SearchQuery) {
        if (next == now.query) return
        own = next
        onIntent(SearchIntent.Open(next))
    }
    LaunchedEffect(query.ranges) {
        if (query.ranges != own.ranges) {
            typed = emptyMap()
            edition++
        }
        own = query
    }
    LaunchedEffect(typed) {
        if (typed.isEmpty()) return@LaunchedEffect
        delay(TypingPause)
        val from = now.query ?: return@LaunchedEffect
        search(typed.entries.fold(from) { narrowed, (slug, range) -> now.facets.narrow(narrowed, slug, range) })
        typed = emptyMap()
    }
    Column(Modifier.fillMaxWidth().testTag(SearchTestTags.RAIL), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
        SectionHeader(stapelString(SearchStrings.Filters))
        val reading = state.results.content is Resource.Loading
        FilterPanel(
            FilterDraftState(query, query, state.facets, state.count, describing = reading, edition = edition),
            onDraft = { intent ->
                when (intent) {
                    is FilterDraftIntent.Toggle -> search(state.facets.toggle(query, intent.slug, intent.value))
                    is FilterDraftIntent.Choose -> search(state.facets.choose(query, intent.slug, intent.values))
                    is FilterDraftIntent.Enter -> search(state.facets.enter(query, intent.category))
                    is FilterDraftIntent.Narrow -> typed = typed + (intent.slug to intent.range)
                    else -> Unit
                }
            },
            only = null,
            sections = true,
            modifier = Modifier,
        )
    }
}
