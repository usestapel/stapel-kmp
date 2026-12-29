package stapel.listings.seller.internal

import stapel.session.SessionState

/**
 * A signed-in member: only a member sells.
 *
 * @property key tells one member from another: the account, or the session when the token names none.
 * @property id the account, for the calls made as this member.
 */
internal data class Member(val key: String, val id: String?)

/** The member this session is; null for a guest and for nobody. */
internal fun SessionState.member(): Member? = (this as? SessionState.Authenticated)?.let { Member(it.accountId?.lowercase() ?: "session ${it.generation}", it.accountId) }

/** Whether it is known who is signed in, or that nobody is. */
internal val SessionState.known: Boolean get() = this != SessionState.Initializing && this != SessionState.Undetermined
