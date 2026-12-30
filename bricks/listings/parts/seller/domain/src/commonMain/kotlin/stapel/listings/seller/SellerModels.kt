package stapel.listings.seller

import kotlin.time.Instant
import kotlinx.serialization.json.JsonObject
import stapel.listings.error.ListingsError
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.listings.seller.attributes.AttributeIssue
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeSchema
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.attributes.symbols

/**
 * Where a listing is.
 *
 * @property label the place in words.
 * @property id the place as the app's geography names it.
 * @property latitude the latitude, as decimal text.
 * @property longitude the longitude, as decimal text.
 */
public data class ListingPlace(val label: String, val id: String? = null, val latitude: String? = null, val longitude: String? = null)

/**
 * What a seller wrote into the form.
 *
 * @property title the title.
 * @property description the text.
 * @property categoryId the category, as a listing names it.
 * @property categoryLabel what the category is called, kept with the draft so that it can be shown again.
 * @property price the price as typed.
 * @property noPrice the seller names no price.
 * @property photos the stored photos, in order; the first is the cover.
 * @property place where the listing is.
 * @property answers the answers to the category's fields, by slug.
 * @property currency the currency the price is in, as the listing holds it; null for a listing not created yet,
 *   which gets the app's.
 */
public data class DraftContent(
    val title: String = "",
    val description: String = "",
    val categoryId: String? = null,
    val categoryLabel: String? = null,
    val price: String = "",
    val noPrice: Boolean = false,
    val photos: List<String> = emptyList(),
    val place: ListingPlace? = null,
    val answers: Map<String, AttributeValue> = emptyMap(),
    val currency: String? = null,
)

/** Where a listing stands with the moderators. */
public enum class ModerationState {
    /** Never sent for review. */
    NotSubmitted,

    /** Waiting for a verdict. */
    Pending,

    /** Approved. */
    Approved,

    /** Refused. */
    Rejected,

    /** A moderator is looking at it. */
    NeedsReview,

    /** A state this library does not know. */
    Other,
}

/**
 * A listing as its seller edits it.
 *
 * @property id the listing.
 * @property content what the form holds.
 * @property status where the listing stands.
 * @property moderation where it stands with the moderators.
 * @property stored the answers exactly as the listing holds them, by slug: what a field this library cannot draw
 *   is sent back as.
 * @property updatedAt when the listing last changed, as the server says.
 */
public data class SellerDraft(
    val id: Int,
    val content: DraftContent,
    val status: ListingStatus,
    val moderation: ModerationState,
    val stored: Map<String, JsonObject> = emptyMap(),
    val updatedAt: Instant? = null,
)

/** A part of the form. */
public enum class ComposeField {
    /** The photos. */
    Photos,

    /** The title. */
    Title,

    /** The text. */
    Description,

    /** The category. */
    Category,

    /** A field of the category; [DraftIssue.slug] names it. */
    Attribute,

    /** The price. */
    Price,

    /** The place. */
    Place,

    /** How to reach the seller. */
    Contacts,
}

/**
 * What stands between the form and publishing.
 *
 * @property field the part of the form.
 * @property problem why.
 * @property slug the category's field, for [ComposeField.Attribute].
 * @property bound the limit that was passed.
 */
public data class DraftIssue(val field: ComposeField, val problem: AttributeProblem, val slug: String? = null, val bound: Double? = null)

/** What became of publishing. */
public sealed interface PublishResult {
    /**
     * The server took it.
     *
     * @property id the listing.
     * @property status where it stands now: on the board, waiting for a verdict, or with its verdict already.
     */
    public data class Done(val id: Int, val status: ListingStatus) : PublishResult

    /**
     * The server refused what the form holds.
     *
     * @property issues what it refused, part by part; empty when it did not say.
     * @property error the refusal.
     */
    public data class Refused(val issues: List<DraftIssue>, val error: ListingsError) : PublishResult

    /**
     * It could not be asked, or failed.
     *
     * @property error why.
     */
    public data class Failed(val error: ListingsError) : PublishResult

