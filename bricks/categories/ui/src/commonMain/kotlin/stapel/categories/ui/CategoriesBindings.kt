package stapel.categories.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import stapel.categories.StapelCategories
import stapel.categories.model.CategoryEntry
import stapel.categories.model.CategoryShelf
import stapel.categories.presentation.CategoryIntent
import stapel.categories.presentation.CategoryPresenter
import stapel.categories.presentation.ShelfPresenter
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.navigation.NavCommand
import stapel.navigation.Navigator
import stapel.navigation.Route
import stapel.navigation.StapelNavigator
import stapel.navigation.compose.ScreenScope
import kotlin.reflect.KClass

/**
 * Creates this library's presenters for `rememberPresenter` from one [StapelCategories]; other types go
 * to [next]. [ShelfPresenter] takes the shelf as its argument, [CategoryPresenter] the slug.
 */
public class CategoriesPresenterFactory(private val categories: StapelCategories, private val next: PresenterFactory? = null) : PresenterFactory {
    /** The catalogue presenter of [type], or [next]'s for any other type. */
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = when (type) {
        ShelfPresenter::class -> ShelfPresenter(categories, context, args[0] as CategoryShelf)
        CategoryPresenter::class -> CategoryPresenter(categories, context, args[0] as String)
        else -> next?.create(type, context, args) ?: error("CategoriesPresenterFactory cannot create ${type.simpleName}")
    } as P
}

/** Provides a [CategoriesPresenterFactory] over [categories] (chained to the factory already provided) to [content]. */
@Composable
public fun ProvideCategoriesPresenters(categories: StapelCategories, content: @Composable () -> Unit) {
    val outer = LocalPresenterFactory.current
    val factory = remember(categories, outer) { CategoriesPresenterFactory(categories, outer) }
    CompositionLocalProvider(LocalPresenterFactory provides factory, content = content)
}

/** `categories.catalog` bound to [categories]. */
@Composable
public fun ScreenScope.Catalog(categories: StapelCategories) {
    ProvideCategoriesPresenters(categories) {
        val presenter = rememberPresenter<ShelfPresenter>(CategoryShelf.Roots)
        val state by presenter.collectState()
        LocalCategoriesScreens.current.Catalog(state, presenter::dispatch) { navigator.navigate(CategoryRoute(it.slug)) }
    }
}

/** `categories.category` bound to [categories]; the items are the host's [feed], whose parameters are kept in the address. */
@Composable
public fun ScreenScope.CategoryPage(categories: StapelCategories, route: CategoryRoute, feed: CategoryFeedSlot?) {
    ProvideCategoriesPresenters(categories) {
        val presenter = rememberPresenter<CategoryPresenter>(route.slug)
        val state by presenter.collectState()
        LocalCategoriesScreens.current.Category(
            state, presenter::dispatch,
            onOpen = { navigator.navigate(CategoryRoute(it.slug)) },
            onCatalog = { navigator.navigate(CatalogRoute) },
            feed = feed?.let { host ->
                CategoryFeedSlot { asked ->
                    host.Feed(
                        asked.copy(
                            params = route.params.flatMap { (name, values) -> values.map { name to it } },
                            onParams = { params ->
                                // Under another screen the page has no address to write to: the write would open a second page.
                                if (navigator.state.value.top?.uid == entry.uid) {
                                    navigator.rewrite(route.copy(params = params.groupBy({ (name, _) -> name }, { (_, value) -> value })))
                                }
                            },
                            unselect = { presenter.dispatch(CategoryIntent.Select(null)) },
                            open = { navigator.navigate(it) },
                        ),
                    )
                }
            },
        )
    }
}

/** Changes the route of the entry on top. In two panes a plain `navigate` would put a new page in its place. */
private fun Navigator.rewrite(route: Route) {
    if (this is StapelNavigator) dispatch(NavCommand.Push(route, singleTop = true)) else navigate(route, singleTop = true)
}

/**
 * The featured categories as tiles, for a host's own screen. Draws nothing while the shelf is empty,
 * loading or unreadable: a home screen does not stop at it.
 */
@Composable
public fun ScreenScope.FeaturedCategories(categories: StapelCategories) {
    ProvideCategoriesPresenters(categories) {
        val presenter = rememberPresenter<ShelfPresenter>(CategoryShelf.Featured)
        val state by presenter.collectState()
        if (state.categories.isNotEmpty()) {
            CategoryTileGrid(
                state.categories.map { CategoryEntry.Row(it.copy(icon = it.carouselIcon ?: it.icon)) },
                onOpen = { navigator.navigate(CategoryRoute(it.slug)) },
            )
        }
    }
}
