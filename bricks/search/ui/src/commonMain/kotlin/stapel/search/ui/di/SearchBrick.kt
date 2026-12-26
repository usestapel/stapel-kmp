package stapel.search.ui.di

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
import stapel.search.ui.SearchCardSlot
import stapel.search.ui.SearchCategoryNames
import stapel.search.ui.SearchImages
import stapel.search.ui.SearchPage
import stapel.search.ui.SearchPresenterFactory
import stapel.search.ui.SearchScreens
import stapel.search.ui.SearchUiBundle
import stapel.search.ui.generated.StapelBuildInfo
import stapel.search.ui.internal.BrickSeams
import stapel.search.ui.internal.BrickSeamsFactory
import stapel.search.ui.searchErrorCatalogs
import stapel.search.ui.searchNavContribution
import stapel.ui.PaneMeasure

/**
 * The search brick, for `stapelApp { bricks(SearchBrick(open = { navigator.navigate(MyListing(it.id)) })) }`:
 * the search page over the app's [StapelSearch]. The page is public; the client's health and reindex
 * operations need a session. What it is given holds for the whole app: a [stapel.search.ui.SearchFeed] on any other
 * page draws the same card and pictures.
 *
 * @param open opens a result, in the scope of the search page; null draws results that are not buttons.
 * @param card the app's card of a result.
 * @param images what the deployment's picture references mean, for the default card.
 * @param screens the screen table (replace single screens by delegation to [DefaultSearchScreens]).
 * @param categoryNames what the app calls a category, for the chip that takes it off.
 * @param measure how wide the search page may grow; [PaneMeasure.Full] for an app whose pages take the whole window.
 */
public class SearchBrick(
    private val open: (ScreenScope.(SearchHit) -> Unit)? = null,
    private val card: SearchCardSlot = SearchCardSlot.Default,
    private val images: SearchImages = SearchImages.Addresses,
    private val screens: SearchScreens = DefaultSearchScreens,
    private val categoryNames: SearchCategoryNames = SearchCategoryNames.None,
    private val measure: PaneMeasure = PaneMeasure.Wide,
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
        val seams = seams(context)
        return searchNavContribution(StapelBuildInfo.VERSION) { route ->
            seams.Provide { SearchPage(seams.search, route, open?.let { open -> { hit -> open(hit) } }, card) }
        }
    }

    /** [SearchPresenterFactory] over the app's [StapelSearch] with what this brick was given, chained before [next]. */
    override fun presenters(context: BrickContext, next: PresenterFactory): PresenterFactory =
        BrickSeamsFactory(seams(context), SearchPresenterFactory(context.koin.get<StapelSearch>(), next))

    private fun seams(context: BrickContext) = BrickSeams({ context.koin.get() }, card, images, screens, categoryNames, measure)
}