    /** Nothing was asked: another form of this app wrote the listing since this one read it. */
    public data object Behind : PublishResult
}

/** The seller's own listings, sorted the way the server counts them. */
public enum class MyListingsTab {
    /** On the board or waiting for a verdict. */
    Active,

    /** Drafts and refused ones. */
    Drafts,

    /** Archived, paused, expired and sold. */
    Archived,

    /** Taken down by the moderators. */
    Removed,
    ;

    /** The statuses of this tab. */
    public val statuses: List<ListingStatus>
        get() = when (this) {
            Active -> listOf(ListingStatus.Published, ListingStatus.Pending)
            Drafts -> listOf(ListingStatus.Draft, ListingStatus.Rejected)
            Archived -> listOf(ListingStatus.Archived, ListingStatus.Paused, ListingStatus.Expired, ListingStatus.Sold)
            Removed -> listOf(ListingStatus.Blocked)
        }
}

/**
 * How many listings each tab holds.
 *
 * @property active on the board or waiting.
 * @property drafts drafts and refused ones.
 * @property archived archived, paused, expired and sold.
 * @property removed taken down.
 */
public data class MyCounters(val active: Int = 0, val drafts: Int = 0, val archived: Int = 0, val removed: Int = 0) {
    /** The number of [tab]. */
    public fun of(tab: MyListingsTab): Int = when (tab) {
        MyListingsTab.Active -> active
        MyListingsTab.Drafts -> drafts
        MyListingsTab.Archived -> archived
        MyListingsTab.Removed -> removed
    }
}

/**
 * One of the seller's own listings.
 *
 * @property id the listing.
 * @property title the published title, else the one being written.
 * @property photo the cover.
 * @property price the price.
 * @property status where it stands.
 * @property moderation where it stands with the moderators.
 * @property moves where the seller may move it, as the server says for this row.
 * @property updatedAt when it last changed.
 * @property erasable the app lets its sellers delete listings.
 */
public data class MyListing(
    val id: Int,
    val title: String? = null,
    val photo: String? = null,
    val price: ListingPrice? = null,
    val status: ListingStatus = ListingStatus.Draft,
    val moderation: ModerationState = ModerationState.NotSubmitted,
    val moves: List<ListingStatus> = emptyList(),
    val updatedAt: Instant? = null,
    val erasable: Boolean = true,
) {
    /** Whether it may be deleted: the app lets it, and the listing is not on the board or on its way there, where the server refuses. */
    val deletable: Boolean get() = erasable && status != ListingStatus.Published && status != ListingStatus.Pending

    /** On the board while the moderators look at a change to it. */
    val liveUnderReview: Boolean get() = status == ListingStatus.Published && (moderation == ModerationState.Pending || moderation == ModerationState.NeedsReview)
}

private val PRICE = Regex("\\d{1,10}(\\.\\d{1,2})?")
private val COORDINATE = Regex("-?\\d{1,3}(\\.\\d{1,6})?")

/** The price as the server takes it: a comma for a point and thousands set apart are the seller's habit, not a mistake. */
internal fun DraftContent.priceText(): String {
    val typed = price.trim().replace(',', '.').removeSuffix(".")
    return if (THOUSANDS.matches(typed)) typed.filterNot { it in SPACES } else typed
}

private const val SPACES = " \u00A0\u202F"
private val THOUSANDS = Regex("\\d{1,3}([$SPACES]\\d{3})+(\\.\\d*)?")

/** The longest title and the longest name of a place a draft holds. */
internal const val TEXT_MAX: Int = 255

/** Whether the draft holds a line this long. */
internal fun String.fits(): Boolean = symbols() <= TEXT_MAX

/**
 * What of [content] a draft cannot hold as it is written: a save leaves it out and saves the rest, so the server
 * does not have it until it is put right.
 */
