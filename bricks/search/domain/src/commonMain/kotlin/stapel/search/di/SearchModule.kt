package stapel.search.di

import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.mvi.PresenterContext
import stapel.search.StapelSearch
import stapel.search.api.SearchApi
import stapel.search.api.SearchApiClient
import stapel.search.model.SearchQuery
import stapel.search.presentation.FilterDraftPresenter
import stapel.search.presentation.SearchPresenter
import stapel.wire.ApiTransport
import kotlin.time.Clock

/**
 * The search library's Koin module: [SearchApi] on the app's [ApiTransport], [StapelSearch], and the presenters
 * as factories taking a [PresenterContext] ([SearchPresenter] also takes the search to start with, or null).
 * Searching is public; the client's health and reindex operations need a session.
 *
 * Needs `runtimeModule()` and `networkModule()`.
 */
public fun searchModule(): Module = module {
    single<SearchApi> { SearchApiClient(get<ApiTransport>()) }
    single { StapelSearch(get(), get<Clock>()) }
    factory { params -> SearchPresenter(get(), params.get<PresenterContext>(), params.getOrNull<SearchQuery>()) }
    factory { params -> FilterDraftPresenter(get(), params.get<PresenterContext>()) }
}
