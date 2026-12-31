package stapel.gdpr.internal

import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import stapel.gdpr.ClosureAddress
import stapel.gdpr.ClosureAddresses
import stapel.gdpr.api.GdprOperations
import stapel.gdpr.error.GdprError
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.wire.ApiTransport
import stapel.wire.AuthRequirement
import stapel.wire.CallAccount
import stapel.wire.OperationCall
import stapel.wire.OperationSpec
import kotlin.time.Instant

/**
 * The contract's `ClosureStatusDTO`, read leniently: the token comes once, and an answer that lacks another field
 * must not cost it. Unlike the generated model it never prints the token.
 */
@Serializable
internal class ClosureAnswer(
    @SerialName("status") val status: String? = null,
    @SerialName("grace_ends_at") private val graceEndsAtText: String? = null,
    @SerialName("can_cancel") val canCancel: Boolean? = null,
    @SerialName("closure_token") val token: String? = null,
) {
    val graceEndsAt: Instant? get() = graceEndsAtText?.let(Instant::parseOrNull)

    /** Requested, and not cancelled since. */
    val running: Boolean get() = status == GRACE || over

    val cancelled: Boolean get() = status == CANCELLED

    /** Running, and past the point where it can be cancelled. */
    val over: Boolean get() = status == DELETING || status == DELETED

    override fun toString(): String = "ClosureAnswer($status)"

    companion object {
        const val GRACE = "grace"
        const val CANCELLED = "cancelled"
        const val DELETING = "deleting"
        const val DELETED = "deleted"
    }
}

/** The three calls, at the host's addresses, over the generated operations. */
internal class ClosureWire(private val transport: ApiTransport, addresses: ClosureAddresses) {
    private val close = GdprOperations.userAccountClose.at(addresses.close, AuthRequirement.Required)
    private val statusOfSession = GdprOperations.getUserAccountCloseStatus.at(addresses.status, AuthRequirement.Required)

    // The token says whose closure it is, whoever is signed in. No bearer token goes along; where the session is a cookie,
    // the browser sends that too, and the server goes by the closure token.
    private val statusOfToken = GdprOperations.getUserAccountCloseStatus.at(addresses.status, AuthRequirement.None)
    private val cancelByToken = GdprOperations.userAccountCancelClose.at(addresses.cancel, AuthRequirement.None)

    /** Sent as [accountId] or not at all. */
    suspend fun close(accountId: String): StapelResult<ClosureAnswer, GdprError> = withContext(CallAccount(accountId)) { call(close) }

    /** Asked as [accountId] or not at all. */
    suspend fun status(accountId: String): StapelResult<ClosureAnswer, GdprError> = withContext(CallAccount(accountId)) { call(statusOfSession) }

    suspend fun statusBy(token: String): StapelResult<ClosureAnswer, GdprError> = call(statusOfToken, token)

    suspend fun cancelBy(token: String): StapelResult<ClosureAnswer, GdprError> = call(cancelByToken, token)

    private suspend fun call(spec: OperationSpec<Unit, ClosureAnswer, StapelError>, token: String? = null): StapelResult<ClosureAnswer, GdprError> {
        // The pipeline sends the header to the app's own endpoints only.
        val headers = if (token == null) emptyList() else listOf(TOKEN_HEADER to token)
        return when (val answer = transport.execute(spec, OperationCall(headers = headers))) {
            is StapelResult.Ok -> answer
            is StapelResult.Err -> StapelResult.Err(GdprError.of(answer.error))
        }
    }

    private fun <E : StapelError> OperationSpec<Unit, *, E>.at(address: ClosureAddress, auth: AuthRequirement): OperationSpec<Unit, ClosureAnswer, E> =
        OperationSpec(
            id = id, module = address.module, method = method, path = address.path, kind = kind, auth = auth,
            bodyEncoding = bodyEncoding, body = null, responseKind = responseKind,
            success = success.keys.associateWith { ClosureAnswer.serializer() }, errors = errors,
            checksProof = checksProof,
        )

    private companion object {
        @Suppress("StapelCredentialHeader") // the pipeline asks the credential origins before it sends the header
        const val TOKEN_HEADER = "X-Closure-Token"
    }
}
