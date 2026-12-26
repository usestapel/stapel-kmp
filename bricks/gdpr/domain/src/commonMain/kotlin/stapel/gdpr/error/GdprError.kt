package stapel.gdpr.error

import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.Remediation
import stapel.result.StapelError
import stapel.result.TransportCarrier
import stapel.result.TransportFailure
import stapel.result.isTransient

/**
 * What went wrong with a gdpr call, classified for the presenters and screens. [reason] is the typed part a flow
 * branches on; [cause] keeps the original error for the error-text resolver. Text is never produced in this library.
 */
public data class GdprError(
    /** Classification. */
    val reason: GdprErrorReason,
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
        /** Classifies [error] (any error a gdpr operation returns). */
        public fun of(error: StapelError): GdprError = error as? GdprError ?: GdprError(classify(error), error)
    }
}

/** Typed classification of a [GdprError]. */
public enum class GdprErrorReason {
    /** `error.409.gdpr.closure_already_pending`. */
    ClosureAlreadyPending,

    /** `error.409.gdpr.legal_hold`. */
    LegalHold,

    /** `error.404.gdpr.no_active_closure`. */
    NoActiveClosure,

    /** `error.401.gdpr.closure_token_expired`, `error.403.gdpr.account_closed`: the time to cancel is over. */
    ClosureOver,

    /** `error.401.gdpr.closure_token_invalid`, `error.403.gdpr.closure_token_scope`: this token cancels nothing. */
    TokenRefused,

    /** The call was not made as anybody: the session is over. */
    Unauthenticated,

    /** Too many requests (`error.429.*`). */
    RateLimited,

    /** The device is offline; nothing was sent. */
    Offline,

    /** No answer: timeout, connection failed. The request may have arrived. */
    Network,

    /** The server says it cannot do it now (`error.503.gdpr.closure_unavailable`). */
    ClosureUnavailable,

    /** The server or something before it is busy or failing (5xx, 408). The request may have been carried out. */
    Unavailable,

    /** Anything else; [GdprError.cause] carries the code. */
    Other,
}

private fun classify(error: StapelError): GdprErrorReason {
    val failure = (error as? TransportCarrier)?.failure ?: (error as? TransportFailure)
    BY_CODE[error.code.value]?.let { return it }
    return when {
        failure is TransportFailure.Unauthenticated -> GdprErrorReason.Unauthenticated
        failure is TransportFailure.RateLimited || error.code.value.startsWith("error.429.") -> GdprErrorReason.RateLimited
        failure is TransportFailure.Offline -> GdprErrorReason.Offline
        failure is TransportFailure.NoResponse -> GdprErrorReason.Network
        (error.status ?: 0) in 500..599 || error.isTransient -> GdprErrorReason.Unavailable
        else -> GdprErrorReason.Other
    }
}

internal val BY_CODE: Map<String, GdprErrorReason> = mapOf(
    "error.409.gdpr.closure_already_pending" to GdprErrorReason.ClosureAlreadyPending,
    "error.409.gdpr.legal_hold" to GdprErrorReason.LegalHold,
    "error.404.gdpr.no_active_closure" to GdprErrorReason.NoActiveClosure,
    "error.401.gdpr.closure_token_expired" to GdprErrorReason.ClosureOver,
    "error.403.gdpr.account_closed" to GdprErrorReason.ClosureOver,
    "error.401.gdpr.closure_token_invalid" to GdprErrorReason.TokenRefused,
    "error.403.gdpr.closure_token_scope" to GdprErrorReason.TokenRefused,
    "error.503.gdpr.closure_unavailable" to GdprErrorReason.ClosureUnavailable,
)
