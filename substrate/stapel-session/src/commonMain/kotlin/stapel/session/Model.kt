package stapel.session

import stapel.result.TransportFailure
import kotlin.time.Duration
import kotlin.time.Instant

/** Whether a session exists. Born [Initializing]: nothing may read "signed out" before the vault was read. */
public sealed interface SessionState {
    /** The vault has not been read yet. Nothing that depends on "is there a session" may act. */
    public data object Initializing : SessionState

    /**
     * A cookie session was asked for and no verdict came back (no network, a timeout, 5xx, 429): a session may
     * exist. Never shown as signed out, and no guest session starts from it; a person may sign in over it. The manager keeps
     * asking ([SessionManager.recheck] asks at once), but not for ever when the server gives an answer that asking again
     * cannot change (rule 11). Only in [stapel.network.SessionMode.HttpOnlyCookies].
     */
    public data object Undetermined : SessionState

    /** A signed-in session. [generation] changes on every sign-in (adopt), never on a refresh. */
    public data class Authenticated(
        /** Id of this session within the process; keys session-scoped objects and caches. */
        val generation: Long,
        /**
         * The account the session belongs to: the access token's [ACCOUNT_ID_CLAIM], read when the
         * session is adopted or restored (no request needed). Null when the token carries none.
         */
        val accountId: String? = null,
    ) : SessionState

    /** A guest session: real tokens, anonymous principal. */
    public data class Anonymous(
        /** Id of this session within the process. */
        val generation: Long,
        /** The guest account's id ([ACCOUNT_ID_CLAIM]); null when the token carries none. */
        val accountId: String? = null,
    ) : SessionState

    /** No session. [cause] is null when there never was one in this process. */
    public data class Unauthenticated(
        /** Why the last session ended. */
        val cause: SessionEnd?,
        /** Whether what that session was signed in with is off this device (rule 18 of [SessionManager]). */
        val erasure: Erasure = Erasure.Done,
    ) : SessionState
}

/** What became of the credential of a session that ended: the vault's pair, or the browser's cookies. */
public enum class Erasure {
    /** Nothing is left that a start could sign in with. */
    Done,

    /**
     * It is still there: the vault failed to delete it, or no server could be asked to clear the cookies. A mark says it was
     * signed out of: no start signs in with it, and each start tries again to be rid of it.
     */
    Pending,

    /** It is still there, and no mark could be written: the next start may sign this person in again. */
    Failed,

    /**
     * A start could not read the stored sign-in, or whether it was signed out of. Nobody is signed in with it, and it is kept, as
     * must be whatever the app holds for its account. [SessionManager.recheck] and the next start look again. A sign-in replaces it, and
     * [SessionManager.logout] deletes it.
     */
    Unknown,
}

/** Why a session ended. */
public enum class SessionEnd {
    /** The user signed out. */
    Logout,

    /** The refresh token is invalid or expired (`error.401.refresh_invalid`, `refresh_not_provided`). */
    Expired,

    /** Revoked server-side (`error.401.refresh_revoked`, `token_revoked`): another device, admin, reuse detection. */
    Revoked,

    /** The account is disabled (`error.401.account_disabled`). */
    AccountDisabled,

    /**
     * The vault could not be read (Keystore key invalidated, Keychain item unreadable), or, in a browser, refused the pair
     * of a sign-in, which then failed (rule 17 of [SessionManager]).
     */
    StorageLost,

    /**
     * Another account took over: the browser's cookies are its (another front end signed in as someone else), or somebody
     * signed in as it here while this one was signed in. This account's local state ended and the other account's session
     * starts ([SessionEvent.AccountSwitched]).
     */
    AccountChanged,

    /** The person signed out in another tab of this browser (rule 20 of [SessionManager]). */
    OtherTab,

    /** Any other definitive refusal. */
    Unknown,
}

/** What kind of principal the tokens belong to. */
public enum class SessionKind {
    /** A registered user. */
    Authenticated,

    /** A guest. */
    Anonymous,
}

