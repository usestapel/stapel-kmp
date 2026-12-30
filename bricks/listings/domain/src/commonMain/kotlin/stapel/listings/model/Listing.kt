package stapel.listings.model

import kotlin.time.Instant

/**
 * Where a listing stands. A reader is only ever given a published one; every other status reaches its owner
 * (and staff) alone.
 */
public enum class ListingStatus {
    /** Not sent to publication yet. */
    Draft,

    /** Awaiting moderation. */
    Pending,

    /** On the board. */
    Published,

    /** Taken off the board by its owner, for a while. */
    Paused,

    /** Its time on the board ran out. */
    Expired,

    /** Sold. */
    Sold,

    /** Turned down by moderation. */
    Rejected,

    /** Taken down by moderation. */
    Blocked,

    /** Archived. */
    Archived,

    /** A status this library does not know, or none; never read as "unavailable". */
    Other,
    ;

    /** False when the listing is known not to be on the board. */
    public val onBoard: Boolean get() = this == Published || this == Other
}

/** Why there is no listing to show at an address. */
public enum class ListingAbsence {
    /** Its owner, or the operator, deleted it. */
    Removed,

    /** It exists and is not on the board: archived, sold, expired or taken down; which of them is not said. */
    Withdrawn,

    /** There is none here, or nothing more could be learned about it. */
    Unknown,
}

/**
 * An amount of money, exactly as the server wrote it.
 *
 * @property amount a plain decimal number (`1250.50`).
 * @property currency the currency code, null when nobody named one.
 */
public data class ListingPrice(val amount: String, val currency: String? = null)

/**
 * A text of the catalogue.
 *
 * @property text what the server sent; a translation key when [isKey].
 * @property isKey whether to look [text] up in the app's strings.
 * @property fallback what to show when nobody translated the key; null for the key itself.
 */
public data class ListingText(val text: String, val isKey: Boolean, val fallback: String? = null)

/**
 * A listing as a list shows it. A host fills it from its own rows with [ListingCard.of].
 *
 * @property id the listing's id.
 * @property title the title, null when the listing has none.
 * @property price the price, null when it is not specified: never shown as zero.
 * @property photo the reference of the first photo, null without photos.
 * @property place where it is offered, as text.
 * @property date the date to show, null to show none.
 * @property status where the listing stands.
 * @property favourite whether the reader saved it; null when the source of this card did not say.
 * @property facts what the listing is in a few words ("Used", "Oval"), the telling ones first; empty for none.
 * @property photoCount how many photos it has; 0 when the source of this card does not say.
 */
public data class ListingCard(
    val id: Int,
    val title: String? = null,
    val price: ListingPrice? = null,
    val photo: String? = null,
    val place: String? = null,
    val date: Instant? = null,
    val status: ListingStatus = ListingStatus.Published,
    val favourite: Boolean? = null,
    val facts: List<String> = emptyList(),
    val photoCount: Int = 0,
) {
    /** Builds cards from a host's rows. */
    public companion object {
        /**
         * A card from the loose values of a search hit or another list. Blank texts count as absent, and a
         * [price] that is not a number is left out.
         *
         * @param id the listing's id as text.
         * @return null when [id] is not the id of a listing.
         */
        public fun of(
            id: String,
            title: String? = null,
            price: String? = null,
            currency: String? = null,
            photo: String? = null,
            place: String? = null,
            date: Instant? = null,
            favourite: Boolean? = null,
            facts: List<String> = emptyList(),
            photoCount: Int = 0,
        ): ListingCard? = listingId(id)?.let {
            ListingCard(
                id = it,
                title = title?.trim()?.ifEmpty { null },
                price = price?.trim()?.takeIf(PLAIN_AMOUNT::matches)?.let { amount -> ListingPrice(amount, currency?.trim()?.ifEmpty { null }) },
                photo = photo?.ifBlank { null },
                place = place?.trim()?.ifEmpty { null },
                date = date,
                favourite = favourite,
                facts = facts.map { fact -> fact.trim() }.filter { fact -> fact.isNotEmpty() }.distinct(),
                photoCount = photoCount,
            )
        }
    }
}

/**
 * One listing in full.
 *
 * @property id the listing's id.
 * @property sellerId the account that offers it.
 * @property categoryId the category it is filed under, null when none; its name and path are the catalogue's.
 * @property title the title, null when the listing has none.
 * @property description the seller's text, null when there is none.
 * @property price the price, null when it is not specified.
 * @property photos the references of the photos, in the seller's order.
 * @property place where it is offered, as text.
 * @property parameters the filled-in parameters, in the catalogue's order.
 * @property status where the listing stands.
 * @property inStock false when the seller counts the stock and it ran out.
 * @property publishedAt when it was put on the board, null when it never was.
 * @property expiresAt until when it stays there, null when nothing limits it.
 * @property viewCount how many people opened it.
 * @property favourite whether the reader saved it; null when nobody is signed in.
 */
public data class Listing(
    val id: Int,
    val sellerId: String,
    val categoryId: String? = null,
    val title: String? = null,
    val description: String? = null,
    val price: ListingPrice? = null,
    val photos: List<String> = emptyList(),
    val place: String? = null,
    val parameters: List<ListingParameter> = emptyList(),
    val status: ListingStatus = ListingStatus.Published,
    val inStock: Boolean = true,
    val publishedAt: Instant? = null,
    val expiresAt: Instant? = null,
    val viewCount: Int = 0,
    val favourite: Boolean? = null,
)

/** The listing id [text] spells, or null: an address can say anything. */
public fun listingId(text: String): Int? = text.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it > 0 }

private val PLAIN_AMOUNT = Regex("-?[0-9]+(\\.[0-9]+)?")
