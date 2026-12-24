package stapel.categories.di

import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.cache.ManagedStapelCache
import stapel.categories.StapelCategories
import stapel.categories.api.CategoriesApi
import stapel.categories.api.CategoriesApiClient
import stapel.categories.model.CategoryShelf
import stapel.categories.presentation.CategoryPresenter
import stapel.categories.presentation.ShelfPresenter
import stapel.mvi.PresenterContext
import stapel.wire.ApiTransport

/**
 * The categories library's Koin module: [CategoriesApi] on the app's [ApiTransport], [StapelCategories],
 * and the presenters as factories taking a [PresenterContext] ([ShelfPresenter] also takes the shelf,
 * [CategoryPresenter] the slug). The catalogue reads are public; the client's staff and service operations
 * need a session.
 *
 * Needs `runtimeModule()`, `networkModule()` and a [ManagedStapelCache] binding.
 */
public fun categoriesModule(): Module = module {
    single<CategoriesApi> { CategoriesApiClient(get<ApiTransport>()) }
    single { StapelCategories(get(), get<ManagedStapelCache>()) }
    factory { (ctx: PresenterContext, shelf: CategoryShelf) -> ShelfPresenter(get(), ctx, shelf) }
    factory { (ctx: PresenterContext, slug: String) -> CategoryPresenter(get(), ctx, slug) }
}
