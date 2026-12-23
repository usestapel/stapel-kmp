package stapel.push.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the offer sheets record (the push rationale is the permissions layer's sheet, recorded there). */
public object PushUiEvents : EventCatalog("push") {
    /** A button of an offer sheet was pressed. */
    public val OfferAnswered: StapelEvent = event(
        "push.offer.answered",
        "A button of an offer sheet was pressed",
        "offer" to "install, install_manual or push (the turn-on sheet)",
        "choice" to "accept, got_it (the install steps read), later or never",
    )
}
