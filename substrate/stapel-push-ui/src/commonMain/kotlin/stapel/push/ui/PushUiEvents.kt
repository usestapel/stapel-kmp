package stapel.push.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the install sheet records (the push sheet is the permissions layer's, recorded there). */
public object PushUiEvents : EventCatalog("push") {
    /** A button of the install sheet was pressed. */
    public val OfferAnswered: StapelEvent = event(
        "push.offer.answered",
        "A button of the install sheet was pressed",
        "offer" to "install or install_manual",
        "choice" to "accept, later or never",
    )
}
