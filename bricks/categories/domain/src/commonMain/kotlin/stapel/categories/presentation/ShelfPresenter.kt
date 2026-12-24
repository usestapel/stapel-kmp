package stapel.categories.presentation

import kotlinx.coroutines.flow.collectLatest
import stapel.categories.StapelCategories
import stapel.categories.error.CategoriesError
import stapel.categories.model.Category
import stapel.categories.model.CategoryShelf
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.state.Resource

/**
 * State of [ShelfPresenter].
 *
 * @property shelf which shelf.
 * @property categories the categories, in the operator's order.
 * @property loading true until the first read settled.
 * @property refreshing a held shelf is being read again.
 * @property error why the shelf could not be read; null while [categories] can be shown.
 */
public data class ShelfState(
    val shelf: CategoryShelf,
    val categories: List<Category> = emptyList(),
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: CategoriesError? = null,
)

/** Intents of [ShelfPresenter]. */
public sealed interface ShelfIntent {
    /** Reads the shelf again. */
    public data object Refresh : ShelfIntent
}

/**
 * One flat shelf of the catalogue: its top level, or the featured categories.
 *
 * @param shelf which shelf.
 */
public class ShelfPresenter(
    private val categories: StapelCategories,
    context: PresenterContext,
    private val shelf: CategoryShelf,
) : Presenter<ShelfState, ShelfIntent, Nothing>(ShelfState(shelf), context) {

    init {
        observe()
    }

    override suspend fun handle(intent: ShelfIntent) {
        when (intent) {
            ShelfIntent.Refresh -> if (state.value.error != null) {
                reduce { copy(loading = true, error = null) }
                observe()
            } else {
                categories.catalog.refresh()
            }
        }
    }

    private fun observe() {
        launch(OBSERVE) {
            categories.catalog.shelf(shelf).collectLatest { r ->
                when (r) {
                    is Resource.Loading -> Unit
                    is Resource.Ready -> reduce { copy(categories = r.data, loading = false, refreshing = r.freshness.refreshing, error = null) }
                    is Resource.Failed -> reduce { copy(loading = false, refreshing = false, error = CategoriesError.of(r.error)) }
                }
            }
        }
    }

    private companion object {
        const val OBSERVE = "observe"
    }
}
