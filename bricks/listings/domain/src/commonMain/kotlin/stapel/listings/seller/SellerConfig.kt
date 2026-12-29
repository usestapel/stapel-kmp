package stapel.listings.seller

import stapel.listings.model.ListingStatus
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.wire.MediaPurpose
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Whether a part of the form is asked. */
public enum class FieldRule {
    /** Not asked and not sent. */
    Off,

    /** Asked; publishing does not wait for it. */
    Optional,

    /** Asked; publishing waits for it. */
    Required,
}

/**
 * The photos of a listing.
 *
 * @property max the most photos; 0 asks for none.
 * @property required publishing waits for a photo.
 * @property edit a picked photo may be cropped and drawn on before it is sent, where the app has an editor.
 */
public data class PhotoRules(val max: Int = 10, val required: Boolean = true, val edit: Boolean = true) {
    init {
        require(max >= 0) { "PhotoRules: max must not be negative" }
    }
}

/**
 * What the app offers a seller: every optional part is a switch here, and each is narrowed further by what the
 * deployment allows ([SellerCapabilities]).
 *
 * @property drafts the form is saved as the seller goes and can be opened again; off, nothing reaches the server
 *   before publishing.
 * @property photos the photos.
 * @property assistance a bound [ListingAssistant] may fill the form in.
 * @property price the price; [FieldRule.Required] takes "no price" for an answer.
 * @property place where the listing is. [FieldRule.Required] asks for a point on the map (latitude and longitude),
 *   which only the app's own place control can give: see `ComposeSlots.place`.
 * @property contacts how to reach the seller is settled before publishing (the app's [PublishGate] and slot).
 * @property moves the moves offered in the seller's own listings, of those the server allows for a row.
 * @property delete a listing may be deleted from the seller's own listings.
 * @property currency the currency a price is in.
 * @property photoPurpose what a photo is uploaded as.
 * @property titleMax the longest title.
 * @property descriptionMin the shortest description; 0 for none owed.
 * @property descriptionMax the longest description.
 * @property autosave how long the form rests before it is saved.
 */
public data class SellerConfig(
    val drafts: Boolean = true,
    val photos: PhotoRules = PhotoRules(),
    val assistance: Boolean = true,
    val price: FieldRule = FieldRule.Required,
    val place: FieldRule = FieldRule.Optional,
    val contacts: FieldRule = FieldRule.Off,
    val moves: Set<ListingStatus> = setOf(
        ListingStatus.Draft, ListingStatus.Pending, ListingStatus.Published, ListingStatus.Paused, ListingStatus.Sold, ListingStatus.Archived,
    ),
    val delete: Boolean = true,
    val currency: String = "USD",
    val photoPurpose: MediaPurpose = MediaPurpose.Image,
    val titleMax: Int = 255,
    val descriptionMin: Int = 4,
    val descriptionMax: Int = 500,
    val autosave: Duration = 700.milliseconds,
)

/**
 * What the deployment allows a seller. Every property narrows the app's [SellerConfig]; none widens it.
 *
 * @property drafts drafts are kept.
 * @property maxPhotos the most photos of a listing; null for no limit of the server's.
 * @property photoRequired whether publishing asks for a photo; null when the server does not say.
 * @property assistance filling the form in is offered.
 * @property placeRequired whether publishing asks for a place; null when the server does not say.
 * @property contacts contact options are settled with a listing.
 */
public data class SellerCapabilities(
    val drafts: Boolean = true,
    val maxPhotos: Int? = null,
    val photoRequired: Boolean? = null,
    val assistance: Boolean = true,
    val placeRequired: Boolean? = null,
    val contacts: Boolean = true,
)

/**
 * Where the deployment's [SellerCapabilities] come from. The listings contract has no such read, so the default
 * allows everything the app's config asks for; an app whose backend answers binds its own. Nothing optional is
 * offered before it has answered.
 */
public fun interface SellerCapabilitiesSource {
    /** What the deployment allows. */
    public suspend fun read(): StapelResult<SellerCapabilities, StapelError>

    /** Sources. */
    public companion object {
        /** Allows everything, at once. */
        public val Open: SellerCapabilitiesSource = SellerCapabilitiesSource { StapelResult.Ok(SellerCapabilities()) }
    }
}

/**
 * What a seller is offered here: the app's config narrowed by the deployment and by what the app has wired.
 *
 * @property drafts the form is saved as the seller goes.
 * @property maxPhotos the most photos; 0 when photos are not asked for.
 * @property photoRequired publishing waits for a photo.
 * @property photoEdit a photo may be edited before it is sent.
 * @property assistance the form may be filled in.
 * @property price the price.
 * @property place the place.
 * @property contacts the contact options.
 * @property currency the currency a price is named in.
 */
public data class SellerOffer(
    val drafts: Boolean,
    val maxPhotos: Int,
    val photoRequired: Boolean,
    val photoEdit: Boolean,
    val assistance: Boolean,
    val price: FieldRule,
    val place: FieldRule,
    val contacts: FieldRule,
    val currency: String = "USD",
) {
    /** Whether photos are asked for at all. */
    val photos: Boolean get() = maxPhotos > 0
}

/** The offer [config] makes under [capabilities]; [uploads] and [assistant] say what the app has wired. */
internal fun offerOf(config: SellerConfig, capabilities: SellerCapabilities, uploads: Boolean, assistant: Boolean): SellerOffer {
    val maxPhotos = if (!uploads) 0 else minOf(config.photos.max, capabilities.maxPhotos ?: Int.MAX_VALUE).coerceAtLeast(0)
    return SellerOffer(
        drafts = config.drafts && capabilities.drafts,
        maxPhotos = maxPhotos,
        photoRequired = maxPhotos > 0 && (capabilities.photoRequired ?: config.photos.required),
        photoEdit = config.photos.edit,
        // The assistant is asked about a saved draft: without drafts there is none to ask about.
        assistance = config.assistance && capabilities.assistance && assistant && config.drafts && capabilities.drafts,
        price = config.price,
        place = if (config.place != FieldRule.Off && capabilities.placeRequired == true) FieldRule.Required else config.place,
        contacts = if (capabilities.contacts) config.contacts else FieldRule.Off,
        currency = config.currency,
    )
}