/** An access/refresh pair. Never printed: [toString] is redacted. */
public class TokenPair(
    /** The access JWT sent as `Authorization: Bearer`. */
    public val accessToken: String,
    /** The refresh token; rotates on every refresh. */
    public val refreshToken: String,
    /** When the access token expires; null = read from the JWT `exp` claim (see [accessExpiry]). */
    public val accessExpiresAt: Instant? = null,
) {
    /** [accessExpiresAt], or the access JWT's `exp` claim read without verification, or null. */
    public val accessExpiry: Instant? get() = accessExpiresAt ?: jwtExpiry(accessToken)

    /** Equal when both tokens and the expiry are equal. */
    override fun equals(other: Any?): Boolean =
        other is TokenPair && other.accessToken == accessToken && other.refreshToken == refreshToken &&
            other.accessExpiresAt == accessExpiresAt

    /** Consistent with [equals]. */
    override fun hashCode(): Int = accessToken.hashCode() * 31 + refreshToken.hashCode()

    /** Redacted: tokens are never printed. */
    override fun toString(): String = "TokenPair(***)"
}

/** One-shot session events. */
public sealed interface SessionEvent {
    /** Tokens rotated; the session continues. */
    public data object Refreshed : SessionEvent

    /** The session ended for [cause]. */
    public data class Ended(
        /** Why. */
        val cause: SessionEnd,
    ) : SessionEvent

    /** A refresh reached no verdict; the session is untouched. Show "reconnecting", never "signed out". */
    public data object RefreshUnavailable : SessionEvent

    /** A session was found after the start had settled: a retried cookie probe or [SessionManager.recheck]. */
    public data class Discovered(
        /** The account it belongs to, when known. */
        val accountId: String?,
    ) : SessionEvent

    /**
     * Another account acts now, under a new generation; the previous one's session has ended, its [LogoutHook]s included
     * ([SessionEnd.AccountChanged]). When a look at the cookies found it, [Ended] came first. When [SessionManager.adopt]
     * did, there is no [Ended] and no signed-out state between: neither for the account of its pair ([signedInHere]) nor for
     * another one it found in the cookies.
     */
    public data class AccountSwitched(
        /** The account whose session ended. */
        val previousAccountId: String,
        /** The account now acting. */
        val accountId: String,
        /** Whether it is the account of the pair given to [SessionManager.adopt]; false when the cookies named it. */
        val signedInHere: Boolean = false,
    ) : SessionEvent
}

/**
 * Performs the refresh call. Implemented by the authenticating module (stapel-auth), which owns the
 * endpoint and the body. Must use a transport with NO authenticator (no re-entry into refresh) and
 * must not retry on its own: [SessionManager] asks once more when no answer came (its rule 4a).
 */
public fun interface TokenRefresher {
    /** Exchanges [current] for a new pair. A thrown exception counts as [RefreshOutcome.Transient]. */
    public suspend fun refresh(current: TokenPair): RefreshOutcome

    /**
     * The refresh of a cookie session ([stapel.network.SessionMode.HttpOnlyCookies]): the request carries no
     * token (the browser sends the httpOnly refresh cookie, the answer's `Set-Cookie` rotates it). A
     * [RefreshOutcome.Rotated] carries the pair the answer's body held, if any: the session reads its claims
     * (account, kind, expiry) and keeps no token. The default answers [RefreshOutcome.Transient]: a refresher
     * that has no cookie refresh never signs anybody out.
     */
    public suspend fun refreshCookies(): RefreshOutcome = RefreshOutcome.Transient(NO_COOKIE_REFRESH)

    /**
     * Asks the server about the browser's cookies without rotating them. Null, the default, means this refresher
     * has no such call: a start without a hint then asks nothing, and a refused refresh is the final word.
     */
    public suspend fun cookieStatus(): CookieStatus? = null

    /**
     * Repeats the server's sign-out of a session that has ended here ([SessionManager.logout] with `revokeLater`, rule 19).
     * [ended] holds its refresh token, to be sent as data and not as the caller's credential. Its access token is a stand-in without a
     * signature, which only names the account ([jwtAccountId]): do not send it. [ended] is null for the session of the browser's cookies,
     * which the answer clears. Must end that session only. A thrown exception counts as [RevokeOutcome.NoAnswer].
     *
     * [accountId], only for the browser's cookies and only when it is known: whose session is meant. Somebody else may have signed
     * in since; a server that is told (`ExpectedAccount`) then ends nothing, and the answer is [RevokeOutcome.OtherAccount]. The
     * default has no such call: a sign-out without a connection is then not repeated.
     */
    public suspend fun revoke(ended: TokenPair?, accountId: String?): RevokeOutcome = RevokeOutcome.Unsupported
}

