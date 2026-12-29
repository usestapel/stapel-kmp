package stapel.categories.ui.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import org.koin.core.module.Module
import stapel.app.di.BrickContext
import stapel.app.di.StapelBrick
import stapel.categories.StapelCategories
import stapel.categories.di.categoriesModule
import stapel.categories.model.Category
import stapel.categories.ui.BrickPages
import stapel.categories.ui.CategoriesPresenterFactory
import stapel.categories.ui.CategoriesScreens
import stapel.categories.ui.CategoriesUiBundle
import stapel.categories.ui.CategoryFeedSlot
import stapel.categories.ui.CategoryImages
import stapel.categories.ui.CategoryPage
import stapel.categories.ui.Catalog
import stapel.categories.ui.DefaultCategoriesScreens
import stapel.categories.ui.LocalBrickPages
import stapel.categories.ui.LocalCategoriesScreens
import stapel.categories.ui.LocalCategoryImages
import stapel.categories.ui.TileMinWidth
import stapel.categories.ui.categoriesErrorCatalogs
import stapel.categories.ui.categoriesNavContribution
import stapel.categories.ui.generated.StapelBuildInfo
import stapel.i18n.I18nBundle
import stapel.mvi.compose.PresenterFactory
import stapel.navigation.compose.NavContribution
import stapel.result.text.ErrorCatalog
import stapel.ui.PaneMeasure

/**
 * The categories brick, for `stapelApp { bricks(CategoriesBrick(feed = { MyFeed(it) })) }`: the catalogue
 * and category pages over the app's [StapelCategories]. Both pages are public; the client's staff and
 * service operations need a session.
 *
 * @param feed the items of a category, drawn by the app (its search library's feed); null lists none.
 * @param images what the deployment's icon references mean.
 * @param screens the screen table (replace single screens by delegation to [DefaultCategoriesScreens]).
 * @param measure how wide both pages may grow; [PaneMeasure.Full] for an app whose pages take the whole window.
 * @param minTileWidth the least width of a tile on both pages, 104 dp by default; a grid has fewer columns when a word
 *   of a caption needs more.
 * @param belowCatalog the app's own content under the tiles of the catalogue, see `CatalogScreen(below)`.
 * @param belowCategory the app's own content under the tiles of a category, see `CategoryScreen(below)`.
 */
public class CategoriesBrick(
    private val feed: CategoryFeedSlot? = null,
    private val images: CategoryImages = CategoryImages.Addresses,
    private val screens: CategoriesScreens = DefaultCategoriesScreens,
    measure: PaneMeasure = PaneMeasure.Reading,
    minTileWidth: Dp = TileMinWidth,
    belowCatalog: (@Composable () -> Unit)? = null,
    belowCategory: (@Composable (Category) -> Unit)? = null,
) : StapelBrick {
    private val pages = BrickPages(measure, minTileWidth, belowCatalog, belowCategory)

    /** `categories`, the backend library key. */
    override val key: String = "categories"

    /** [CategoriesUiBundle] (en, ru). */
    override val strings: List<I18nBundle> = listOf(CategoriesUiBundle)

    /** The contract's English texts ([categoriesErrorCatalogs]). */
    override val errorCatalogs: List<ErrorCatalog> = categoriesErrorCatalogs()

    /** `categoriesModule()`. */
    override fun modules(): List<Module> = listOf(categoriesModule())

    /** The two destinations over the app's [StapelCategories]. */
    override fun navigation(context: BrickContext): NavContribution {
        fun categories(): StapelCategories = context.koin.get()
        return categoriesNavContribution(
            version = StapelBuildInfo.VERSION,
            catalog = { Seams { Catalog(remember(context) { categories() }) } },
            category = { route -> Seams { CategoryPage(remember(context) { categories() }, route, feed) } },
        )
    }

    /** [CategoriesPresenterFactory] over the app's [StapelCategories], chained before [next]. */
    override fun presenters(context: BrickContext, next: PresenterFactory): PresenterFactory =
        CategoriesPresenterFactory(context.koin.get<StapelCategories>(), next)

    @Composable
    private fun Seams(content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalCategoriesScreens provides screens, LocalCategoryImages provides images, LocalBrickPages provides pages,
            content = content,
        )
    }
}
