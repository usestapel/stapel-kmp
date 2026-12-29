package stapel.listings.di

import kotlinx.coroutines.CoroutineScope
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.cache.ManagedStapelCache
import stapel.di.StapelQualifiers
import stapel.di.requiresSession
import stapel.listings.StapelListings
import stapel.listings.api.ListingsApi
import stapel.listings.api.ListingsApiClient
import stapel.listings.presentation.FavouritesPresenter
import stapel.listings.presentation.HeartsPresenter
import stapel.listings.presentation.ListingPresenter
import stapel.mvi.PresenterContext
import stapel.session.SessionManager
import stapel.wire.ApiTransport

/**
 * The listings library's Koin module: [ListingsApi] on the app's [ApiTransport], [StapelListings] (the reader is
 * the [SessionManager]'s), and the presenters as factories taking a [PresenterContext] ([ListingPresenter] also
 * takes the address of the listing).
 *
 * Needs `runtimeModule()`, `networkModule()`, `sessionModule()` and a [ManagedStapelCache] binding. Listings are
 * read without a session; saving them needs one.
 */
public fun listingsModule(): Module = module {
    single<ListingsApi> { ListingsApiClient(get<ApiTransport>()) }
    requiresSession("stapel-listings")
    single { StapelListings(get(), get<ManagedStapelCache>(), get<SessionManager>().state, get(), get<CoroutineScope>(StapelQualifiers.AppScope)) }
    factory { (ctx: PresenterContext, address: String) -> ListingPresenter(get(), ctx, address) }
    factory { (ctx: PresenterContext) -> FavouritesPresenter(get(), ctx) }
    factory { (ctx: PresenterContext) -> HeartsPresenter(get(), ctx) }
}