/** What [TokenRefresher.revoke] achieved. */
public sealed interface RevokeOutcome {
    /** The server ended the session. */
    public data object Revoked : RevokeOutcome

    /** Nothing was ended: the server took the cookies for another account's than the named one, or for nobody's. */
    public data object OtherAccount : RevokeOutcome

    /** The server answered that it will not; asking again changes nothing. Not for a 408, 429 or 5xx: that is [NoAnswer]. */
    public data object Refused : RevokeOutcome

    /** No verdict: nothing answered, or the server could not do it now. It is asked again. */
    public data class NoAnswer(
        /** How long the server asked to wait (`Retry-After`); it is not asked again before, or before 5 minutes when it is longer. */
        val retryAfter: Duration? = null,
    ) : RevokeOutcome

    /** There is no such call. */
    public data object Unsupported : RevokeOutcome
}

/** What the server says about the session cookies of the request, see [TokenRefresher.cookieStatus]. */
public sealed interface CookieStatus {
    /** The cookies authenticate an account. */
    public data class Live(
        /** The account, when the answer names it. */
        val accountId: String?,
        /** What kind of principal it is. */
        val kind: SessionKind,
        /** Whether the access cookie itself is valid; false when only the refresh cookie is. */
        val accessValid: Boolean,
        /** When the access cookie expires, when it is valid. */
        val accessExpiresAt: Instant?,
    ) : CookieStatus

    /** The definite negative: the cookies authenticate nobody. */
    public data object SignedOut : CookieStatus

    /** No verdict: nothing answered, or the answer was an error. */
    public data class Unknown(
        /** Diagnostic text. */
        val detail: String? = null,
        /** False: asking again cannot change it, see [RefreshOutcome.Transient.repeatable]. */
        val repeatable: Boolean = true,
    ) : CookieStatus
}

/** The detail of the default [TokenRefresher.refreshCookies]. */
public const val NO_COOKIE_REFRESH: String = "this TokenRefresher has no cookie refresh"

/**
 * When a session in [stapel.network.SessionMode.HttpOnlyCookies] looks for its cookies at start. The cookies are
 * httpOnly, so the only way to learn "am I signed in" is to ask the server. The backend's readable hint cookie
 * (`stapel_auth_hint`, set beside every refresh cookie) says one may exist, but only to a page on the host and
 * path the cookie was set for.
 */
public enum class CookieProbe {
    /**
     * The default. With the [SessionHint]: refresh. Without it: one [TokenRefresher.cookieStatus] call, so a
     * page on another host than the API finds its session and a visitor who never signed in costs that one call.
     */
    HintThenStatus,

    /** Ask only when the [SessionHint] is present: no request without it, for a page on the API's own host. */
    WhenHinted,

    /** Refresh on every start (a backend that sets no hint, or narrows the refresh cookie's path). */
    Always,

    /** Never probe: a cookie session minted outside the app (QR, magic link, SSO) is not discovered. */
    Never,
}

/** Non-secret evidence, readable synchronously, that a cookie session may exist. */
public fun interface SessionHint {
    /** True when a session cookie may be present. */
    public fun present(): Boolean

    /** Holder of [Absent]. */
    public companion object {
        /** Never present: the platforms without a browser cookie jar. */
        public val Absent: SessionHint = SessionHint { false }
    }
}

/** The readable cookie stapel-auth sets beside every httpOnly refresh cookie. */
public const val AUTH_HINT_COOKIE: String = "stapel_auth_hint"

/** The platform's [SessionHint]: the [AUTH_HINT_COOKIE] of the page in a browser, [SessionHint.Absent] elsewhere. */
public expect fun platformSessionHint(): SessionHint

