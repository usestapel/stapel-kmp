package stapel.listings.repo

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.transformWhile
import stapel.cache.StapelCache
import stapel.listings.api.ListingsApi
import stapel.listings.api.model.ListListingsMyFavoritesDirection
import stapel.listings.error.ListingsError
import stapel.listings.error.ListingsErrorReason
import stapel.listings.favourite.Favourites
import stapel.listings.internal.listingSpec
import stapel.listings.internal.toAbsence
import stapel.listings.internal.toDomain
import stapel.listings.model.Listing
import stapel.listings.model.ListingAbsence
import stapel.listings.model.ListingCard
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.map
import stapel.result.mapError
import stapel.result.onOk
import stapel.result.state.Resource
import stapel.result.state.map
import stapel.wire.KeyPattern
import stapel.wire.Page
import stapel.wire.PageCursor

/**
 * Reads listings: one by id, and the reader's saved ones page by page. What a read says about saved listings goes
 * into [Favourites].
 */
public class ListingRepository internal constructor(
    private val api: ListingsApi,
    private val cache: StapelCache,
    private val favourites: Favourites,
) {
    /** Listings asked for again that the cache does not hold. */
    private val asked = MutableSharedFlow<Int>(extraBufferCapacity = 16)

    /**
     * The listing [id]: the held one at once, then the server's. A listing the server no longer gives is dropped
     * from the cache and fails with a `NotFound` reason; any other failed refresh keeps the held one.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    public fun listing(id: Int): Flow<Resource<Listing>> = flow {
        var held: Resource.Ready<Listing>? = null
        emitAll(
            asked.filter { it == id }.map { true }.onStart { emit(false) }.transformLatest { again ->
                // Asked for again: what was read before stays until the answer. A second wait means another reader.
                var waits = 0
                observed(id).collect { r ->
                    if (r is Resource.Loading) waits++
                    val shown = held.takeIf { again && waits <= 1 }?.over(r) ?: r
                    held = shown as? Resource.Ready
                    emit(shown)
                }
            },
        )
    }

    /** This listing with what became of reading it again; null when [r] speaks for itself. */
    private fun Resource.Ready<Listing>.over(r: Resource<Listing>): Resource<Listing>? = when (r) {
        is Resource.Loading -> Resource.Ready(data, freshness.copy(refreshing = true, refreshError = null))
        is Resource.Ready -> null
        is Resource.Failed ->
            if (ListingsError.of(r.error).reason == ListingsErrorReason.NotFound) null
            else Resource.Ready(data, freshness.copy(refreshing = false, refreshError = r.error))
    }

    private fun observed(id: Int): Flow<Resource<Listing>> = flow {
        val spec = listingSpec(id)
        while (true) {
            val reader = favourites.settledReader()
            var gone: StapelError? = null
            emitAll(
                cache.observe(spec) {
                    val since = favourites.readStarts()
                    api.getListings(id).also { r -> if (r is StapelResult.Ok) favourites.learn(mapOf(id to r.value.isFavorited), since) }
                }.transformWhile { r ->
                    gone = (r as? Resource.Ready)?.freshness?.refreshError?.takeIf { ListingsError.of(it).reason == ListingsErrorReason.NotFound }
                    if (gone == null) emit(r.map { it.toDomain() })
                    gone == null
                },
            )
            val error = gone ?: return@flow
            // Dropped after this observation has ended: a row that goes away while it is observed is read again at once.
            cache.remove(KeyPattern.exact(spec.key))
            emit(Resource.Failed(error))
            // Another reader may be given it: its owner, for one.
            favourites.readerOtherThan(reader)
        }
    }

    /** Asks for the listing [id] again; whoever observes [listing] gets the answer. */
    public suspend fun refresh(id: Int) {
        // Without an account nothing is held, so there is nothing to mark stale: the observers read again themselves.
        if (cache.invalidate(KeyPattern.exact(listingSpec(id).key)) == 0) asked.emit(id)
    }

    /** Why the listing [id] cannot be read; [ListingAbsence.Unknown] when that cannot be learned either. */
    public suspend fun absence(id: Int): ListingAbsence = when (val r = api.getListingsStatus(id)) {
        is StapelResult.Ok -> r.value.toAbsence()
        is StapelResult.Err -> ListingAbsence.Unknown
    }

    /** One page of the listings the reader saved. Needs a session. */
    public suspend fun saved(cursor: PageCursor? = null): StapelResult<Page<ListingCard>, ListingsError> {
        val since = favourites.readStarts()
        return api.listListingsMyFavorites(
            limit = PAGE,
            anchor = cursor?.text,
            direction = if (cursor == null) null else ListListingsMyFavoritesDirection.of("next"),
        ).onOk { page -> favourites.learn(page.items.associate { it.id to it.isFavorited }, since) }
            .mapError { ListingsError.of(it) }
            .map { page -> Cards(page.items.map { it.toDomain() }, page.nextCursor, page.prevCursor) }
    }

    // The contract's `count` is the size of the page, so no total is known.
    private class Cards(override val items: List<ListingCard>, override val nextCursor: PageCursor?, override val prevCursor: PageCursor?) : Page<ListingCard> {
        override val total: Int? get() = null
    }

    private companion object {
        const val PAGE = 24
    }
}
