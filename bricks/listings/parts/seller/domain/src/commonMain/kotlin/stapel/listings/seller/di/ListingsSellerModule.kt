package stapel.listings.seller.di

import kotlinx.coroutines.CoroutineScope
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.di.StapelQualifiers
import stapel.di.requiresSession
import stapel.listings.StapelListings
import stapel.listings.seller.ListingAssistant
import stapel.listings.seller.ListingFieldsSource
import stapel.listings.seller.ListingTermsSource
import stapel.listings.seller.PublishGate
import stapel.listings.seller.SellerCapabilitiesSource
import stapel.listings.seller.SellerConfig
import stapel.listings.seller.SellerListings
import stapel.listings.seller.SellerSetup
import stapel.listings.seller.presentation.ComposePresenter
import stapel.listings.seller.presentation.MyListingsPresenter
import stapel.mvi.PresenterContext
import stapel.runtime.IdGenerator
import stapel.session.SessionManager
import stapel.wire.ActiveAccount
import stapel.wire.MediaUploader

/**
 * The seller's side of the listings as a Koin module, added next to `listingsModule()`, whose [StapelListings] it is
 * built on: [SellerListings], and the presenters as factories taking a [PresenterContext] ([ComposePresenter] also
 * takes the address of the listing to edit, empty for a new one). Everything a seller does needs a session.
 *
 * It takes what the graph has, and offers only that: a [ListingFieldsSource] (the forms of the categories, joined by
 * the app to its catalogue), a [MediaUploader] with the [ActiveAccount] (photos; `cdnModule()` and `sessionModule()`),
 * a [SellerCapabilitiesSource], a [ListingAssistant], a [PublishGate] and a [ListingTermsSource] (the vocabularies some
 * fields are answered from).
 *
 * @param config the app's switches.
 */
public fun listingsSellerModule(config: SellerConfig = SellerConfig()): Module = module {
    requiresSession("stapel-listings-seller")
    single {
        SellerListings(
            get<StapelListings>(), get<SessionManager>().state, get(), get<CoroutineScope>(StapelQualifiers.AppScope),
            SellerSetup(
                config = config,
                fields = getOrNull<ListingFieldsSource>(),
                uploader = getOrNull<MediaUploader>(),
                account = getOrNull<ActiveAccount>(),
                ids = getOrNull<IdGenerator>(),
                capabilities = getOrNull<SellerCapabilitiesSource>() ?: SellerCapabilitiesSource.Open,
                assistant = getOrNull<ListingAssistant>(),
                gate = getOrNull<PublishGate>(),
                terms = getOrNull<ListingTermsSource>(),
            ),
        )
    }
    factory { (ctx: PresenterContext, address: String) -> ComposePresenter(get(), ctx, address.ifEmpty { null }) }
    factory { (ctx: PresenterContext) -> MyListingsPresenter(get(), ctx) }
}
