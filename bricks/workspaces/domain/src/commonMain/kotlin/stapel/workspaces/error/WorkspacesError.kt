package stapel.workspaces.error

import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.Remediation
import stapel.result.StapelError
import stapel.result.TransportCarrier
import stapel.result.TransportFailure

/**
 * What went wrong with a workspace call, classified for the presenters and screens. [reason] is the typed
 * part a flow branches on; [cause] keeps the original error for the error-text resolver. Text is never
 * produced in this library.
 */
public data class WorkspacesError(
    /** Classification. */
    val reason: WorkspacesErrorReason,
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
        /** Classifies [error] (any error a generated workspaces operation returns). */
        public fun of(error: StapelError): WorkspacesError = error as? WorkspacesError ?: WorkspacesError(classify(error), error)
    }
}

/** Typed classification of a [WorkspacesError]. */
public enum class WorkspacesErrorReason {
    /** There is no such workspace, or the person does not belong to it (`error.404.*`). */
    NotFound,

    /** The server does not allow it (`error.403.*`). */
    NotAllowed,

    /** The plan allows no more of these (`error.402.*`). */
    LimitReached,

    /** What was typed is not acceptable (`error.400.*`, `error.409.*`, `error.422.*`). */
    Invalid,

    /** Too many requests (`error.429.*`). */
    RateLimited,

    /** No answer: offline, timeout, connection failed. Retryable. */
    Network,

    /** The server is busy or failing (5xx). Retryable. */
    Unavailable,

    /** Anything else; [WorkspacesError.cause] carries the code. */
    Other,
}

private fun classify(error: StapelError): WorkspacesErrorReason {
    val failure = (error as? TransportCarrier)?.failure ?: (error as? TransportFailure)
    val code = error.code.value
    return when {
        code.startsWith("error.404.") -> WorkspacesErrorReason.NotFound
        code.startsWith("error.403.") -> WorkspacesErrorReason.NotAllowed
        code.startsWith("error.402.") -> WorkspacesErrorReason.LimitReached
        code.startsWith("error.429.") || failure is TransportFailure.RateLimited -> WorkspacesErrorReason.RateLimited
        INVALID.any(code::startsWith) -> WorkspacesErrorReason.Invalid
        failure is TransportFailure.NoResponse -> WorkspacesErrorReason.Network
        failure is TransportFailure.Unavailable || failure is TransportFailure.ServerFault -> WorkspacesErrorReason.Unavailable
        else -> WorkspacesErrorReason.Other
    }
}

private val INVALID = listOf("error.400.", "error.409.", "error.422.")
