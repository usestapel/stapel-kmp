package stapel.auth.session

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import stapel.auth.error.AuthError
import stapel.auth.model.AuthUser
import stapel.auth.model.SignInKind
import stapel.result.StapelResult
import stapel.session.Erasure

/** Who is acting, as the auth library sees it. */
public sealed interface AuthState {
    /** The stored session has not been read yet (cold start). Never shown as "signed out". */
    public data object Restoring : AuthState

    /**
     * The server could not say whether the browser's cookies carry a session (no network, 5xx, 429). Never shown
     * as "signed out": the session keeps asking, and [AuthSession.recheck] asks at once.
     */
    public data object Undetermined : AuthState

    /** No session. [reason] is null when there was none in this process. */
    public data class SignedOut(
        /** Why the last session ended. */
        val reason: SignOutReason?,
        /** Whether the sign-in is off this device; not [Erasure.Done] after a sign-out that could not remove it, also after a restart. */
        val erasure: Erasure = Erasure.Done,
    ) : AuthState

    /** A guest session. [user] is null until the profile was read after a cold start. */
    public data class Guest(
        /** The guest user, when known. */
        val user: AuthUser?,
        /** The guest account's id as the session's token names it: known at once, unlike [user]. */
        val accountId: String? = null,
    ) : AuthState

    /** A signed-in account. [user] is null until the profile was read after a cold start. */
    public data class SignedIn(
        /** The user, when known. */
        val user: AuthUser?,
        /** The account's id as the session's token names it: known at once, unlike [user]. */
        val accountId: String? = null,
    ) : AuthState
}

/** Why a session ended. */
public enum class SignOutReason {
    /** The user signed out on this device. */
    UserRequested,

    /** Revoked server-side: another device, an administrator, a ban (`refresh_revoked`, `token_revoked`). */
    Revoked,

    /** The refresh token expired or is invalid (`refresh_invalid`, `refresh_not_provided`). */
    Expired,

    /** The account is disabled (`account_disabled`). */
    AccountDisabled,

    /** The secure store could not be read (key invalidated, keychain item lost). */
    StorageLost,

    /** Another account is acting now: it signed in over this session ([SessionChange.SignedIn]) or on the same browser cookies ([SessionChange.Switched]). */
    AccountChanged,

    /** The person signed out in another tab of this browser. */
    OtherTab,

    /** Any other definitive refusal. */
    Other,
}

/** A transition that changed the acting identity. One event per transition. */
public sealed interface SessionChange {
    /** A sign-in (or the first guest session). Over a session of another account, [SignedOut] for that one comes first. */
    public data class SignedIn(
        /** The user now acting. */
        val user: AuthUser,
        /** How the sign-in ended. */
        val kind: SignInKind,
    ) : SessionChange

    /**
     * The server folded the guest into an existing account and said so in its answer to this sign-in
     * ([SignInKind.Merged]): the user id changed. It is the only event for that change, and the only one by which an app may
     * move what it keeps for [fromGuestId] on the device to [into].
     *
     * A guest followed by another account without that answer is an ordinary change of person: [SignedOut] with
     * [SignOutReason.AccountChanged] for the guest, then [SignedIn]. The guest's data stays the guest's. So it is:
     *
     * - after a password, and after a second step (TOTP): the server's answers there do not say whether a guest was merged;
     * - always with cookie sessions (`SessionMode.HttpOnlyCookies`): the answer does not name the guest, and the cookies may
     *   have been another guest's when the request was sent;
     * - when the guest's session names no account.
     *
     * The event is sent once and not repeated after a restart. The server may have merged a guest without it: the answer to
     * the request was lost, or the person left before the second step. No later event tells of that.
     */
    public data class Merged(
        /** Id of the guest that was folded into [into]. */
        val fromGuestId: String,
        /** The account it was merged into. */
        val into: AuthUser,
    ) : SessionChange

    /** A guest was promoted in place: same id, no longer a guest. */
    public data class Promoted(
        /** The promoted user. */
        val user: AuthUser,
    ) : SessionChange

