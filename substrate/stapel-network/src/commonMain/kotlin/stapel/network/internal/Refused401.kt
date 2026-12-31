package stapel.network.internal

import stapel.result.ErrorCode

/**
 * The server did not accept the credential of the request, or saw none. It says so before it looks at the body, so
 * nothing was spent. `sign_in_required` is here because an access cookie that expired is not sent at all: the server
 * then sees nobody, though the session can be renewed.
 */
internal val CREDENTIAL_REFUSED = setOf(
    "error.401.unauthorized",
    "error.401.sign_in_required",
    "error.401.qr_auth_required",
)

/**
 * The server refused what the request presented besides its credential. No renewal changes that. `account_disabled` is
 * not here: it may speak of the account typed (a sign-in) or of the session's own, whose refresh then ends the session.
 */
internal val PROOF_REFUSED = setOf(
    "error.401.invalid_credentials",
    "error.401.refresh_invalid",
    "error.401.refresh_not_provided",
    "error.401.refresh_revoked",
    "error.401.share_passcode_required",
    "error.401.gdpr.closure_token_invalid",
    "error.401.gdpr.closure_token_expired",
)

/**
 * Whether a call answered 401 with [code] renews the session and goes again, once. The code decides. Where it says
 * nothing (none, or one not known here) the call may have cost an attempt: an operation that checks what a person gave
 * ([checksProof]) does not go again, any other does.
 */
internal fun mayRenewAfter401(code: ErrorCode, checksProof: Boolean): Boolean = when (code.value) {
    in CREDENTIAL_REFUSED -> true
    in PROOF_REFUSED -> false
    else -> !checksProof
}
