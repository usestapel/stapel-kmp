package stapel.listings.error

import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.Remediation
import stapel.result.StapelError
import stapel.result.TransportCarrier
import stapel.result.TransportFailure

/**
 * What went wrong in a listings call, classified for the presenters and screens. [reason] is the typed
 * part a flow branches on; [cause] keeps the original error for the error-text resolver. Text is never
 * produced in this library.
 */
public data class ListingsError(
    /** Classification. */
    val reason: ListingsErrorReason,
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
        /** Classifies [error] (any error a generated listings operation returns). */
        public fun of(error: StapelError): ListingsError = error as? ListingsError ?: ListingsError(classify(error), error)
    }
}

/** Typed classification of a [ListingsError]. */
public enum class ListingsErrorReason {
    /** No listing at this address, or none this reader may see (`error.404.*`). */
    NotFound,

    /** Only somebody signed in may do this (`error.401.*`). */
    SignInRequired,

    /** Too many requests (`error.429.*`). */
    RateLimited,

    /** No answer: offline, timeout, connection failed. Retryable. */
    Network,

    /** The server is busy or failing (5xx). Retryable. */
    Unavailable,

    /** Anything else; [ListingsError.cause] carries the code. */
    Other,
}

private fun classify(error: StapelError): ListingsErrorReason {
    val failure = (error as? TransportCarrier)?.failure ?: (error as? TransportFailure)
    val code = error.code.value
    return when {
        code.startsWith("error.404.") -> ListingsErrorReason.NotFound
        code.startsWith("error.401.") || failure is TransportFailure.Unauthenticated -> ListingsErrorReason.SignInRequired
        code.startsWith("error.429.") || failure is TransportFailure.RateLimited -> ListingsErrorReason.RateLimited
        failure is TransportFailure.NoResponse -> ListingsErrorReason.Network
        failure is TransportFailure.Unavailable || failure is TransportFailure.ServerFault -> ListingsErrorReason.Unavailable
        else -> ListingsErrorReason.Other
    }
}
