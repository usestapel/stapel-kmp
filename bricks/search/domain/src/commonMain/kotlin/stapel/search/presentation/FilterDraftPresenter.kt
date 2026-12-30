package stapel.search.presentation

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelResult
import stapel.search.StapelSearch
import stapel.search.error.SearchError
import stapel.search.facet.FilterItem
import stapel.search.facet.choose
import stapel.search.facet.enter
import stapel.search.facet.narrow
import stapel.search.facet.panel
import stapel.search.facet.parents
import stapel.search.facet.toggle
import stapel.search.model.HitCount
import stapel.search.model.SearchFacets
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import kotlin.time.Duration.Companion.milliseconds

/**
 * State of [FilterDraftPresenter].
 *
 * @property applied the search the draft was opened over; null while no draft is open.
 * @property draft the search being composed.
 * @property facets what the draft can be narrowed by.
 * @property count how many the draft would show: the last number known, [HitCount.Unknown] when there is none.
 * @property counting whether [count] is being read again.
 * @property describing whether the first [facets] are still being read, so there is nothing to draw yet.
 * @property error why there are no [facets]; the draft can be edited and confirmed all the same.
 * @property edition goes up whenever the ranges were set by anything but typing (a draft opened, everything
 *   cleared): fields take the ranges over then and keep the person's text otherwise, unreadable or not.
 */
public data class FilterDraftState(
    val applied: SearchQuery? = null,
    val draft: SearchQuery = SearchQuery(),
    val facets: SearchFacets = SearchFacets(),
    val count: HitCount = HitCount.Unknown,
    val counting: Boolean = false,
    val describing: Boolean = false,
    val error: SearchError? = null,
    val edition: Int = 0,
) {
    /** True while a draft is open. */
    val isOpen: Boolean get() = applied != null

    /** The controls over [draft], in the order to draw them. */
    val items: List<FilterItem> get() = facets.panel(draft)
}

/** Intents of [FilterDraftPresenter]. */
public sealed interface FilterDraftIntent {
    /** Opens a fresh draft over the search on screen; one left open is dropped. */
    public data class Open(
        /** The search. */
        val query: SearchQuery,
        /** What it can be narrowed by; null when no answer to this very search is held, and they are read. */
        val facets: SearchFacets?,
        /** How many it has. */
        val count: HitCount = HitCount.Unknown,
    ) : FilterDraftIntent

    /** Picks [value] of the feature [slug], or drops it when it is picked. */
    public data class Toggle(
        /** The feature. */
        val slug: String,
        /** The value. */
        val value: String,
    ) : FilterDraftIntent

    /** Picks exactly [values] of the feature [slug]. */
    public data class Choose(
        /** The feature. */
        val slug: String,
        /** The values; none drops the filter. */
        val values: List<String>,
    ) : FilterDraftIntent

    /** Narrows the feature [slug] to [range]. */
    public data class Narrow(
        /** The feature. */
        val slug: String,
        /** The ends in either order; empty drops the filter. */
        val range: SearchRange,
    ) : FilterDraftIntent

    /** Searches inside [category], the ids from the root to it joined with `/`; null for all of them. */
    public data class Enter(
        /** The category. */
        val category: String?,
    ) : FilterDraftIntent

    /** Takes every value and range off the draft. */
    public data object Clear : FilterDraftIntent

    /** Reads again what the draft can be narrowed by, after that failed. */
    public data object Retry : FilterDraftIntent

    /** Applies the draft and closes it. */
    public data object Confirm : FilterDraftIntent

    /** Closes the draft and leaves the search as it was. */
    public data object Cancel : FilterDraftIntent
}

/** Effects of [FilterDraftPresenter]. */
public sealed interface FilterDraftEffect {
    /** The person confirmed the draft: show [query]. Not sent when nothing changed. */
    public data class Applied(
        /** The composed search. */
        val query: SearchQuery,
    ) : FilterDraftEffect
}

/**
 * Filters edited as a draft: nothing reaches the search until [FilterDraftIntent.Confirm], and
 * [FilterDraftIntent.Cancel] leaves no trace. While the draft changes, the number of results it would show is
 * read once the changes pause; a number for an earlier draft never replaces a later one.
 */
