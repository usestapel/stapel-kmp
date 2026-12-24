package stapel.search.error

import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.Remediation
import stapel.result.StapelError
import stapel.result.TransportCarrier
import stapel.result.TransportFailure

/**
 * What went wrong in a search, classified for the presenters and screens. [reason] is the typed
 * part a flow branches on; [cause] keeps the original error for the error-text resolver. Text is never
 * produced in this library.
 */
public data class SearchError(
    /** Classification. */
    val reason: SearchErrorReason,
    /** The underlying error. */
    val cause: StapelError,
) : StapelError {
    /** The cause's code. */
    override val code: ErrorCode get() = cause.code

    /** HTTP status, null for transport failures. */
    override val status: Int? get() = cause.status

    /** The server's params. */
    override val params: ErrorParams get() = cause.params

    /** What the user can do. */
    override val remediation: Remediation get() = cause.remediation

    /** The server's envelope, when there was one. */
    override val envelope: ErrorEnvelope? get() = cause.envelope

    /** Builders. */
    public companion object {
        /** Classifies [error] (any error a generated search operation returns). */
        public fun of(error: StapelError): SearchError = error as? SearchError ?: SearchError(classify(error), error)
    }
}

/** Typed classification of a [SearchError]. */
public enum class SearchErrorReason {
    /** The position belongs to another answer (`error.400.search_bad_cursor`): the search starts over. */
    BadCursor,

    /** Deeper than the search pages (`error.400.search_window_exceeded`): there is more, but only a narrower search reaches it. */
    WindowExceeded,

    /** No such category (`error.400.search_unknown_category`). */
    UnknownCategory,

    /** The search itself was refused (any other `error.400.*`); asking again changes nothing. */
    Refused,

    /** Too many requests (`error.429.*`). */
    RateLimited,

    /** No answer: offline, timeout, connection failed. Retryable. */
    Network,

    /** The server is busy or failing (5xx). Retryable. */
    Unavailable,

    /** Anything else; [SearchError.cause] carries the code. */
    Other,
}

private fun classify(error: StapelError): SearchErrorReason {
    val failure = (error as? TransportCarrier)?.failure ?: (error as? TransportFailure)
    val code = error.code.value
    return when {
        code == "error.400.search_bad_cursor" -> SearchErrorReason.BadCursor
        code == "error.400.search_window_exceeded" -> SearchErrorReason.WindowExceeded
        code == "error.400.search_unknown_category" -> SearchErrorReason.UnknownCategory
        code.startsWith("error.400.") -> SearchErrorReason.Refused
        code.startsWith("error.429.") || failure is TransportFailure.RateLimited -> SearchErrorReason.RateLimited
        failure is TransportFailure.NoResponse -> SearchErrorReason.Network
        code.startsWith("error.503.") || failure is TransportFailure.Unavailable || failure is TransportFailure.ServerFault -> SearchErrorReason.Unavailable
        else -> SearchErrorReason.Other
    }
}
