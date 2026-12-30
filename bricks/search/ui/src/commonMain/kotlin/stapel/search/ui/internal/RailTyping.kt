package stapel.search.ui.internal

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import stapel.search.facet.narrow
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchState

/**
 * The numbers typed beside the results and not searched for yet. They belong to the search they were typed over, so
 * whatever is done to that search next is done to it with them.
 */
@Stable
internal class RailTyping {
    var waiting: Map<String, SearchRange> by mutableStateOf(emptyMap())
        private set

    /** The ranges typed over in this category: a field stays while it is emptied for another number. */
    var touched: Set<String> by mutableStateOf(emptySet())
        private set

    fun type(slug: String, range: SearchRange) {
        touched = touched + slug
        waiting = waiting + (slug to range)
    }

    fun drop() {
        waiting = emptyMap()
    }

    /** The search went to another category: a number typed in one says nothing about another. */
    fun leaveCategory() {
        drop()
        touched = emptySet()
    }

    /** The search of [state] narrowed by what waits. */
    fun over(state: SearchState): SearchQuery? =
        state.query?.let { waiting.entries.fold(it) { narrowed, (slug, range) -> state.facets.narrow(narrowed, slug, range) } }

    /** [over], for the search that goes on from there: nothing waits any more. */
    fun take(state: SearchState): SearchQuery? = over(state).also { drop() }

    /** Searches for what waits now. */
    fun settle(state: SearchState, onIntent: (SearchIntent) -> Unit) {
        if (waiting.isEmpty()) return
        val next = take(state)
        if (next != null && next != state.query) onIntent(SearchIntent.Open(next))
    }
}
