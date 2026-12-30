package stapel.auth.session

import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import stapel.auth.api.AuthApi
import stapel.auth.api.model.LogoutRequest
import stapel.auth.api.model.TokenRefreshRequest
import stapel.network.CookieOwner
import stapel.result.InternalStapelApi
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportCarrier
import stapel.result.TransportFailure
import stapel.result.classifyFailure
import stapel.result.isTransient
import stapel.result.retryAfter
import stapel.session.CookieStatus
import stapel.session.RefreshOutcome
import stapel.session.RevokeOutcome
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Instant

/**
 * The `stapel-session` refresh seam: `POST /token/refresh/ {"refresh": …}` (a bearer session) or
 * the same call without a body (a cookie session, [refreshCookies]) over [refreshApi], which must be built on the
 * BARE transport (no authenticator, so a refresh never re-enters refresh).
 *
 * | Answer | Outcome |
 * |---|---|
 * | 200 | [RefreshOutcome.Rotated] (refresh rotates on every call) |
 * | `error.401.refresh_revoked`, `error.401.token_revoked` | [RefreshOutcome.Rejected] [SessionEnd.Revoked] |
 * | `error.401.refresh_invalid`, `error.401.refresh_not_provided` | Rejected [SessionEnd.Expired] |
 * | `error.401.account_disabled` | Rejected [SessionEnd.AccountDisabled] |
 * | `error.401.user_not_found`, any other 401 | Rejected [SessionEnd.Unknown]: what the account had not sent is deleted |
 * | `error.403.refresh_origin_unproven` | Rejected [SessionEnd.Expired]: this page can never refresh; what the account had not sent is kept |
 * | 5xx, 429, any other status, any other 403 | [RefreshOutcome.Transient] carrying the answer: the session stays, calls fail with the server's answer |
 * | no answer, timeout | [RefreshOutcome.Transient] without an answer: the session stays, calls fail as a connection problem |
 *
 * [RefreshOutcome.Transient.repeatable] and [CookieStatus.Unknown.repeatable] are the error's [isTransient]: true for no
 * answer, 408, 429 and 5xx; false for every other status and for a 200 this client cannot read.
 */
public class AuthTokenRefresher(private val refreshApi: AuthApi) : TokenRefresher {
    /** Exchanges [current]'s refresh token for a new pair and classifies a refusal per the table above. */
    override suspend fun refresh(current: TokenPair): RefreshOutcome =
        when (val answer = refreshApi.createTokenRefresh(TokenRefreshRequest(refresh = current.refreshToken))) {
            is StapelResult.Ok -> RefreshOutcome.Rotated(TokenPair(answer.value.access, answer.value.refresh))
            is StapelResult.Err -> classifyRefreshFailure(answer.error)
        }

    /**
     * A cookie session's refresh: `POST /token/refresh/` without a body (the backend then reads the refresh
     * cookie; the browser sends it and stores the rotated cookies of the answer, and the cookie transport adds
     * the CSRF header). The body's pair is handed to the session, which reads its claims and keeps no token.
     * Classified by the same table. Not the `GET` the React client uses: the contract declares that operation
     * as requiring a credential, which a cookie client cannot show, so the generated call would fail locally.
     */
    override suspend fun refreshCookies(): RefreshOutcome = when (val answer = refreshApi.createTokenRefresh(null)) {
        is StapelResult.Ok -> RefreshOutcome.Rotated(TokenPair(answer.value.access, answer.value.refresh))
        is StapelResult.Err -> classifyRefreshFailure(answer.error)
    }

