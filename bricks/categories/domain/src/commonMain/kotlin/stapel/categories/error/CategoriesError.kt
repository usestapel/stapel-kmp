package stapel.categories.error

import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.Remediation
import stapel.result.StapelError
import stapel.result.TransportCarrier
import stapel.result.TransportFailure

/**
 * What went wrong in a catalogue read, classified for the presenters and screens. [reason] is the typed
 * part a flow branches on; [cause] keeps the original error for the error-text resolver. Text is never
 * produced in this library.
 */
public data class CategoriesError(
    /** Classification. */
    val reason: CategoriesErrorReason,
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
        /** Classifies [error] (any error a generated categories operation returns). */
        public fun of(error: StapelError): CategoriesError = error as? CategoriesError ?: CategoriesError(classify(error), error)
    }
}

/** Typed classification of a [CategoriesError]. */
public enum class CategoriesErrorReason {
    /** No category at this address (`error.404.*`). */
    NotFound,

    /** Too many requests (`error.429.*`). */
    RateLimited,

    /** No answer: offline, timeout, connection failed. Retryable. */
    Network,

    /** The server is busy or failing (5xx). Retryable. */
    Unavailable,

    /** Anything else; [CategoriesError.cause] carries the code. */
    Other,
}

private fun classify(error: StapelError): CategoriesErrorReason {
    val failure = (error as? TransportCarrier)?.failure ?: (error as? TransportFailure)
    val code = error.code.value
    return when {
        code.startsWith("error.404.") -> CategoriesErrorReason.NotFound
        code.startsWith("error.429.") || failure is TransportFailure.RateLimited -> CategoriesErrorReason.RateLimited
        failure is TransportFailure.NoResponse -> CategoriesErrorReason.Network
        failure is TransportFailure.Unavailable || failure is TransportFailure.ServerFault -> CategoriesErrorReason.Unavailable
        else -> CategoriesErrorReason.Other
    }
}