public class FilterDraftPresenter(
    private val search: StapelSearch,
    context: PresenterContext,
) : Presenter<FilterDraftState, FilterDraftIntent, FilterDraftEffect>(FilterDraftState(), context) {

    /** The draft [FilterDraftState.facets] were read for, null while there are none. */
    private var described: SearchQuery? = null

    /** The count of the search the draft was opened over. */
    private var known: HitCount = HitCount.Unknown

    override suspend fun handle(intent: FilterDraftIntent) {
        when (intent) {
            is FilterDraftIntent.Open -> open(intent)
            is FilterDraftIntent.Toggle -> change { facets.toggle(draft, intent.slug, intent.value) }
            is FilterDraftIntent.Choose -> change { facets.choose(draft, intent.slug, intent.values) }
            is FilterDraftIntent.Narrow -> change { facets.narrow(draft, intent.slug, intent.range) }
            is FilterDraftIntent.Enter -> {
                // Ranges of the old category may go with it.
                reduce { copy(edition = edition + 1) }
                change { facets.enter(draft, intent.category) }
            }
            FilterDraftIntent.Clear -> {
                reduce { copy(edition = edition + 1) }
                change { draft.withoutFilters() }
            }
            FilterDraftIntent.Retry -> if (state.value.error != null) describeNow()
            FilterDraftIntent.Confirm -> {
                val done = state.value
                close()
                if (done.applied != null && !done.draft.sameSearch(done.applied)) emit(FilterDraftEffect.Applied(done.draft))
            }
            FilterDraftIntent.Cancel -> close()
        }
    }

    private fun open(intent: FilterDraftIntent.Open) {
        launch(COUNT) {}
        described = intent.query.takeIf { intent.facets != null }
        known = intent.count
        reduce { FilterDraftState(intent.query, intent.query, intent.facets ?: SearchFacets(), intent.count, edition = edition + 1) }
        if (intent.facets == null) describeNow()
    }

    private fun close() {
        launch(COUNT) {}
        reduce { FilterDraftState(edition = edition) }
    }

    private fun describeNow() {
        reduce { copy(counting = true, describing = true, error = null) }
        launch(COUNT) { describe(state.value.draft) }
    }

    private fun change(next: FilterDraftState.() -> SearchQuery) {
        val before = state.value
        if (before.applied == null) return
        val draft = before.next()
        if (draft == before.draft) return
        reduce { copy(draft = draft, counting = true) }
        launch(COUNT) {
            val described = describes(draft)
            if (described && draft.sameSearch(before.applied)) {
                reduce { copy(count = known, counting = false) }
                return@launch
            }
            delay(COUNT_PAUSE)
            if (described) count(draft) else describe(draft)
        }
    }

    private suspend fun count(draft: SearchQuery) {
        val answer = search.results.count(draft)
        currentCoroutineContext().ensureActive()
        // Without a number the draft can still be confirmed.
        reduce { copy(count = (answer as? StapelResult.Ok)?.value ?: HitCount.Unknown, counting = false) }
    }

    private suspend fun describe(draft: SearchQuery) {
        val answer = search.results.countWithFacets(draft)
        currentCoroutineContext().ensureActive()
        if (answer is StapelResult.Ok) {
            described = draft
            if (state.value.applied?.let { draft.sameSearch(it) } == true) known = answer.value.first
            reduce { copy(count = answer.value.first, facets = answer.value.second, counting = false, describing = false, error = null) }
        } else {
            val failure = (answer as StapelResult.Err).error.takeIf { described == null }
            reduce { copy(count = HitCount.Unknown, counting = false, describing = false, error = failure) }
        }
    }

    /** Whether the facets on screen still fit [draft]: they change only with the category and with a filter another one's values depend on. */
    private fun describes(draft: SearchQuery): Boolean {
        val before = described ?: return false
        val facets = state.value.facets
        fun SearchQuery.values(slug: String) = filters.filterKeys { facets.slugOf(it) == slug }.values.flatten().toSet()
        return draft.category == before.category && facets.parents().all { draft.values(it) == before.values(it) }
    }

    /** The same narrowing in whatever order it was picked, wherever either starts. */
    private fun SearchQuery.sameSearch(other: SearchQuery): Boolean {
        fun SearchQuery.plain() = fromTheStart().copy(filters = filters.mapValues { it.value.sorted() })
        return plain() == other.plain()
    }

    private companion object {
        const val COUNT = "count"

        /** A choice is a tap, not a keystroke, so its number is soon wanted. */
        val COUNT_PAUSE = 250.milliseconds
    }
}