/** Whether this target runs in a browser page. The target's own fact: a hand-built `ClientInfo` cannot change it. */
internal expect val inBrowser: Boolean

/** Scheme, host and port of the browser page; null elsewhere. For logs. */
internal expect fun pageOrigin(): String?

/** The two sessions a browser app can have, for the messages that ask for a choice. */
internal const val BROWSER_SESSION_CHOICES: String =
    "In a browser choose one: SessionConfig(mode = SessionMode.HttpOnlyCookies), where the backend's httpOnly cookies carry the " +
        "session; or SessionConfig(mode = SessionMode.BearerTokens) together with a TokenVault of your own, because the " +
        "platform's vault keeps no tokens in a browser."

/** What the refresh endpoint answered. */
public sealed interface RefreshOutcome {
    /** A new pair; the old refresh token is superseded. */
    public data class Rotated(
        /** The new pair. */
        val tokens: TokenPair,
    ) : RefreshOutcome

    /** The server refused the credential definitively; the session ends with [cause]. */
    public data class Rejected(
        /** Why. */
        val cause: SessionEnd,
        /** The refusal's error code, for diagnostics. */
        val code: String? = null,
        /** Nobody chose this end, and it is no sign-out made elsewhere either: what the account had not sent is kept. */
        val unasked: Boolean = false,
    ) : RefreshOutcome

    /**
     * No verdict on the credential. The session is untouched. With [answer] the endpoint answered (5xx, 429,
     * another non-401 status) and the waiting calls fail with it; without, no server was reached (transport
     * fault, timeout) and they fail as a connection problem.
     */
    public data class Transient(
        /** Diagnostic text. */
        val detail: String? = null,
        /** The endpoint's answer when there was one. */
        val answer: TransportFailure.Answered? = null,
        /** False: asking again cannot change it. A cookie start then stops asking by itself after a few tries (rule 11). */
        val repeatable: Boolean = true,
    ) : RefreshOutcome
}

/**
 * Work that needs the session's bearer on an explicit sign-out: unregistering this device's push
 * token, telling a server goodbye. Runs before the tokens are dropped (and before [LogoutHook]s), so
 * an authenticated call still works; see [SessionManager.farewell] for the order and the budget.
 * Never called when a session ends without a sign-out (expired, revoked, storage lost): the bearer
 * is already dead then, and server-side cleanup is the backend's.
 */
public fun interface FarewellHook {
    /** Called at most once per session. A throwing or slow hook never blocks the sign-out. */
    public suspend fun beforeLogout()
}

/**
 * Runs before a session of another account than the last one is published by a sign-in or an account change, after the
 * [LogoutHook]s of the one before. For what keeps data by account: from here on nothing it answers may be the former
 * account's. All of them share [SessionConfig.logoutHookTimeout].
 *
 * In a cookie session it also runs when the browser's cookies turn out to be another account's after a session ended here. The
 * account of that ended session found again is no other account: no hook runs. A sign-in over nobody always runs it.
 *
 * **Not at a start.** A page loaded or an app started anew runs no hook, whoever is found, with cookies and with bearer tokens:
 * nothing here remembers who was signed in before. Whoever keeps data of a person on the device stores the account id with it
 * and compares it with the first settled [SessionManager.state].
 */
public fun interface SessionStartHook {
    /** [accountId]: the account about to be named; null when its token names none. Must not call [SessionManager.adopt]. */
    public suspend fun beforeSession(accountId: String?)
}

/** Local erasure on session end (caches, user files). Runs after the tokens are gone, before state publishes. */
public fun interface LogoutHook {
    /** Called once per session end. A throwing hook does not stop the others. */
    public suspend fun onSessionEnd(cause: SessionEnd)

    /**
     * What [accountId] had not sent was kept when its session ended ([SessionManager.keepsUnsent]), and the person has given
     * it up since: they were asked about a sign-out while the session ended by itself. Delete what this hook kept. Another
     * account may be signed in.
     */
    public suspend fun onUnsentDiscarded(accountId: String) {}
}