    /**
     * Another account acts, and not by a sign-in through this library: the browser's cookies changed account (another front
     * end signed in as someone else), or the app adopted a pair in the session manager itself. [SignedOut] with
     * [SignOutReason.AccountChanged] comes first, for the previous account, only when a look at the cookies found the change;
     * when a sign-in made here found it, or the app adopted the pair, this is the only event. What ends
     * with the previous account ends on either.
     */
    public data class Switched(
        /** Id of the account whose session ended. */
        val fromUserId: String,
        /** Id of the account now acting; its profile follows in [AuthSession.state]. */
        val toUserId: String,
    ) : SessionChange

    /**
     * The session ended. With [SignOutReason.AccountChanged] somebody else is signed in and the next event says who: also
     * when a guest signs in to an account of another id. Nothing here says that it was a guest.
     */
    public data class SignedOut(
        /** Id of the user whose session ended, when it was known. */
        val userId: String?,
        /** Why. */
        val reason: SignOutReason,
    ) : SessionChange
}

/**
 * What a sign-out achieved. The person is signed out in every case; [NotErased] and [MayReturn] say that the device still
 * holds the sign-in, whatever the server did, and are to be told to the person.
 */
public enum class LogoutResult {
    /** The server revoked the session. */
    RevokedOnServer,

    /**
     * Only local state was cleared; the server may still hold the session (offline, or it refused). The call is repeated when
     * the network is back, also by a later start; only while the app runs where the host keeps owed sign-outs nowhere
     * (`SessionQualifiers.OwedSignOuts`), and with cookies at the next start or `recheck`.
     */
    LocalOnly,

    /**
     * The sign-in could not be removed from this device: its store failed, or, with cookies, no server could be asked to clear
     * them. The app does not sign in with it again and removes it at the next start (with cookies: when a server answers).
     */
    NotErased,

    /** As [NotErased], and that could not be noted on the device either: the next start may sign this person in again. */
    MayReturn,
}

/** What "sign out everywhere" achieved. Local state is cleared in every case. */
public data class SignOutEverywhereResult(
    /** True when the server revoked every other session. */
    val othersRevoked: Boolean,
    /** What happened to this device's session. */
    val self: LogoutResult,
)

/**
 * The auth-shaped view of the session: identity semantics (guest, merge, reasons) over
 * `stapel-session`, which owns the tokens, storage and the refresh single-flight.
 */
public interface AuthSession {
    /** Current identity. Starts at [AuthState.Restoring]. */
    public val state: StateFlow<AuthState>

    /** One event per identity change; buffered for late collectors only while they subscribe. */
    public val changes: SharedFlow<SessionChange>

    /** Reads the stored session (idempotent) and, when one exists, re-reads the profile in the background. */
    public suspend fun restore()

    /**
     * Signs this device out in three steps: the session's farewell hooks (push unregister, …) while
     * the bearer is still valid, bounded by `SessionConfig.farewellTimeout`, a failing or slow hook
     * never blocking the rest; then the server-side revoke when possible; then always the local end.
     * A cookie session is always revoked on the server, even when this app knows of none (the browser may still
     * hold its cookies), and a failed call is repeated once. The server's call that failed is repeated later too
     * (rule 19 of `SessionManager`). Never throws. Once begun it is finished, in the app's scope, also when the caller is cancelled.
     */
    public suspend fun logout(): LogoutResult

    /** Revokes every other session (`DELETE /sessions/`), then signs this device out. Never throws. */
    public suspend fun logoutEverywhere(): SignOutEverywhereResult

    /** Re-reads `GET /me/` and publishes the user. */
    public suspend fun refreshUser(): StapelResult<AuthUser, AuthError>

    /**
     * Asks the server now whose session the browser's cookies carry ("try again" in [AuthState.Undetermined]) and
     * returns the state. A bearer session asks nothing.
     */
    public suspend fun recheck(): AuthState = state.value

    /**
     * Returns the current guest or user, or mints a guest session when there is none. While the session is
     * [AuthState.Undetermined], or its stored sign-in cannot be read ([Erasure.Unknown]), it looks once more and fails as a
     * connection problem: a guest never replaces a session that may exist.
     */
    public suspend fun ensureGuest(): StapelResult<AuthUser, AuthError>
}
