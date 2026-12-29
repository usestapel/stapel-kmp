package stapel.listings.internal

import stapel.cache.Persistence
import stapel.cache.QuerySpec
import stapel.cache.ReadPolicy
import stapel.listings.api.ListingsContract
import stapel.listings.api.ListingsKeys
import stapel.listings.api.model.ListingDetail
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/**
 * How a listing is kept: per account (`contracts/listings/cache.json`), because the row says what this reader
 * saved and shows its owner more than a stranger. Of the account whatever the workspace (`local`): a listing and
 * what was saved belong to the person, as the marks of `Favourites` do. A held listing is shown at once and read again unless it was
 * read seconds ago: a price that changed matters, a second look at the same page does not.
 */
internal fun listingSpec(id: Int): QuerySpec<ListingDetail> = QuerySpec(
    ListingsKeys.getListings(id), ListingDetail.serializer(), ListingsContract.SCHEMA_SHA256,
    ReadPolicy.StaleWhileRevalidate(freshFor = 30.seconds, retainFor = 7.days), Persistence.Durable, local = true,
)
