package stapel.listings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import stapel.cache.StapelCache
import stapel.listings.api.ListingsApi
import stapel.listings.favourite.Favourites
import stapel.listings.internal.listingSpec
import stapel.listings.repo.ListingRepository
import stapel.listings.seller.SellerListings
import stapel.listings.seller.SellerSetup
import stapel.session.SessionState
import kotlin.time.Clock

/**
 * The listings library's façade: everything a project wires, built from plain values (`di.listingsModule()` is
 * one way to call it).
 *
 * @param api the generated client. Reading a listing is public; saving one, and the seller's operations, need a
 *   session.
 * @param cache the app's cache.
 * @param sessions who the reader is; what is known about saved listings is forgotten when it changes.
 * @param clock stamps what was read.
 * @param scope the app's scope: a listing being saved outlives the screen it was saved from.
 * @param seller what the seller's side is wired with; by default nothing optional is.
 */
public class StapelListings(
    /** The generated client. */
    public val api: ListingsApi,
    cache: StapelCache,
    internal val sessions: StateFlow<SessionState>,
    internal val clock: Clock,
    scope: CoroutineScope,
    seller: SellerSetup = SellerSetup(),
) {
    /** Which listings the reader saved. */
    public val favourites: Favourites = Favourites(api, sessions, scope) { id -> cache.bind(listingSpec(id)) }

    /** The listings. */
    public val listings: ListingRepository = ListingRepository(api, cache, favourites)

    /** The seller's side: a listing being written, publishing, the seller's own listings. A change made there is read again by a listing's page. */
    public val seller: SellerListings = SellerListings(api, seller) { id -> listings.refresh(id) }
}
