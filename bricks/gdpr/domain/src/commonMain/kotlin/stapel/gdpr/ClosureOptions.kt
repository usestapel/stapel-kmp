package stapel.gdpr

import stapel.result.StapelError
import stapel.session.SignInIdentifier
import kotlin.time.Instant

/**
 * How this app closes accounts.
 *
 * @property addresses where the three calls go; the gdpr service's own by default.
 * @property cancellation who can cancel a closure after its session is gone.
 * @property confirmation the host's "confirm it is you", asked after the person confirmed on the screen and before
 *   anything is sent; null asks nothing more.
 */
public class ClosureOptions(
    public val addresses: ClosureAddresses = ClosureAddresses(),
    public val cancellation: ClosureCancellation = ClosureCancellation.DeviceToken(),
    public val confirmation: IdentityConfirmation? = null,
)

/**
 * Where one call goes.
 *
 * @property module the service that answers it, a key of the app's `StapelEnvironment`.
 * @property path the path there; a canonical one (`/gdpr/api/v1/…`) follows the service's mount.
 */
public data class ClosureAddress(public val module: String, public val path: String)

/**
 * The addresses of closing, cancelling and asking for the state. A host that puts its own wrapper in front of the
 * gdpr service names the wrapper's; it answers in the gdpr contract's shapes and error keys.
 *
 * @property close `POST`, 202 with the closure.
 * @property cancel `POST`.
 * @property status `GET`.
 */
public data class ClosureAddresses(
    public val close: ClosureAddress = ClosureAddress("gdpr", "/gdpr/api/v1/user/account/close"),
    public val cancel: ClosureAddress = ClosureAddress("gdpr", "/gdpr/api/v1/user/account/cancel-close"),
    public val status: ClosureAddress = ClosureAddress("gdpr", "/gdpr/api/v1/user/account/close/status"),
)

/** Who can cancel a closure once the account's sessions are gone. */
public sealed interface ClosureCancellation {
    /**
     * The gdpr service's own way: the answer that starts a closure carries a token once, this device keeps it in its
     * secure storage and cancels with it. In a browser the token is kept until the page is closed, no longer.
     *
     * @property allowedCrossOrigin the API's CORS answer allows the request header `X-Closure-Token`. Only a page on
     *   another origin than the API needs it: without it closing is not offered there ([ClosureAvailability]).
     */
    public class DeviceToken(public val allowedCrossOrigin: Boolean = false) : ClosureCancellation

    /**
     * The host's backend cancels after its own check of who is asking; no token is kept, not even one the answer carries.
     *
     * @property seam the host's calls.
     */
    public class Host(public val seam: HostClosureCancel) : ClosureCancellation
}

/** The host's way of cancelling a closure ([ClosureCancellation.Host]). */
public interface HostClosureCancel {
    /** Whether the host can cancel a closure of [subject], and until when; null when it cannot, or there is none. */
    public suspend fun offer(subject: ClosureSubject): HostClosureOffer?

    /** Checks that it is [subject] who asks, in the host's own way, and cancels. */
    public suspend fun cancel(subject: ClosureSubject): HostCancelResult
}

/**
 * Whose closure is meant. One of the two is known: a refused sign-in names what was typed, a session that ended
 * names its account.
 *
 * @property accountId the account.
 * @property identifier the e-mail, phone or username typed into the refused sign-in, with its kind.
 */
public class ClosureSubject(public val accountId: String?, public val identifier: SignInIdentifier?) {
    /** Names neither. */
    override fun toString(): String = "ClosureSubject"
}

/**
 * The host can cancel.
 *
 * @property graceEndsAt when the account closes, as the server says; null when the host does not know.
 */
public class HostClosureOffer(public val graceEndsAt: Instant? = null)

/** What came of [HostClosureCancel.cancel]. */
public sealed interface HostCancelResult {
    /** The closure is cancelled: the person can sign in again. */
    public data object Cancelled : HostCancelResult

    /** The person left the host's check. Nothing changed. */
    public data object Dismissed : HostCancelResult

    /** It could not be cancelled. */
    public data class Failed(
        /** Why; null when there is nothing to tell. */
        val error: StapelError? = null,
    ) : HostCancelResult
}

/** The host's "confirm it is you" before an account is closed: a fresh code, a password, a fresh sign-in. */
public fun interface IdentityConfirmation {
    /**
     * Asks whoever holds the session of [accountId]. A fresh sign-in of the same account counts as the same person;
     * if somebody else is signed in when this returns, nothing is closed.
     */
    public suspend fun confirm(accountId: String): ConfirmationResult
}

/** What came of [IdentityConfirmation.confirm]. */
public sealed interface ConfirmationResult {
    /** It is them: the closing goes on. */
    public data object Confirmed : ConfirmationResult

    /** They changed their mind. Nothing is sent. */
    public data object Dismissed : ConfirmationResult

    /** It could not be confirmed. Nothing is sent. */
    public data class Failed(
        /** Why; null when there is nothing to tell. */
        val error: StapelError? = null,
    ) : ConfirmationResult
}
