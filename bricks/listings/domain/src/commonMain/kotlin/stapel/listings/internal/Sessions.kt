package stapel.listings.internal

import stapel.session.SessionState
import stapel.wire.CallAccount
import stapel.wire.sameAccount

/** Whose requests go out now. */
internal sealed interface Reader {
    /** Not known yet. */
    data object Unsettled : Reader

    /** Nobody is signed in. */
    data object Nobody : Reader

    /** A session, a guest's included; [key] differs between any two sessions. */
    data class Someone(val key: String) : Reader
}

/** The reader behind a session state. A session that could not be checked may exist, so it is asked, not refused. */
internal fun SessionState.reader(): Reader = when (this) {
    SessionState.Initializing -> Reader.Unsettled
    SessionState.Undetermined -> Reader.Someone("undetermined")
    is SessionState.Authenticated -> Reader.Someone("member $generation")
    is SessionState.Anonymous -> Reader.Someone("guest $generation")
    is SessionState.Unauthenticated -> Reader.Nobody
}

/**
 * Whose a write made now is, as `stapel.wire.ActiveAccount` says it: a session that names no account binds the write
 * too, to sessions that name none. Null while no session is known, when there is nobody to bind it to.
 */
internal fun SessionState.account(): CallAccount? = when (this) {
    is SessionState.Authenticated -> CallAccount(accountId)
    is SessionState.Anonymous -> CallAccount(accountId)
    SessionState.Initializing, SessionState.Undetermined, is SessionState.Unauthenticated -> null
}

/** Whether it is known who reads, or that nobody does. */
internal val SessionState.known: Boolean get() = this != SessionState.Initializing && this != SessionState.Undetermined

/** Who is there after the session a write was asked for in. */
internal enum class Successor {
    /** The same account, signed in again. */
    Same,

    /** Nobody, or a guest who is new. */
    Nobody,

    /** Another account, or one that cannot be told to be the same. */
    Another,
}

/** Who this session is to somebody who acted in the session [before]. */
internal fun SessionState.after(before: SessionState): Successor {
    val account = account()?.id
    return when {
        !account.isNullOrBlank() && sameAccount(account, before.account()?.id) -> Successor.Same
        this is SessionState.Unauthenticated || this is SessionState.Anonymous -> Successor.Nobody
        else -> Successor.Another
    }
}

/**
 * A signed-in member, for what only a member does (selling).
 *
 * @property key tells one member from another: the account, or the session when the token names none.
 * @property id the account, for the calls made as this member.
 */
internal data class Member(val key: String, val id: String?)

/** The member this session is; null for a guest and for nobody. */
internal fun SessionState.member(): Member? = (this as? SessionState.Authenticated)?.let { Member(it.accountId?.lowercase() ?: "session ${it.generation}", it.accountId) }
