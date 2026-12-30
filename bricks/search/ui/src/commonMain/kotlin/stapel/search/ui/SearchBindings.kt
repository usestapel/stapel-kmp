package stapel.search.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.CollectEffects
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.navigation.NavCommand
import stapel.navigation.Route
import stapel.navigation.StapelNavigator
import stapel.navigation.compose.ScreenScope
import stapel.search.StapelSearch
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.place.PlaceChoice
import stapel.search.place.SearchPlaces
import stapel.search.presentation.FilterDraftEffect
import stapel.search.presentation.FilterDraftPresenter
import stapel.search.presentation.SearchBoxPresenter
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchPlacePresenter
import stapel.search.presentation.SearchPresenter
import stapel.search.ui.internal.BrickSeamsPresenter
import stapel.search.ui.internal.Echoes
import kotlin.reflect.KClass

/**
 * Creates this library's presenters for `rememberPresenter` from one [StapelSearch]; other types go to
 * [next]. [SearchPresenter] may take the search to start with as its argument.
 */
public class SearchPresenterFactory(private val search: StapelSearch, private val next: PresenterFactory? = null) : PresenterFactory {
    /** The search presenter of [type], or [next]'s for any other type. */
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = when (type) {
        SearchPresenter::class -> SearchPresenter(search, context, args.firstOrNull() as SearchQuery?)
        FilterDraftPresenter::class -> FilterDraftPresenter(search, context)
        SearchBoxPresenter::class -> SearchBoxPresenter(search, context, args.firstOrNull() as SearchQuery? ?: SearchQuery(), args.getOrNull(1) as String? ?: "")
        SearchPlacePresenter::class -> SearchPlacePresenter(args[0] as SearchPlaces, context, args.getOrNull(1) as PlaceChoice?)
        else -> next?.create(type, context, args) ?: error("SearchPresenterFactory cannot create ${type.simpleName}")
    } as P
}

/** Provides a [SearchPresenterFactory] over [search] (chained to the factory already provided) to [content]. */
@Composable
public fun ProvideSearchPresenters(search: StapelSearch, content: @Composable () -> Unit) {
    val outer = LocalPresenterFactory.current
    val factory = remember(search, outer) { SearchPresenterFactory(search, outer) }
    CompositionLocalProvider(LocalPresenterFactory provides factory, content = content)
}

/**
 * `search.results` bound to [search]. The address and the search follow each other: a new [route] is searched
 * for, and a search composed on screen is written to the address of the same page.
 *
 * @param onOpen opens a result; null when the host opens none.
 * @param card the host's card.
 */
@Composable
public fun ScreenScope.SearchPage(
    search: StapelSearch,
    route: SearchRoute,
    onOpen: ((SearchHit) -> Unit)?,
    card: SearchCardSlot = SearchCardSlot.Default,
) {
    ProvideSearchPresenters(search) {
        val presenter = rememberPresenter<SearchPresenter>()
        val state by presenter.collectState()
        FollowAddress(presenter, state.query?.toQueryString(), route)
        val draft = rememberPresenter<FilterDraftPresenter>()
        val drafted by draft.collectState()
        draft.CollectEffects { effect -> if (effect is FilterDraftEffect.Applied) presenter.dispatch(SearchIntent.Open(effect.query)) }
        LocalSearchScreens.current.Results(state, drafted, presenter::dispatch, draft::dispatch, onOpen, card)
    }
}

/** Keeps [route] and the search of [presenter] ([address]) the same, whichever of them changes. */
@Composable
private fun ScreenScope.FollowAddress(presenter: SearchPresenter, address: String?, route: SearchRoute) {
    // Under or beside another screen the page has no address to write to: the write would open a second page.
    val onTop = navigator.state.collectAsState().value.top?.uid == entry.uid
    Follow(presenter, address, route.address, writable = onTop) { rewrite(SearchRoute(it)) }
}

/**
 * Keeps the search of [presenter] ([address]) and the one [given] to it the same, whichever of them changes: a new
 * [given] is searched for, and a search composed on screen is handed to [write] while it is [writable].
 */
