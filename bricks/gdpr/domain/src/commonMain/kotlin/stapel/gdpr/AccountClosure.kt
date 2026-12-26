package stapel.gdpr

import kotlinx.coroutines.flow.StateFlow
import stapel.gdpr.api.GdprApi
import stapel.gdpr.error.GdprError
import stapel.session.SignInIdentifier
import kotlin.time.Instant

/**
 * Closing the signed-in person's account, and cancelling that before the grace period is over.
 *
 * Closing ends every session of the account at once, this one too: it is signed out here through the session manager,
 * and [onSignIn] goes on from there. A closed account is not an erased one, and nothing here says it is.
 */
public interface AccountClosure {
    /** The generated client of the gdpr service. */
    public val api: GdprApi

    /** Whether an account can be closed from this app as it is set up and where it runs. */
    public val availability: ClosureAvailability

    /** Closing the account of the session that is live now. */
    public val closing: StateFlow<ClosingState>

    /** The closure a person without a session can be told about, and cancel. */
    public val onSignIn: StateFlow<SignInClosure>

    /** Whose account the person is about to be asked about: the one signed in now; null when no member is. */
    public fun request(): ClosureRequest?

    /**
     * Closes the account of [request]. Asking the person is the caller's job (`CloseAccountPresenter` does it).
     * Starts nothing while a closing runs; after [ClosingState.Unconfirmed] it asks about the last request instead of
     * sending another. The work belongs to the app: it goes on when the screen is left.
     *
     * @return false when the session of [request] is over or another one is current: nothing is closed.
     */
    public fun close(request: ClosureRequest): Boolean

    /** After [ClosingState.Unconfirmed]: asks the server what became of the closing. Never sends it again by itself. */
    public fun recheck()

    /** Forgets a failure that has been read. */
    public fun dismissFailure()

    /**
     * The server refused a sign-in because the account is disabled. A closure of the account [identifier] signs in to
     * appears in [onSignIn]; one of any other account does not.
     *
     * @param identifier what was typed, with the kind of name the field takes; null: no sign-in is refused any more.
     */
    public fun signInRefused(identifier: SignInIdentifier?)

    /** Cancels the closure in [onSignIn]. Does nothing while that runs. */
    public fun cancel()

    /**
     * Hides what [onSignIn] shows. A closure that can still be cancelled comes back with the next refused sign-in, unless
     * the app binds no `SignInIdentifiers`: then nothing finds it again.
     */
    public fun dismissOnSignIn()
}

/** One session's account, as [AccountClosure.request] found it. Not to be kept beyond the question it was made for. */
public class ClosureRequest internal constructor(internal val generation: Long, internal val accountId: String) {
    /** Names nobody. */
    override fun toString(): String = "ClosureRequest"
}

/** Whether an account can be closed here. */
public sealed interface ClosureAvailability {
    /** It can. */
    public data class Available(
        /**
         * True where the way to cancel is gone with the page or the app: a browser keeps no secret, and an app that binds
         * no `SignInIdentifiers` cannot find the closure again. The person is told before they confirm.
         */
        val cancelOnlyWhileOpen: Boolean = false,
    ) : ClosureAvailability

    /**
     * The page is on another origin than the API, and the API is not known to allow `X-Closure-Token` across origins:
     * a closure started here could not be cancelled, so none is started.
     */
    public data object CrossOriginPage : ClosureAvailability
}

/** State of [AccountClosure.closing]. */
public sealed interface ClosingState {
    /** Nothing runs. */
    public data object Idle : ClosingState

    /** The host is confirming that it is them. */
    public data object Confirming : ClosingState

    /** The request is on its way, or its outcome is being asked for. */
    public data object Closing : ClosingState

    /** No answer: the closure may or may not have been requested. [AccountClosure.recheck] asks. */
    public data object Unconfirmed : ClosingState

    /** Nothing was closed. */
    public data class Failed(
        /** Why. */
        val reason: ClosingFailure,
        /** The error behind it, when there is one to show. */
        val error: GdprError? = null,
        /** When the closure that is already running closes the account ([ClosingFailure.AlreadyRunning]). */
        val graceEndsAt: Instant? = null,
    ) : ClosingState

    /** Requested. The session is over; [AccountClosure.onSignIn] has the closure. */
    public data class Requested(
        /** When the account closes; null when the server's answer did not arrive. */
        val graceEndsAt: Instant?,
    ) : ClosingState
}

/** Why nothing was closed. */
public enum class ClosingFailure {
    /** A closure of this account is already running (`error.409.gdpr.closure_already_pending`). */
    AlreadyRunning,

    /** The account must be kept for a legal reason (`error.409.gdpr.legal_hold`). */
    LegalHold,

    /** Too many requests (`error.429.*`). */
    RateLimited,

    /** Closing is not available on the server right now, or the server failed before anything was sent. */
    Unavailable,

    /** The host could not confirm that it is them. */
    NotConfirmed,

    /** This device cannot keep the token that cancels, so nothing was sent. */
    CannotKeepToken,

    /** [ClosureAvailability.CrossOriginPage]. */
    CrossOriginPage,

    /** No connection; nothing was sent. */
    Network,

    /** Anything else; [ClosingState.Failed.error] has the code. */
    Other,
}

/** State of [AccountClosure.onSignIn]. Carries no token and no account. */
public sealed interface SignInClosure {
    /** Nothing to tell. */
    public data object None : SignInClosure

    /** The account is closing. */
    public data class Pending(
        /** When it closes, as the server said; null when it did not say it here. */
        val graceEndsAt: Instant?,
        /** Whether it can be cancelled from here. */
        val canCancel: Boolean,
        /** The cancelling is on its way. */
        val cancelling: Boolean = false,
        /** Why the last attempt did not cancel it; it can be tried again. */
        val error: GdprError? = null,
        /** The last attempt failed without an error to show. */
        val failed: Boolean = false,
    ) : SignInClosure

    /** The closure is cancelled: the person signs in as before. */
    public data object Cancelled : SignInClosure

    /** The time to cancel is over. Says nothing of what became of the data. */
    public data object TooLate : SignInClosure

    /** The server knows no closure to cancel. */
    public data object NothingToCancel : SignInClosure
}
