package stapel.search.presentation

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.paging.PagingMachine
import stapel.mvi.paging.PagingState
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.search.StapelSearch
import stapel.search.error.SearchError
import stapel.search.error.SearchErrorReason
import stapel.search.facet.ActiveFilter
import stapel.search.facet.active
import stapel.search.facet.remove
import stapel.search.internal.cutTo
import stapel.search.model.HitCount
import stapel.search.model.SearchAnswer
import stapel.search.model.SearchCategory
import stapel.search.model.SearchCursor
import stapel.search.model.SearchFacets
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.model.SearchSuggestions
import stapel.search.model.SuggestedCategory
import stapel.wire.Page
import stapel.wire.PageCursor
import kotlin.time.Duration.Companion.milliseconds

/**
 * State of [SearchPresenter].
 *
 * @property query the search, null until one is opened.
 * @property answered the search [results], [count] and [facets] belong to; differs from [query] while the next
 *   answer is on its way.
 * @property results the rows and the next page. While a changed search is read the rows of the previous one stay,
 *   marked refreshing; when it fails they go, for they answer another question. A failed refresh or next page of
 *   the same search keeps them.
 * @property count how many match [answered].
 * @property facets what [answered] can be narrowed by; kept while the next answer is read.
 * @property sort the order in force: the one asked for, else the one the server applied.
 * @property input what stands in the search field.
 * @property inputEdition goes up whenever [input] was set by anything but typing (a new address, a suggestion
 *   taken): a field takes [input] over then and keeps its own text otherwise.
 * @property suggestions what to offer for [input].
 * @property category what the server says the category of [answered] is.
 */
public data class SearchState(
    val query: SearchQuery? = null,
    val answered: SearchQuery? = null,
    val results: PagingState<SearchHit> = PagingState(),
    val count: HitCount = HitCount.Unknown,
    val facets: SearchFacets = SearchFacets(),
    val sort: String? = null,
    val input: String = "",
    val inputEdition: Int = 0,
    val suggestions: SearchSuggestions = SearchSuggestions(),
    val category: SearchCategory? = null,
) {
    /** What the search is narrowed by, for a row of removable chips. */
    val active: List<ActiveFilter> get() = query?.let { facets.active(it) }.orEmpty().map { filter ->
        if (filter is ActiveFilter.Category && filter.category == answered?.category) filter.copy(resolved = category) else filter
    }

    /** True while [results], [count] and [facets] still belong to the previous search, and after this one failed. */
    val outdated: Boolean get() = query != answered

    /** [query] with what stands in the field, searched for already or not; what a filter draft is opened over. */
    val composed: SearchQuery? get() = if (query == null || input == query.text) query else query.withText(input).takeIf { it.text != query.text } ?: query
}

/** Intents of [SearchPresenter]. */
public sealed interface SearchIntent {
    /**
     * Shows [query]: a new address, or a search composed elsewhere (a filter draft). The search on screen already
     * is not read again.
     */
    public data class Open(
        /** The search. */
        val query: SearchQuery,
    ) : SearchIntent

    /** The text in the field changed; it is searched for once the typing pauses. */
    public data class Type(
        /** The whole text. */
        val text: String,
    ) : SearchIntent

    /** Searches for [text] now (the keyboard's search key, a suggested text); null for what is typed. */
    public data class Submit(
        /** The text, null for the field's. */
        val text: String? = null,
    ) : SearchIntent

    /**
     * Goes to a suggested category with the search its count was made for: the document type and the language stay,
     * the filters, the place, the seller and the order do not.
     */
    public data class Enter(
        /** The suggestion. */
        val category: SuggestedCategory,
    ) : SearchIntent

    /** Stops offering suggestions for what is typed; typing on brings new ones. */
    public data object HideSuggestions : SearchIntent

    /** Takes one narrowing off. */
    public data class Remove(
        /** The narrowing. */
        val filter: ActiveFilter,
    ) : SearchIntent

