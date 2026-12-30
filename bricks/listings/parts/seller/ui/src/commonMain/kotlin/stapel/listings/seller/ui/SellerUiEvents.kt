package stapel.listings.seller.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the seller's screens record. Titles, texts, prices, places, answers and photos never leave them. */
public object SellerUiEvents : EventCatalog("listings") {
    /** Signing in was asked for. */
    public val SignInOpened: StapelEvent = event("listings.seller.sign_in.opened", "Signing in was asked for from a seller's screen", "screen" to "compose or mine")

    /** A screen was read again by hand. */
    public val Refreshed: StapelEvent = event("listings.mine.refreshed", "The seller's listings were read again")

    /** A failed read was started again. */
    public val LoadRetried: StapelEvent =
        event("listings.seller.load.retried", "A failed read was started again", "screen" to "compose or mine", "part" to "first, refresh, next, fields, terms or counters")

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

    /** Another form had written the listing, and the seller chose whose text stays. */
    public val ComposeBehindAnswered: StapelEvent =
        event("listings.compose.behind.answered", "The choice between two versions of one listing was made", "answer" to "newer or mine")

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
