package stapel.network

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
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
     * The same recovery for a request that carried [failed]. An implementation that knows the session
     * behind a credential ([SessionCredential.session]) answers [RefreshVerdict.SessionEnded] when that
     * session is no longer the current one, so a request is never re-authorised under another account.
     * The default ignores the session and answers by [SessionCredential.stamp].
     */
    public suspend fun refresh(failed: SessionCredential): RefreshVerdict = refresh(failed.stamp)

    /**
     * What the next request carries, or null when there is no session. The default is the bearer of
     * [accessToken]; a session in [SessionMode.HttpOnlyCookies] answers [SessionCredential.Cookies] (the
     * browser attaches the cookies, the pipeline attaches nothing).
     */
    public suspend fun credential(): SessionCredential? = accessToken()?.let { SessionCredential.Bearer(it) }

    /**
     * The session a call made at this moment belongs to, answered without waiting. The pipeline asks once, on
     * entry of a call, and sends the call only with a credential of that session. Answered by an authenticator
     * whose credential travels by itself and can change under the app (the browser's cookies), while a session is
     * known; null (the default) binds the call to the session of its first credential.
     */
    public fun caller(): SessionCaller? = null

    /**
     * The session current now, in every mode, once the start has read it. The pipeline asks before a call's first credential:
     * a call begun under a session is never sent under another one, also when an attempt went out without a credential.
     * The default is [caller]; an implementation with bearer tokens whose accounts change answers it too.
     */
    public suspend fun callerWhenReady(): SessionCaller? = caller()

    /**
     * Whether another session follows the one of [left], or is about to be named: the browser's cookies are the next person's
     * then, and what was begun under [left] is not sent, not even as nobody's. False after a plain sign-out. The default
     * compares with [caller]; an implementation that ends one session before it names the next says so in between too.
     */
    public fun isSucceeded(left: SessionCaller): Boolean = caller().let { it != null && it.session != left.session }

    /**
     * Emits when the session's account became another one or nobody, for what stays open as an account: a socket. Read
     * [caller] then, or the credential where there is no caller (a bearer session). Empty by default.
     */
    public val identityChanges: Flow<Unit> get() = emptyFlow()

    /** Waits for a question about the session's identity that is being asked right now. Does nothing by default. */
    public suspend fun settleIdentity() {}

    /**
     * Asks whose the session is now, after something sent with [refused] was turned away: a request refused with
     * [ExpectedAccount.mismatchCode], or a socket that did not open. When it is another account's, or nobody's, the
     * session of [refused] has ended before this returns. An access credential found expired is renewed.
     *
     * By default [IdentityVerdict.Same]: a credential that does not change hands under the app.
     */
    public suspend fun recheckIdentity(refused: SessionCredential): IdentityVerdict = IdentityVerdict.Same

    /** Holder of the no-session authenticator. */
    public companion object {
        /** Never attaches a token and never refreshes. */
        public val None: RequestAuthenticator = object : RequestAuthenticator {
            override suspend fun accessToken(): String? = null

            override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.NoSession
        }
    }
}

/**
 * The session a call was made in ([RequestAuthenticator.caller]).
 *
 * @property session the session's identity, as [SessionCredential.session].
 * @property accountId the account, or null when the session names none.
 */
public class SessionCaller(
    public val session: Long?,
    public val accountId: String?,
) {
    /** Debug form. */
    override fun toString(): String = "SessionCaller(session=$session, accountId=$accountId)"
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

    /**
     * The session the request belonged to is over (the server said the credential is dead, or the user
     * signed out or in as someone else meanwhile); it is already torn down. Do not retry: the request
     * fails as unauthenticated and is never sent under another session's credential.
     */
    public data object SessionEnded : RefreshVerdict

    /**
     * The refresh reached no server (network, timeout). The session is untouched. Do not retry; the call
     * fails as a connection problem.
     */
    public data object Unavailable : RefreshVerdict

    /**
     * The refresh endpoint answered without a verdict on the credential (5xx, 429, another non-401 status).
     * The session is untouched. Do not retry; the call fails with [failure], the server's own answer (a
     * [TransportFailure.RateLimited] keeps its `retryAfter`), never as a connection problem. An answer that is not
     * transient (a 404: the refresh address is wrong) is not the call's: the call fails as [TransportFailure.Unexpected].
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

/** The answer of [RequestAuthenticator.recheckIdentity]. */
public enum class IdentityVerdict {
    /** Still the account of the credential, and its session goes on: what was refused may be tried again. */
    Same,

    /** Another account's or nobody's. Nothing of the former account's is tried again. */
    Changed,

    /** No answer (network, a server fault), or nobody to ask: nothing is known, and nothing is tried on it. */
    Unknown,
}
