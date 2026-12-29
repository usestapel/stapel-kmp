package stapel.listings.internal

import stapel.listings.api.model.ListingDetail
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.api.model.ListingStatusPublic
import stapel.listings.api.model.ListingStatusResponse
import stapel.listings.model.Listing
import stapel.listings.model.ListingAbsence
import stapel.listings.model.ListingCard
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.wire.Decimal
import stapel.listings.api.model.ListingCard as ListingCardDto
import stapel.listings.api.model.ListingStatus as OwnerStatusDto

/** The wire status as the domain's. */
internal fun ListingStatusEnum?.toDomain(): ListingStatus = when (this) {
    ListingStatusEnum.Draft -> ListingStatus.Draft
    ListingStatusEnum.Pending -> ListingStatus.Pending
    ListingStatusEnum.Published -> ListingStatus.Published
    ListingStatusEnum.Paused -> ListingStatus.Paused
    ListingStatusEnum.Expired -> ListingStatus.Expired
    ListingStatusEnum.Sold -> ListingStatus.Sold
    ListingStatusEnum.Rejected -> ListingStatus.Rejected
    ListingStatusEnum.Blocked -> ListingStatus.Blocked
    ListingStatusEnum.Archived -> ListingStatus.Archived
    is ListingStatusEnum.Unknown, null -> ListingStatus.Other
}

private fun price(amount: Decimal?, currency: String?): ListingPrice? = amount?.let { ListingPrice(it.text, currency?.ifBlank { null }) }

/** The wire listing as the domain's. */
internal fun ListingDetail.toDomain(): Listing = Listing(
    id = id,
    sellerId = owner,
    categoryId = categoryId?.ifBlank { null },
    title = title?.trim()?.ifEmpty { null },
    description = description?.trim()?.ifEmpty { null },
    price = price(price, currency),
    photos = images.orEmpty().filter { it.isNotBlank() },
    place = locationLabel?.trim()?.ifEmpty { null },
    parameters = parameters(features),
    status = status.toDomain(),
    inStock = stock.inStock,
    publishedAt = publishedAt,
    expiresAt = expiresAt,
    viewCount = viewCount,
    favourite = isFavorited,
)

/** The wire card as the domain's. */
internal fun ListingCardDto.toDomain(): ListingCard = ListingCard(
    id = id,
    title = title?.trim()?.ifEmpty { null },
    price = price(price, currency),
    photo = images.orEmpty().firstOrNull { it.isNotBlank() },
    place = locationLabel?.trim()?.ifEmpty { null },
    status = status.toDomain(),
    favourite = isFavorited,
)

/** What the status of a listing that cannot be read says about its absence. */
internal fun ListingStatusResponse.toAbsence(): ListingAbsence = when (this) {
    is ListingStatusPublic -> if (isDeleted) ListingAbsence.Removed else ListingAbsence.Withdrawn
    is OwnerStatusDto -> if (isDeleted) ListingAbsence.Removed else ListingAbsence.Withdrawn
    is ListingStatusResponse.Unknown -> ListingAbsence.Unknown
}
