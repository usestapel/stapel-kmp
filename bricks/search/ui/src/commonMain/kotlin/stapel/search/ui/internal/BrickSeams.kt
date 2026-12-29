package stapel.search.ui.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.PresenterFactory
import stapel.search.StapelSearch
import stapel.search.ui.LocalSearchCategoryNames
import stapel.search.ui.LocalSearchImages
import stapel.search.ui.LocalSearchScreens
import stapel.search.ui.SearchCardSlot
import stapel.search.ui.SearchCategoryNames
import stapel.search.ui.SearchImages
import stapel.search.ui.SearchScreens
import stapel.ui.PaneMeasure
import kotlin.reflect.KClass

/** How wide the brick was told its page may grow, where the brick draws; `LocalSearchMeasure` of a subtree stands over it. */
internal val LocalBrickMeasure = staticCompositionLocalOf { PaneMeasure.Wide }

/** What an app gave the search brick, for everything this library draws in that app. */
internal class BrickSeams(
    search: () -> StapelSearch,
    val card: SearchCardSlot,
    val images: SearchImages,
    val screens: SearchScreens,
    val names: SearchCategoryNames,
    val measure: PaneMeasure,
) {
    val search: StapelSearch by lazy(search)

    @Composable
    fun Provide(content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalSearchScreens provides screens, LocalSearchImages provides images, LocalSearchCategoryNames provides names,
            LocalBrickMeasure provides measure,
            content = content,
        )
    }
}

/**
 * Carries [seams] to any place of the app: the presenter factory is what a brick has in every composition of its app,
 * not only around its own pages.
 */
internal class BrickSeamsPresenter(val seams: BrickSeams, context: PresenterContext) : Presenter<Unit, Unit, Nothing>(Unit, context) {
    override suspend fun handle(intent: Unit) = Unit
}

/** Creates [BrickSeamsPresenter] over [seams]; other types go to [next]. */
internal class BrickSeamsFactory(private val seams: BrickSeams, private val next: PresenterFactory) : PresenterFactory {
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P =
        if (type == BrickSeamsPresenter::class) BrickSeamsPresenter(seams, context) as P else next.create(type, context, args)
}
