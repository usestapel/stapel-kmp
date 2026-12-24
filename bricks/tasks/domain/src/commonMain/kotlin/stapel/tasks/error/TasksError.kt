package stapel.tasks.error

import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.Remediation
import stapel.result.StapelError
import stapel.result.TransportFailure
import stapel.result.transportFailureOrNull

/**
 * What went wrong in a tasks call, classified for the presenters and screens. [reason] is the typed part a
 * flow branches on; [cause] keeps the original error for the error-text resolver. Text is never produced
 * in this library.
 */
public data class TasksError(
    /** Classification. */
    val reason: TasksErrorReason,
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

    /** True for the server's answer about access (403, 404): what was read before must leave the screen. */
    val isAccessRefusal: Boolean get() = reason == TasksErrorReason.Forbidden || reason == TasksErrorReason.NotFound

    /** Builders. */
    public companion object {
        /** Classifies [error] (any error a generated tasks operation returns). */
        public fun of(error: StapelError): TasksError = error as? TasksError ?: TasksError(classify(error), error)

        /** A call that was not sent, or an answer that was dropped, because the workspace changed meanwhile. */
        internal fun workspaceChanged(): TasksError =
            TasksError(TasksErrorReason.WorkspaceChanged, TransportFailure.Unexpected("the workspace changed during the call"))

        /** A write that was not sent, because it is not known whose it is or who is signed in now. */
        internal fun accountUnknown(): TasksError = of(TransportFailure.Unauthenticated())
    }
}

/** Typed classification of a [TasksError]. */
public enum class TasksErrorReason {
    /** The server refuses access (403). */
    Forbidden,

    /** The board, card or column is not there for this person (404). */
    NotFound,

    /** No session (401), or a write while the account is not known. Not a refusal: what was loaded stays. */
    SignedOut,

    /** A column with this key exists (`error.409.tasks_column_exists`). */
    ColumnExists,

    /** The deployment could not tell which workspace the call belongs to (`error.503.tasks_scope_unresolved`). */
    WorkspaceUnresolved,

    /** The workspace changed while the call was made; its answer was dropped. */
    WorkspaceChanged,

    /** Too many requests (429). */
    RateLimited,

    /** No answer: offline, timeout, connection failed. Retryable. */
    Network,

    /** The server is busy or failing (5xx). Retryable. */
    Unavailable,

    /** Anything else; [TasksError.cause] carries the code. */
    Other,
}

private fun classify(error: StapelError): TasksErrorReason {
    val failure = error.transportFailureOrNull()
    return when {
        error.code.value == "error.409.tasks_column_exists" -> TasksErrorReason.ColumnExists
        error.code.value == "error.503.tasks_scope_unresolved" -> TasksErrorReason.WorkspaceUnresolved
        failure is TransportFailure.NoResponse -> TasksErrorReason.Network
        failure is TransportFailure.Unauthenticated || error.status == 401 -> TasksErrorReason.SignedOut
        error.status == 403 -> TasksErrorReason.Forbidden
        error.status == 404 -> TasksErrorReason.NotFound
        error.status == 429 -> TasksErrorReason.RateLimited
        (error.status ?: 0) >= 500 -> TasksErrorReason.Unavailable
        else -> TasksErrorReason.Other
    }
}
