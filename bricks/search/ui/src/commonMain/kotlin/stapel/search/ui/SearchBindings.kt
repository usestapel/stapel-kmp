package stapel.search.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import stapel.navigation.Navigator
import stapel.navigation.Route
import stapel.navigation.StapelNavigator
import stapel.navigation.compose.ScreenScope
import stapel.search.StapelSearch
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.presentation.FilterDraftEffect
import stapel.search.presentation.FilterDraftPresenter
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchPresenter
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
    val written = remember { Echoes<String>() }
    var followed by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(route.address) {
        // Coming back to the page is not a new address. After a restart the presenter has no search yet.
        val fresh = route.address != followed || presenter.state.value.query == null
        followed = route.address
        if (fresh && !written.returned(route.address)) presenter.dispatch(SearchIntent.Open(route.query))
    }
    // Under or beside another screen the page has no address to write to: the write would open a second page.
    val onTop = navigator.state.collectAsState().value.top?.uid == entry.uid
    LaunchedEffect(address, onTop) {
        if (address != null && onTop && address != route.address) {
            written.sent(address)
            navigator.rewrite(SearchRoute(address))
        }
    }
}

/** Changes the route of the entry on top. In two panes a plain `navigate` would put a new page in its place, field and all. */
private fun Navigator.rewrite(route: Route) {
    if (this is StapelNavigator) dispatch(NavCommand.Push(route, singleTop = true)) else navigate(route, singleTop = true)
}

/**
 * The results of [query] without a field, for a host's own page: the feed of a category, a seller's listings.
 * Filters and order chosen in it are its own and start over with another [query]. It scrolls itself.
 *
 * @param onOpen opens a result; null when the host opens none.
 * @param card the host's card.
 */
@Composable
public fun SearchFeed(
    search: StapelSearch,
    query: SearchQuery,
    onOpen: ((SearchHit) -> Unit)?,
    card: SearchCardSlot = SearchCardSlot.Default,
) {
    ProvideSearchPresenters(search) {
        val presenter = rememberPresenter<SearchPresenter>(query)
        val state by presenter.collectState()
        val draft = rememberPresenter<FilterDraftPresenter>(query)
        val drafted by draft.collectState()
        draft.CollectEffects { effect -> if (effect is FilterDraftEffect.Applied) presenter.dispatch(SearchIntent.Open(effect.query)) }
        LocalSearchScreens.current.Feed(state, drafted, presenter::dispatch, draft::dispatch, onOpen, card)
    }
}
