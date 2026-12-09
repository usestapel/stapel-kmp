package stapel.network

import stapel.result.TransportFailure
import stapel.result.VerificationChallenge

/**
 * Where the pipeline gets the bearer token and how it recovers from a 401. Implemented by
 * `stapel-session` (`SessionManager.authenticator`); [None] for a project without sessions.
 */
public interface RequestAuthenticator {
    /**
     * The access token to attach, or null when there is no session. May refresh first when the
     * token is about to expire (an expired token on a public endpoint is silently anonymous on the
     * backend, so reacting to a 401 alone is not enough).
     */
    public suspend fun accessToken(): String?

    /**
     * Called once per logical call on a 401 for a request that carried [failedToken] (null = it
     * carried none): the [SessionCredential.stamp] of what it carried, which for a bearer is the token
     * itself. Single-flight across concurrent callers is the implementation's duty.
     */
    public suspend fun refresh(failedToken: String?): RefreshVerdict

    /**
     * What the next request carries, or null when there is no session. The default is the bearer of
     * [accessToken]; a session in [SessionMode.HttpOnlyCookies] answers [SessionCredential.Cookies] (the
     * browser attaches the cookies, the pipeline attaches nothing).
     */
    public suspend fun credential(): SessionCredential? = accessToken()?.let { SessionCredential.Bearer(it) }

    /** Holder of the no-session authenticator. */
    public companion object {
        /** Never attaches a token and never refreshes. */
        public val None: RequestAuthenticator = object : RequestAuthenticator {
            override suspend fun accessToken(): String? = null

            override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.NoSession
        }
    }
}

/** What a refresh attempt concluded. */
public sealed interface RefreshVerdict {
    /** Retry once with [accessToken]. */
    public data class Refreshed(
        /**
         * The token to send on the retry; for a cookie session the new [SessionCredential.stamp] (the browser
         * already holds the rotated cookies, nothing is sent).
         */
        val accessToken: String,
    ) : RefreshVerdict {
        /** Redacted: tokens are never printed. */
        override fun toString(): String = "Refreshed(***)"
    }

    /** The server said the credential is dead; the session is already torn down. Do not retry. */
    public data object SessionEnded : RefreshVerdict

    /**
     * The refresh reached no server (network, timeout). The session is untouched. Do not retry; the call
     * fails as a connection problem.
     */
    public data object Unavailable : RefreshVerdict

    /**
     * The refresh endpoint answered without a verdict on the credential (5xx, 429, another non-401 status).
     * The session is untouched. Do not retry; the call fails with [failure], the server's own answer (a
     * [TransportFailure.RateLimited] keeps its `retryAfter`), never as a connection problem.
     */
    public data class Deferred(
        /** The refresh endpoint's answer. */
        val failure: TransportFailure.Answered,
    ) : RefreshVerdict

    /** There is no session to refresh. */
    public data object NoSession : RefreshVerdict
}

/** Step-up verification (a 403 carrying a `verification` challenge). Implemented by the auth domain. */
public fun interface VerificationHandler {
    /** Obtains a grant for [challenge] raised by [operationId]; suspends while the user verifies. */
    public suspend fun resolve(challenge: VerificationChallenge, operationId: String): VerificationOutcome
}

/** Result of [VerificationHandler.resolve]. */
public sealed interface VerificationOutcome {
    /** Retry once, sending [token] in `X-Verification-Token` when it is non-null. */
    public data class Verified(
        /** The grant token. */
        val token: String?,
    ) : VerificationOutcome {
        /** Redacted: tokens are never printed. */
        override fun toString(): String = "Verified(${if (token == null) "null" else "***"})"
    }

    /** The user declined or the challenge failed: the 403 is returned to the caller. */
    public data object Declined : VerificationOutcome
}
