package stapel.listings.internal

import stapel.session.SessionState
import stapel.wire.CallAccount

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

/** Whose a write made now is; null while the session names no account. */
internal fun SessionState.account(): CallAccount? = when (this) {
    is SessionState.Authenticated -> accountId
    is SessionState.Anonymous -> accountId
    SessionState.Initializing, SessionState.Undetermined, is SessionState.Unauthenticated -> null
}?.let(::CallAccount)
