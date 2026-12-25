package stapel.gdpr.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the closure screens record when a person acts. No event names an account, a date or a token. */
public object GdprUiEvents : EventCatalog("gdpr") {
    /** The question was opened. */
    public val CloseAsked: StapelEvent = event("gdpr.closure.asked", "The question before closing the account was opened")

    /** The closing was confirmed. */
    public val CloseConfirmed: StapelEvent = event("gdpr.closure.confirmed", "Closing the account was confirmed on the screen")

    /** The person kept the account. */
    public val CloseDeclined: StapelEvent = event("gdpr.closure.declined", "The question before closing the account was left without closing")

    /** The outcome of a closing without an answer was asked for. */
    public val Rechecked: StapelEvent = event("gdpr.closure.rechecked", "The outcome of a closing without an answer was asked for")

    /** Cancelling was asked for. */
    public val CancelRequested: StapelEvent = event("gdpr.closure.cancel_requested", "Cancelling the closure was asked for on the sign-in screen")
}