    /**
     * `POST /logout/` over the bare transport. With [ended] its refresh token is in the body and nothing else names a session:
     * the server ends the session of that token (the access token issued with it included) and no other of the account. With
     * null it ends the session of the request's cookies and clears them, and [accountId] goes along as the expected account: where the
     * server says that they are not that account's, nothing was ended ([RevokeOutcome.OtherAccount]). A 408, 429 or 5xx is no verdict; the wait a 429 asks for is passed on.
     */
    @OptIn(InternalStapelApi::class)
    override suspend fun revoke(ended: TokenPair?, accountId: String?): RevokeOutcome {
        val owner = accountId?.takeIf { ended == null }?.let(::CookieOwner) ?: EmptyCoroutineContext
        val body = ended?.let { LogoutRequest(refreshToken = it.refreshToken) }
        return when (val answer = withContext(owner) { refreshApi.logout(body) }) {
            is StapelResult.Ok -> RevokeOutcome.Revoked
            is StapelResult.Err -> when (answered(answer.error)?.status) {
                408, 429 -> RevokeOutcome.NoAnswer(answer.error.retryAfter)
                409 -> if ((answer.error as? TransportCarrier)?.failure is TransportFailure.Unauthenticated) RevokeOutcome.OtherAccount else RevokeOutcome.Refused
                in 400..499 -> RevokeOutcome.Refused
                else -> RevokeOutcome.NoAnswer(answer.error.retryAfter)
            }
        }
    }

    /**
     * Whose session the request's cookies carry: `GET /jwt/status/`, the only place that knows which endpoint
     * answers it. A 200 is a verdict (`authenticated`, never the `*_valid` flags alone: they stay true for a
     * revoked pair); anything else is [CookieStatus.Unknown]. The account comes from the profile's `id`, and a
     * guest is recognised only when the deployment's profile carries `is_anonymous`.
     */
    override suspend fun cookieStatus(): CookieStatus = when (val answer = refreshApi.jwtStatus()) {
        is StapelResult.Err -> CookieStatus.Unknown(answer.error.code.value, repeatable = answer.error.isTransient)
        is StapelResult.Ok -> if (!answer.value.authenticated) {
            CookieStatus.SignedOut
        } else {
            val profile = answer.value.profile
            val tokens = answer.value.tokens
            CookieStatus.Live(
                accountId = (profile?.get("id") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() },
                kind = if ((profile?.get("is_anonymous") as? JsonPrimitive)?.booleanOrNull == true) SessionKind.Anonymous else SessionKind.Authenticated,
                accessValid = tokens?.accessTokenValid == true,
                accessExpiresAt = tokens?.takeIf { it.accessTokenValid }?.accessTokenExp?.let { Instant.fromEpochSeconds(it.toLong()) },
            )
        }
    }
}

/** The table of [AuthTokenRefresher], exposed for the session's own diagnostics and tests. */
internal fun classifyRefreshFailure(error: StapelError): RefreshOutcome {
    val envelope = error.envelope ?: (error as? TransportCarrier)?.failure?.envelope
    val status = envelope?.status ?: error.status
    val code = envelope?.code?.value ?: error.code.value
    // The server will not renew cookies for this origin: asking again changes nothing.
    if (status == 403 && code == "error.403.refresh_origin_unproven") return RefreshOutcome.Rejected(SessionEnd.Expired, code, unasked = true)
    if (status != 401) return RefreshOutcome.Transient(code, answer = answered(error), repeatable = error.isTransient)
    val cause = when (code) {
        "error.401.refresh_revoked", "error.401.token_revoked" -> SessionEnd.Revoked
        "error.401.refresh_invalid", "error.401.refresh_not_provided" -> SessionEnd.Expired
        "error.401.account_disabled" -> SessionEnd.AccountDisabled
        // `error.401.user_not_found` too: the account is gone and cannot come back for what it had not sent.
        else -> SessionEnd.Unknown
    }
    return RefreshOutcome.Rejected(cause, code)
}

/** The server's answer as a transport failure; null when no server answered. */
private fun answered(error: StapelError): TransportFailure.Answered? {
    val carried = (error as? TransportCarrier)?.failure
    if (carried is TransportFailure.Answered) return carried
    val envelope = carried?.envelope ?: error.envelope ?: return null
    return classifyFailure(envelope) as? TransportFailure.Answered ?: TransportFailure.HttpStatus(envelope)
}
