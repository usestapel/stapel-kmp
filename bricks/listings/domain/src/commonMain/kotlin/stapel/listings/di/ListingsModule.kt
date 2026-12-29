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
import stapel.listings.presentation.ComposePresenter
import stapel.listings.presentation.FavouritesPresenter
import stapel.listings.presentation.HeartsPresenter
import stapel.listings.presentation.ListingPresenter
import stapel.listings.presentation.MyListingsPresenter
import stapel.listings.seller.ListingAssistant
import stapel.listings.seller.ListingFieldsSource
import stapel.listings.seller.PublishGate
import stapel.listings.seller.SellerCapabilitiesSource
import stapel.listings.seller.SellerConfig
import stapel.listings.seller.SellerSetup
import stapel.mvi.PresenterContext
import stapel.runtime.IdGenerator
import stapel.session.SessionManager
import stapel.wire.ActiveAccount
import stapel.wire.ApiTransport
import stapel.wire.MediaUploader

/**
 * The listings library's Koin module: [ListingsApi] on the app's [ApiTransport], [StapelListings] (the reader is
 * the [SessionManager]'s), and the presenters as factories taking a [PresenterContext] ([ListingPresenter] also
 * takes the address of the listing, [ComposePresenter] the address of the listing to edit, empty for a new one).
 *
 * Needs `runtimeModule()`, `networkModule()`, `sessionModule()` and a [ManagedStapelCache] binding. Listings are
 * read without a session; saving them, and everything a seller does, needs one.
 *
 * The seller's side takes what the graph has, and offers only that: a [ListingFieldsSource] (the forms of the
 * categories, joined by the app to its catalogue), a [MediaUploader] with the [ActiveAccount] (photos; `cdnModule()`
 * and `sessionModule()`), a [SellerCapabilitiesSource], a [ListingAssistant] and a [PublishGate].
 *
 * @param seller the app's switches for the seller's side.
 */
public fun listingsModule(seller: SellerConfig = SellerConfig()): Module = module {
    single<ListingsApi> { ListingsApiClient(get<ApiTransport>()) }
    requiresSession("stapel-listings")
    single {
        StapelListings(
            get(), get<ManagedStapelCache>(), get<SessionManager>().state, get(), get<CoroutineScope>(StapelQualifiers.AppScope),
            SellerSetup(
                config = seller,
                fields = getOrNull<ListingFieldsSource>(),
                uploader = getOrNull<MediaUploader>(),
                account = getOrNull<ActiveAccount>(),
                ids = getOrNull<IdGenerator>(),
                capabilities = getOrNull<SellerCapabilitiesSource>() ?: SellerCapabilitiesSource.Open,
                assistant = getOrNull<ListingAssistant>(),
                gate = getOrNull<PublishGate>(),
            ),
        )
    }
    factory { (ctx: PresenterContext, address: String) -> ComposePresenter(get(), ctx, address.ifEmpty { null }) }
    factory { (ctx: PresenterContext) -> MyListingsPresenter(get(), ctx) }
    factory { (ctx: PresenterContext, address: String) -> ListingPresenter(get(), ctx, address) }
    factory { (ctx: PresenterContext) -> FavouritesPresenter(get(), ctx) }
    factory { (ctx: PresenterContext) -> HeartsPresenter(get(), ctx) }
}
