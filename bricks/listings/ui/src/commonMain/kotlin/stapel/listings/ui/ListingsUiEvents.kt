package stapel.listings.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the listing screens record when a person acts. No text of a listing is ever recorded. */
public object ListingsUiEvents : EventCatalog("listings") {
    /** A card was opened. */
    public val CardOpened: StapelEvent = event("listings.card.opened", "A listing's card was opened", "id" to "The listing")

    /** A listing was saved, or taken out of the saved ones. */
    public val FavouriteToggled: StapelEvent =
        event("listings.favourite.toggled", "A heart was pressed", "id" to "The listing", "saved" to "What was asked for: true or false")

    /** The gallery settled on another photo. */
    public val PhotoTurned: StapelEvent = event(
        "listings.photo.turned", "The gallery settled on another photo",
        "index" to "The photo, from 0", "count" to "How many there are", "in" to "page or viewer",
    )

    /** The photos were opened full size. */
    public val PhotosOpened: StapelEvent = event("listings.photos.opened", "The photos were opened full size", "index" to "The photo, from 0")

    /** A step of the path to the category was opened. */
    public val CategoryOpened: StapelEvent = event("listings.category.opened", "A category was opened from a listing", "id" to "The category")

    /** The listing is to be shared. */
    public val Shared: StapelEvent = event("listings.share.pressed", "Sharing a listing was asked for", "id" to "The listing")

    /** The listing is to be reported. */
    public val Reported: StapelEvent = event("listings.report.pressed", "Reporting a listing was asked for", "id" to "The listing")

    /** All the parameters are to be seen. */
    public val ParametersUnfolded: StapelEvent = event("listings.parameters.unfolded", "All parameters of a listing were asked for", "id" to "The listing")

    /** Signing in was asked for from the favourites. */
    public val SignInOpened: StapelEvent = event("listings.sign_in.opened", "Signing in was asked for from the favourites")

    /** A screen was read again by hand. */
    public val Refreshed: StapelEvent = event("listings.screen.refreshed", "A screen was read again", "screen" to "detail or favorites")

    /** A failed read was started again. */
    public val LoadRetried: StapelEvent =
        event("listings.load.retried", "A failed read was started again", "screen" to "detail or favorites", "part" to "first, refresh or next")
}
