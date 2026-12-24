package stapel.categories.presentation

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import stapel.categories.StapelCategories
import stapel.categories.catalog.BrowseStage
import stapel.categories.catalog.ChildControl
import stapel.categories.catalog.browsePath
import stapel.categories.catalog.browseStage
import stapel.categories.catalog.childControl
import stapel.categories.error.CategoriesError
import stapel.categories.error.CategoriesErrorReason
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.ChildrenPresentation
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.state.Resource

/**
 * State of [CategoryPresenter].
 *
 * @property slug the address.
 * @property category the category, once read.
 * @property path the categories from the root to [category], inclusive; only [category] until the
 *   ancestors are read. [trail] is the part a screen shows.
 * @property entries what browsing shows under the category.
 * @property entriesLoading true until the first read of [entries] settled.
 * @property selected the value picked among [entries] on a feed, null for all items.
 * @property loading true until the first read of [category] settled.
 * @property error why the category or its entries could not be read.
 * @property entryCounts how many entries (subcategories and pointers) a category of [path] shows, by id,
 *   where the server's child count alone does not tell.
 */
public data class CategoryState(
    val slug: String,
    val category: Category? = null,
    val path: List<Category> = emptyList(),
    val entries: List<CategoryEntry> = emptyList(),
    val entriesLoading: Boolean = false,
    val selected: CategoryEntry.Value? = null,
    val loading: Boolean = true,
    val error: CategoriesError? = null,
    val entryCounts: Map<Int, Int> = emptyMap(),
) {
    /** What the screen shows; null until the category is read. */
    val stage: BrowseStage? get() = category?.let { browseStage(it, path.dropLast(1).lastOrNull()) }

    /** The path as a person walked it, without the levels browsing skips. */
    val trail: List<Category> get() = browsePath(path, entryCounts)

    /** The control a feed offers for the entries. */
    val control: ChildControl get() = category?.let(::childControl) ?: ChildControl.None

    /** True when there is no category at this address. */
    val notFound: Boolean get() = category == null && error?.reason == CategoriesErrorReason.NotFound
}

/** Intents of [CategoryPresenter]. */
public sealed interface CategoryIntent {
    /** Reads the category and its entries again. */
    public data object Refresh : CategoryIntent

    /** Narrows the feed to [value]; null (or the value already picked) shows all items. */
    public data class Select(
        /** The value, or null for all. */
        val value: CategoryEntry.Value?,
    ) : CategoryIntent
}

/**
 * One category by its address: the category, the path to it, and what browsing shows under it.
 *
 * @param slug the address (`/c/:slug`).
 */
public class CategoryPresenter(
    private val categories: StapelCategories,
    context: PresenterContext,
    private val slug: String,
) : Presenter<CategoryState, CategoryIntent, Nothing>(CategoryState(slug), context) {

    /** The error on screen that came from the entries, so that reading them again clears it and nothing else. */
    private var entriesError: CategoriesError? = null

    init {
        observe()
    }

    override suspend fun handle(intent: CategoryIntent) {
        when (intent) {
            CategoryIntent.Refresh -> if (state.value.error != null) {
                reduce { copy(loading = category == null, error = null) }
                observe()
            } else {
                categories.catalog.refresh()
            }
            is CategoryIntent.Select -> reduce { copy(selected = intent.value.takeIf { it != selected }) }
        }
    }

    private fun observe() {
        launch(OBSERVE) {
            categories.catalog.bySlug(slug).collectLatest { r ->
                when (r) {
                    is Resource.Loading -> Unit
                    is Resource.Ready -> show(r.data)
                    is Resource.Failed -> fail(CategoriesError.of(r.error))
                }
            }
        }
    }

    /** An unknown address takes the category off the screen; any other failure leaves it. */
    private fun fail(failure: CategoriesError) {
        reduce {
            if (failure.reason == CategoriesErrorReason.NotFound) {
                CategoryState(slug, loading = false, error = failure)
            } else {
                copy(loading = false, error = failure)
            }
        }
    }

    private suspend fun show(category: Category): Unit = coroutineScope {
        if (category.childrenAs == ChildrenPresentation.Transparent) {
            // The page of a skipped level is drawn like its parent's, so the parent comes first.
            val known = categories.catalog.path(category)
            val counts = categories.catalog.entryCounts(known)
            present(category, known)
            reduce { copy(entryCounts = counts) }
        } else {
            present(category, listOf(category))
            launch {
                val known = categories.catalog.path(category)
                val counts = categories.catalog.entryCounts(known)
                reduce { copy(path = known, entryCounts = counts) }
            }
        }
        if (category.hasChildren) showEntries(category)
    }

    /** Shows [read]; ancestors already on screen stay until [known] brings them. */
    private fun present(read: Category, known: List<Category>) {
        reduce {
            copy(
                category = read,
                path = if (known.size == 1 && category?.id == read.id) path.dropLast(1) + read else known,
                entries = if (read.hasChildren) entries else emptyList(),
                entriesLoading = read.hasChildren && entries.isEmpty(),
                loading = false,
                error = null,
            )
        }
    }

    private suspend fun showEntries(category: Category) {
        categories.catalog.entries(category.id).collectLatest { r ->
            when (r) {
                is Resource.Loading -> Unit
                is Resource.Ready -> reduce {
                    copy(
                        entries = r.data,
                        entriesLoading = false,
                        selected = selected?.takeIf { it in r.data },
                        error = error.takeUnless { it === entriesError },
                    )
                }
                is Resource.Failed -> {
                    val failure = CategoriesError.of(r.error)
                    entriesError = failure
                    reduce { copy(entriesLoading = false, error = failure) }
                }
            }
        }
    }

    private companion object {
        const val OBSERVE = "observe"
    }
}
