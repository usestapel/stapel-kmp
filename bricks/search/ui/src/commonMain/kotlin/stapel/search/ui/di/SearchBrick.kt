package stapel.search.ui.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import org.koin.core.module.Module
import stapel.app.di.BrickContext
import stapel.app.di.StapelBrick
import stapel.i18n.I18nBundle
import stapel.mvi.compose.PresenterFactory
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.ScreenScope
import stapel.result.text.ErrorCatalog
import stapel.search.StapelSearch
import stapel.search.di.searchModule
import stapel.search.model.SearchHit
import stapel.search.ui.DefaultSearchScreens
import stapel.search.ui.LocalSearchImages
import stapel.search.ui.LocalSearchScreens
import stapel.search.ui.SearchCardSlot
import stapel.search.ui.SearchImages
import stapel.search.ui.SearchPage
import stapel.search.ui.SearchPresenterFactory
import stapel.search.ui.SearchScreens
import stapel.search.ui.SearchUiBundle
import stapel.search.ui.generated.StapelBuildInfo
import stapel.search.ui.searchErrorCatalogs
import stapel.search.ui.searchNavContribution

/**
 * The search brick, for `stapelApp { bricks(SearchBrick(open = { navigator.navigate(MyListing(it.id)) })) }`:
 * the search page over the app's [StapelSearch]. The page is public; the client's health and reindex
 * operations need a session.
 *
 * @param open opens a result, in the scope of the search page; null draws results that are not buttons.
 * @param card the app's card of a result.
 * @param images what the deployment's picture references mean, for the default card.
 * @param screens the screen table (replace single screens by delegation to [DefaultSearchScreens]).
 */
public class SearchBrick(
    private val open: (ScreenScope.(SearchHit) -> Unit)? = null,
    private val card: SearchCardSlot = SearchCardSlot.Default,
    private val images: SearchImages = SearchImages.Addresses,
    private val screens: SearchScreens = DefaultSearchScreens,
) : StapelBrick {
    /** `search`, the backend library key. */
    override val key: String = "search"

    /** [SearchUiBundle] (en, ru). */
    override val strings: List<I18nBundle> = listOf(SearchUiBundle)

    /** The contract's English texts ([searchErrorCatalogs]). */
    override val errorCatalogs: List<ErrorCatalog> = searchErrorCatalogs()

    /** `searchModule()`. */
    override fun modules(): List<Module> = listOf(searchModule())

    /** The search page over the app's [StapelSearch]. */
    override fun navigation(context: BrickContext): NavContribution {
        fun search(): StapelSearch = context.koin.get()
        return searchNavContribution(StapelBuildInfo.VERSION) { route ->
            Seams { SearchPage(remember(context) { search() }, route, open?.let { open -> { hit -> open(hit) } }, card) }
        }
    }

    /** [SearchPresenterFactory] over the app's [StapelSearch], chained before [next]. */
    override fun presenters(context: BrickContext, next: PresenterFactory): PresenterFactory =
        SearchPresenterFactory(context.koin.get<StapelSearch>(), next)

    @Composable
    private fun Seams(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalSearchScreens provides screens, LocalSearchImages provides images, content = content)
    }
}
