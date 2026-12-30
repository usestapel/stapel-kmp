package stapel.search.ui.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import stapel.navigation.compose.NavBackInterceptor
import stapel.search.model.SearchQuery
import stapel.search.presentation.SearchIntent

/** Steps kept: nobody goes back further, and the oldest ones are the first to go. */
private const val MOST = 30

/**
 * Lets Back undo what was done to [query] on the page, one change at a time, before it leaves the page. The steps are
 * the searches shown one after another, however each came about: the filters applied together are one of them.
 */
@Composable
internal fun BackThroughSearches(query: SearchQuery?, onIntent: (SearchIntent) -> Unit) {
    // Pages of the same search are no steps.
    val address = query?.copy(cursor = null)?.toQueryString()
    var steps by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var shown by rememberSaveable { mutableStateOf<String?>(null) }
    var returning by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(address) {
        if (address == null) return@LaunchedEffect
        val before = shown
        if (before != null && before != address && returning != address) steps = (steps + before).takeLast(MOST)
        returning = null
        shown = address
    }
    NavBackInterceptor(steps.isNotEmpty()) {
        val last = steps.lastOrNull() ?: return@NavBackInterceptor
        steps = steps.dropLast(1)
        returning = last
        onIntent(SearchIntent.Open(SearchQuery.parse(last)))
    }
}
