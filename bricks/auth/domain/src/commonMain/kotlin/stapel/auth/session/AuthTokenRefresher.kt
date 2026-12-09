package stapel.auth.session

import stapel.auth.api.AuthApi
import stapel.auth.api.model.TokenRefreshRequest
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportCarrier
import stapel.result.TransportFailure
import stapel.result.classifyFailure
import stapel.session.RefreshOutcome
import stapel.session.SessionEnd
import stapel.session.TokenPair
import stapel.session.TokenRefresher

/**
 * The `stapel-session` refresh seam: `POST /token/refresh/ {"refresh": …}` (a bearer session) or
 * the same call without a body (a cookie session, [refreshCookies]) over [refreshApi], which must be built on the
 * BARE transport (no authenticator, so a refresh never re-enters refresh).
 *
 * | Answer | Outcome |
 * |---|---|
 * | 200 | [RefreshOutcome.Rotated] (refresh rotates on every call) |
 * | `error.401.refresh_revoked`, `error.401.token_revoked` | [RefreshOutcome.Rejected] [SessionEnd.Revoked] |
 * | `error.401.refresh_invalid`, `error.401.refresh_not_provided`, `error.401.user_not_found` | Rejected [SessionEnd.Expired] |
 * | `error.401.account_disabled` | Rejected [SessionEnd.AccountDisabled] |
 * | any other 401 | Rejected [SessionEnd.Unknown] |
 * | 5xx, 429, any other status | [RefreshOutcome.Transient] carrying the answer: the session stays, calls fail with the server's answer |
 * | no answer, timeout | [RefreshOutcome.Transient] without an answer: the session stays, calls fail as a connection problem |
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
}

/** The table of [AuthTokenRefresher], exposed for the session's own diagnostics and tests. */
internal fun classifyRefreshFailure(error: StapelError): RefreshOutcome {
    val envelope = error.envelope ?: (error as? TransportCarrier)?.failure?.envelope
    val status = envelope?.status ?: error.status
    val code = envelope?.code?.value ?: error.code.value
    if (status != 401) return RefreshOutcome.Transient(code, answer = answered(error))
    val cause = when (code) {
        "error.401.refresh_revoked", "error.401.token_revoked" -> SessionEnd.Revoked
        "error.401.refresh_invalid", "error.401.refresh_not_provided", "error.401.user_not_found" -> SessionEnd.Expired
        "error.401.account_disabled" -> SessionEnd.AccountDisabled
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
