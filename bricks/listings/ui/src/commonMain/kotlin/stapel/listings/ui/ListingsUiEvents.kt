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

    /** Signing in was asked for from the favourites. */
    public val SignInOpened: StapelEvent = event("listings.sign_in.opened", "Signing in was asked for from the favourites")

    /** A screen was read again by hand. */
    public val Refreshed: StapelEvent = event("listings.screen.refreshed", "A screen was read again", "screen" to "detail, favorites or mine")

    /** A failed read was started again. */
    public val LoadRetried: StapelEvent =
        event("listings.load.retried", "A failed read was started again", "screen" to "detail, favorites, compose or mine", "part" to "first, refresh, next, fields or counters")

    /** A step of the form was left for another. */
    public val ComposeStepOpened: StapelEvent =
        event("listings.compose.step.opened", "Another step of the form was opened", "step" to "photos, describe, category, details, more or finish", "by" to "next, back or bar")

    /** Photos were asked for. */
    public val ComposePhotosPicked: StapelEvent = event("listings.compose.photos.picked", "The photo picker was opened from the form")

    /** Something was done to a photo of the form. */
    public val ComposePhotoChanged: StapelEvent =
        event("listings.compose.photo.changed", "A photo of the form was moved, edited, retried or removed", "action" to "earlier, later, edit, retry or remove")

    /** Publishing was asked for. */
    public val ComposePublished: StapelEvent = event("listings.compose.publish.pressed", "Publishing a listing was asked for", "live" to "Whether it was out already: true or false")

    /** The seller answered the assistant's notice. */
    public val ComposeAssist: StapelEvent = event("listings.compose.assist.answered", "The assistant was asked again or sent away", "answer" to "again or opt_out")

    /** The form was left. */
    public val ComposeClosed: StapelEvent = event("listings.compose.closed", "The form was left")

    /** Another tab of the seller's listings was opened. */
    public val MineTabOpened: StapelEvent = event("listings.mine.tab.opened", "A tab of the seller's listings was opened", "tab" to "active, drafts, archived or removed")

    /** Something was asked for from the menu of an own listing. */
    public val MineAction: StapelEvent =
        event("listings.mine.action.pressed", "An action of an own listing was asked for", "id" to "The listing", "action" to "view, edit, delete or the status moved to")

    /** A deletion was confirmed or called off. */
    public val MineDeleteAnswered: StapelEvent = event("listings.mine.delete.answered", "The question before a deletion was answered", "id" to "The listing", "answer" to "confirm or cancel")
}