internal fun unsentOf(content: DraftContent, schema: AttributeSchema?): List<DraftIssue> = buildList {
    if (!content.title.trim().fits()) add(DraftIssue(ComposeField.Title, AttributeProblem.Above, bound = TEXT_MAX.toDouble()))
    schema?.unsent(content.answers)?.forEach { add(it.toDraftIssue()) }
    if (!content.noPrice && content.priceText().let { it.isNotEmpty() && !PRICE.matches(it) }) add(DraftIssue(ComposeField.Price, AttributeProblem.Format))
    content.place?.let { place ->
        if (!place.label.fits()) add(DraftIssue(ComposeField.Place, AttributeProblem.Above, bound = TEXT_MAX.toDouble()))
        else if (listOfNotNull(place.latitude, place.longitude).any { !COORDINATE.matches(it) }) add(DraftIssue(ComposeField.Place, AttributeProblem.Format))
    }
}

/**
 * What the form [content] still owes under [offer], in the form's order. [schema] is the form of the picked
 * category, null while it is not known; [contactsAnswered] is what the app's contact step said.
 */
internal fun issuesOf(
    content: DraftContent,
    offer: SellerOffer,
    config: SellerConfig,
    schema: AttributeSchema?,
    contactsAnswered: Boolean,
    photos: Int = content.photos.size,
): List<DraftIssue> = buildList {
    if (offer.photoRequired && photos == 0) add(DraftIssue(ComposeField.Photos, AttributeProblem.Missing))
    if (photos > offer.maxPhotos && offer.photos) add(DraftIssue(ComposeField.Photos, AttributeProblem.Above, bound = offer.maxPhotos.toDouble()))
    val title = content.title.trim().symbols()
    if (title == 0) add(DraftIssue(ComposeField.Title, AttributeProblem.Missing))
    else if (title > config.titleMax) add(DraftIssue(ComposeField.Title, AttributeProblem.Above, bound = config.titleMax.toDouble()))
    val description = content.description.trim().symbols()
    when {
        description == 0 && config.descriptionMin > 0 -> add(DraftIssue(ComposeField.Description, AttributeProblem.Missing))
        description < config.descriptionMin -> add(DraftIssue(ComposeField.Description, AttributeProblem.Below, bound = config.descriptionMin.toDouble()))
        description > config.descriptionMax -> add(DraftIssue(ComposeField.Description, AttributeProblem.Above, bound = config.descriptionMax.toDouble()))
    }
    if (content.categoryId == null) add(DraftIssue(ComposeField.Category, AttributeProblem.Missing))
    schema?.check(content.answers)?.forEach { add(it.toDraftIssue()) }
    if (offer.price != FieldRule.Off && !content.noPrice) {
        val price = content.priceText()
        if (price.isEmpty()) {
            if (offer.price == FieldRule.Required) add(DraftIssue(ComposeField.Price, AttributeProblem.Missing))
        } else if (!PRICE.matches(price)) {
            add(DraftIssue(ComposeField.Price, AttributeProblem.Format))
        }
    }
    if (offer.place != FieldRule.Off) {
        val place = content.place
        val pointed = place?.latitude != null && place.longitude != null
        when {
            place == null || (place.label.isBlank() && !pointed) -> if (offer.place == FieldRule.Required) add(DraftIssue(ComposeField.Place, AttributeProblem.Missing))
            (place.latitude == null) != (place.longitude == null) -> add(DraftIssue(ComposeField.Place, AttributeProblem.Format))
            listOfNotNull(place.latitude, place.longitude).any { !COORDINATE.matches(it) } -> add(DraftIssue(ComposeField.Place, AttributeProblem.Format))
            // A place that is owed is a point on the map, which is what the server asks for: a name alone is not one.
            offer.place == FieldRule.Required && !pointed -> add(DraftIssue(ComposeField.Place, AttributeProblem.Missing))
        }
    }
    if (offer.contacts == FieldRule.Required && !contactsAnswered) add(DraftIssue(ComposeField.Contacts, AttributeProblem.Missing))
}

internal fun AttributeIssue.toDraftIssue(): DraftIssue = DraftIssue(ComposeField.Attribute, problem, slug, bound)