@Composable
private fun Follow(presenter: SearchPresenter, address: String?, given: String, writable: Boolean, write: (String) -> Unit) {
    val written = remember(presenter) { Echoes<String>() }
    var followed by rememberSaveable(presenter) { mutableStateOf<String?>(null) }
    LaunchedEffect(presenter, given) {
        // Coming back to the page is not a new address. After a restart the presenter has no search yet.
        val fresh = given != followed || presenter.state.value.query == null
        followed = given
        if (fresh && !written.returned(given)) presenter.dispatch(SearchIntent.Open(SearchQuery.parse(given)))
    }
    val latest by rememberUpdatedState(write)
    LaunchedEffect(presenter, address, writable) {
        if (address != null && writable && address != given) {
            written.sent(address)
            latest(address)
        }
    }
}

/**
 * Changes the route of this page while it is on top; dropped otherwise, also when the page was left a moment ago and
 * is still drawn. The command says nothing of two panes: told of them, one from the list pane would open a new page
 * beside this one.
 */
internal fun ScreenScope.rewrite(route: Route) {
    val navigator = navigator
    if (navigator is StapelNavigator) navigator.dispatch(NavCommand.Push(route, singleTop = true, from = entry.uid))
    else navigator.navigate(route, singleTop = true)
}

/**
 * [SearchFeed] of the app's search brick, for any page of an app that installs `SearchBrick`: the service, the card,
 * the pictures and the screens are the brick's.
 *
 * @param onOpen opens a result; null when the host opens none.
 * @param card another card than the brick's; null for the brick's.
 * @param onQueryChange takes the search as changed on screen; null leaves the filters and the order to the feed.
 */
@Composable
public fun SearchFeed(
    query: SearchQuery,
    onOpen: ((SearchHit) -> Unit)?,
    card: SearchCardSlot? = null,
    onQueryChange: ((SearchQuery) -> Unit)? = null,
) {
    val seams = rememberPresenter<BrickSeamsPresenter>().seams
    seams.Provide { SearchFeed(seams.search, query, onOpen, card ?: seams.card, onQueryChange) }
}

/**
 * The results of [query] without a field, for a host's own page: the feed of a category, a seller's listings. It
 * scrolls itself.
 *
 * Without [onQueryChange] the filters and the order chosen in it are its own and start over with another [query].
 * With it the host holds the search: every change on screen is handed over, and the feed shows whatever [query] is
 * given back. A host that keeps it in its own address ([SearchQuery.toQueryString], [SearchQuery.parse]) has the
 * filters survive a reload and travel with a link.
 *
 * @param onOpen opens a result; null when the host opens none.
 * @param card the host's card.
 * @param onQueryChange takes the search as changed on screen, [query] with other filters or another order.
 */
@Composable
public fun SearchFeed(
    search: StapelSearch,
    query: SearchQuery,
    onOpen: ((SearchHit) -> Unit)?,
    card: SearchCardSlot = SearchCardSlot.Default,
    onQueryChange: ((SearchQuery) -> Unit)? = null,
) {
    ProvideSearchPresenters(search) {
        val held = onQueryChange != null
        // A held search changes while its feed stays: what tells one feed from another is what a person cannot change in it.
        val scope = listOf(query.type, query.text, query.category, query.owner, query.language)
        val presenter = if (held) rememberPresenter<SearchPresenter>(null, scope) else rememberPresenter<SearchPresenter>(query)
        val state by presenter.collectState()
        if (onQueryChange != null) {
            Follow(presenter, state.query?.toQueryString(), query.toQueryString(), writable = true) { onQueryChange(SearchQuery.parse(it)) }
        }
        val draft = if (held) rememberPresenter<FilterDraftPresenter>(scope) else rememberPresenter<FilterDraftPresenter>(query)
        val drafted by draft.collectState()
        draft.CollectEffects { effect -> if (effect is FilterDraftEffect.Applied) presenter.dispatch(SearchIntent.Open(effect.query)) }
        LocalSearchScreens.current.Feed(state, drafted, presenter::dispatch, draft::dispatch, onOpen, card)
    }
}