    /** Takes every value and range off; the text, the category, the place and the order stay. */
    public data object ClearFilters : SearchIntent

    /** Orders the results by [sort]; null leaves it to the server. */
    public data class Sort(
        /** The order. */
        val sort: String?,
    ) : SearchIntent

    /** Appends the next page. */
    public data object LoadMore : SearchIntent

    /** Reads the search again from its beginning, keeping the rows meanwhile. */
    public data object Refresh : SearchIntent

    /** Reads again what failed: the first page, the refresh or the next page. */
    public data object Retry : SearchIntent
}

/**
 * A search and its results: the rows page by page, how many there are, what they can be narrowed by, and what to
 * offer while a person types. The latest search wins: an answer to an earlier one is never shown, however late.
 *
 * @param initial the search to start with; null waits for [SearchIntent.Open].
 */
public class SearchPresenter(
    private val search: StapelSearch,
    context: PresenterContext,
    initial: SearchQuery? = null,
) : Presenter<SearchState, SearchIntent, Nothing>(
    SearchState(query = initial, sort = initial?.sort, input = initial?.text.orEmpty()),
    context,
) {

    private val pages = PagingMachine<SearchHit, SearchError>(context.scope, search.clock, { it.id }, ::fetch)

    /** Whether the rows were read from the top because the position after them was lost, and none was appended since. */
    private var restarted = false

    init {
        launch(PAGES) { pages.state.collect { paged -> reduce { copy(results = shown(paged)) } } }
        if (initial != null) read()
    }

    override suspend fun handle(intent: SearchIntent) {
        when (intent) {
            is SearchIntent.Open -> if (intent.query != state.value.query) open(intent.query)
            is SearchIntent.Type -> type(intent.text)
            is SearchIntent.Submit -> submit(intent.text ?: state.value.input)
            is SearchIntent.Enter -> enter(intent.category)
            SearchIntent.HideSuggestions -> hideSuggestions()
            is SearchIntent.Remove -> change { state.value.facets.remove(this, intent.filter) }
            SearchIntent.ClearFilters -> change { withoutFilters() }
            is SearchIntent.Sort -> change { withSort(intent.sort) }
            SearchIntent.LoadMore -> if (state.value.results.canLoadMore) pages.loadMore()
            SearchIntent.Refresh -> refresh()
            SearchIntent.Retry -> pages.retry()
        }
    }

    private fun enter(category: SuggestedCategory) {
        val now = state.value.query ?: SearchQuery()
        open(SearchQuery(type = now.type, language = now.language).withText(category.text).withCategory(category.category))
    }

    private fun change(next: SearchQuery.() -> SearchQuery) {
        state.value.query?.let { open(it.next()) }
    }

    /** Shows [query] and lets go of whatever was being typed. */
    private fun open(query: SearchQuery) {
        forgetTyping()
        val before = state.value.query
        reduce { copy(query = query, input = query.text, inputEdition = inputEdition + 1, suggestions = SearchSuggestions(), sort = query.sort ?: sort) }
        if (query != before) read()
    }

    private fun read() {
        restarted = false
        val rows = pages.state.value.content as? Resource.Ready
        pages.start(rows?.takeIf { state.value.results.content is Resource.Ready }?.let { it.copy(freshness = it.freshness.copy(refreshError = null)) })
    }

    /** Drops the search and the offers waiting for the typing to pause. */
    private fun forgetTyping() {
        launch(COMMIT) {}
        launch(SUGGEST) {}
    }

    private fun hideSuggestions() {
        launch(SUGGEST) {}
        reduce { copy(suggestions = SearchSuggestions()) }
    }

    private fun refresh() {
        restarted = false
        val query = state.value.query ?: return
        // A search opened in its middle is read from the beginning.
        if (query.cursor != null) open(query.fromTheStart()) else pages.refresh()
    }

    private fun type(text: String) {
        val typed = text.cutTo(SearchQuery.MAX_TEXT)
        if (typed == state.value.input) return
        reduce { copy(input = typed) }
        launch(COMMIT) {
            delay(COMMIT_PAUSE)
            commit(typed)
        }
        launch(SUGGEST) {
            if (typed.trim().length < SUGGEST_FROM) {
                reduce { copy(suggestions = SearchSuggestions()) }
                return@launch
            }
            delay(SUGGEST_PAUSE)
            val query = state.value.query ?: SearchQuery()
            val answer = search.results.suggest(typed.trim(), query.type, query.language)
            currentCoroutineContext().ensureActive()
            // Offers are an extra: without them the search still works.
            reduce { copy(suggestions = (answer as? StapelResult.Ok)?.value ?: SearchSuggestions()) }
        }
    }

    private fun submit(text: String) {
        forgetTyping()
        reduce { copy(input = text, inputEdition = inputEdition + 1, suggestions = SearchSuggestions()) }
        commit(text)
    }

    /** Searches for [text] and leaves the field as the person has it, a trailing space included. */
    private fun commit(text: String) {
        val query = state.value.query ?: SearchQuery()
        val next = query.withText(text)
        if (next.text == query.text && state.value.query != null) return
        reduce { copy(query = next) }
        read()
    }

    private suspend fun fetch(cursor: PageCursor?): StapelResult<Page<SearchHit>, SearchError> {
        val query = state.value.query ?: return StapelResult.Ok(HitPage(emptyList(), null))
        val at = if (cursor == null) query else query.copy(cursor = SearchCursor(cursor.text))
        var answer = search.results.page(at)
        // The answer to a search that has changed meanwhile stops here.
        currentCoroutineContext().ensureActive()
        val lost = (answer as? StapelResult.Err)?.error?.reason == SearchErrorReason.BadCursor
        if (cursor != null) {
            if (lost && !restarted) startOver() else restarted = false
        } else if (lost && query.cursor != null) {
            answer = search.results.page(query.fromTheStart())
        }
        // Starting over ends this read too.
        currentCoroutineContext().ensureActive()
        return when (answer) {
            is StapelResult.Ok -> StapelResult.Ok(answer.value.also { if (cursor == null) answered(query, it) }.page())
            is StapelResult.Err -> answer
        }
    }

    /**
     * The server no longer knows the position after the last row, and asking for it again never helps: the search is
     * read from its top, and the rows go, for the new answer may be ordered otherwise. When the very next position is
     * lost too, the next page fails instead, so a list that cannot be paged is not read in a circle; a retry starts over.
     */
    private fun startOver() {
        reduce { copy(query = query?.fromTheStart()) }
        pages.start()
        restarted = true
    }

    private fun answered(query: SearchQuery, answer: SearchAnswer) {
        reduce { copy(answered = query, count = answer.count, facets = answer.facets, sort = query.sort ?: answer.sort, category = answer.category) }
    }

    /** The rows of another search are not shown once this one has failed. */
    private fun SearchState.shown(paged: PagingState<SearchHit>): PagingState<SearchHit> {
        val freshness = (paged.content as? Resource.Ready)?.freshness
        val failure = freshness?.refreshError
        return if (failure == null || !outdated) paged else PagingState(if (freshness.refreshing) Resource.Loading else Resource.Failed(failure))
    }

    private fun SearchAnswer.page() = HitPage(hits, next?.let { PageCursor(it.anchor) })

    private class HitPage(override val items: List<SearchHit>, override val nextCursor: PageCursor?) : Page<SearchHit> {
        override val prevCursor: PageCursor? get() = null
        override val total: Int? get() = null
    }

    private companion object {
        const val PAGES = "pages"
        const val COMMIT = "commit"
        const val SUGGEST = "suggest"

        /** One or two letters match nearly everything. */
        const val SUGGEST_FROM = 3
        val COMMIT_PAUSE = 350.milliseconds
        val SUGGEST_PAUSE = 150.milliseconds
    }
}
