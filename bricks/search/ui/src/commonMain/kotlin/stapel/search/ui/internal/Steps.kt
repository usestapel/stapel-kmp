package stapel.search.ui.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import stapel.navigation.compose.NavBackInterceptor
import stapel.search.model.SearchQuery
import stapel.search.presentation.SearchIntent
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Steps kept: nobody goes back further, and the oldest ones are the first to go. */
private const val MOST = 30

/** Changes on one page no further apart than this are one step: a price typed digit by digit, a few ticks in a row. */
private val OneGo = 2.seconds

/**
 * Lets Back undo what was done to [query] on the page, one change at a time, before it leaves the page. The steps are
 * the searches shown one after another, however each came about: the filters applied together are one of them.
 *
 * @param joined changes that follow one another quickly are one step, for filters that apply as they are touched.
 */
@Composable
internal fun BackThroughSearches(query: SearchQuery?, joined: Boolean, onIntent: (SearchIntent) -> Unit) {
    // Pages of the same search are no steps.
    val address = query?.copy(cursor = null)?.toQueryString()
    var steps by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var shown by rememberSaveable { mutableStateOf<String?>(null) }
    var returning by rememberSaveable { mutableStateOf<String?>(null) }
    val changed = remember { mutableStateOf<TimeSource.Monotonic.ValueTimeMark?>(null) }
    LaunchedEffect(address) {
        if (address == null) return@LaunchedEffect
        val before = shown
        if (before != null && before != address && returning != address) {
            val running = joined && steps.isNotEmpty() && changed.value?.let { it.elapsedNow() < OneGo } == true
            if (running && steps.last() == address) {
                // Put on and taken off in one go: nothing was done.
                steps = steps.dropLast(1)
                changed.value = null
            } else {
                if (!running) steps = (steps + before).takeLast(MOST)
                changed.value = TimeSource.Monotonic.markNow()
            }
        }
        returning = null
        shown = address
    }
    NavBackInterceptor(steps.isNotEmpty()) {
        val last = steps.lastOrNull() ?: return@NavBackInterceptor
        steps = steps.dropLast(1)
        returning = last
        changed.value = null
        onIntent(SearchIntent.Open(SearchQuery.parse(last)))
    }
}
