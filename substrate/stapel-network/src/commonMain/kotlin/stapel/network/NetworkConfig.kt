package stapel.network

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * When the pipeline re-sends after a transport fault. Engine-level retries are off; this is the
 * only retry layer, and a recovery (refresh, step-up, captcha) never consumes a transport attempt.
 *
 * | Failure | query | mutation |
 * |---|---|---|
 * | request provably not sent (connect refused, DNS) | retry | retry |
 * | timeout / connection drop after send | retry | no |
 * | 502 / 503 / 504 | retry | no |
 * | 429 with a wait ≤ [maxHonouredRetryAfter] | retry after the wait | no |
 * | TLS rejected, any other status | no | no |
 *
 * Mutations are never re-sent once they may have reached the server: the backend has no
 * idempotency key yet. That a kept connection turned out to be closed is no proof: the request was written to it.
 *
 * On Android and desktop a repetition never takes a connection that was idle when the attempt before it failed: one dead
 * connection means the others of the pool are suspect, and they are dropped. The first such repetition does not wait.
 */
public data class RetryPolicy(
    /** Total sends for transport faults (1 = never retry). */
    val maxAttempts: Int = 3,
    /** First backoff ceiling; doubles per retry, full jitter. */
    val baseDelay: Duration = 500.milliseconds,
    /** Backoff cap. */
    val maxDelay: Duration = 8.seconds,
    /** A 429 is retried only when the server's wait is at most this. */
    val maxHonouredRetryAfter: Duration = 5.seconds,
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be at least 1" }
    }

    /** Holder of [None]. */
    public companion object {
        /** Never retry. */
        public val None: RetryPolicy = RetryPolicy(maxAttempts = 1)
    }
}

/**
 * How long the transport keeps an idle connection for a later request, on Android and desktop. `NSURLSession` (iOS)
 * and the browser keep and check their own connections and take no such setting.
 *
 * A server closes an idle connection after a time of its own (commonly 5, 60, 65 or 75 s), and a request sent on one
 * it has closed is lost. A read then goes again by itself on a new connection; a write is not repeated, so it must not meet one.
 */
public data class ConnectionPolicy(
    /**
     * The longest a connection stays idle and still carries a read. A longer time saves the next screen the opening of a
     * connection (TCP and TLS, two round trips or more); past the server's own limit it saves nothing and costs a lost attempt. An
     * app whose server is known to wait longer than a minute may raise it, below the server's. [Duration.ZERO] keeps none.
     */
    val keepIdle: Duration = 30.seconds,
    /**
     * The longest a connection may have been idle to carry anything but a `GET` or `HEAD`; the effective value is at most
     * [keepIdle]. 4 s is under the shortest common server limit: writes made one after another, or right after a read,
     * share a connection, and one after a pause costs the opening of a new one. With HTTP/2, where the server says that it is closing
     * and the client hears it while idle, [keepIdle] applies to writes too.
     */
    val keepIdleForWrites: Duration = 4.seconds,
) {
    init {
        require(!keepIdle.isNegative() && !keepIdleForWrites.isNegative()) { "an idle time must not be negative" }
    }
}

/** Configuration of the pipeline and its engine. */
public data class NetworkConfig(
    /** Default time limits per exchange. */
    val timeouts: TimeoutPolicy = TimeoutPolicy(),
    /** Transport retry policy. */
    val retry: RetryPolicy = RetryPolicy(),
    /** Certificate pins (none by default). */
    val pins: CertificatePins = CertificatePins.None,
    /**
     * How a request names the account it was made as, and to which services; null sends no such header and handles
     * no such refusal. For a web app whose API is on another origin it is off until that API has [ExpectedAccount.header] in
     * its `Access-Control-Allow-Headers` and [ExpectedAccount.services] turns it on: in that order, for without the first
     * the browser refuses every request that carries it.
     */
    val expectedAccount: ExpectedAccount? = ExpectedAccount(),
    /** How long an idle connection is kept. */
    val connections: ConnectionPolicy = ConnectionPolicy(),
)

/**
 * The names of the expected-account check, in one place. A request made as an account carries its id in [header],
 * as the server gave it; a server that knows the header refuses it with [mismatchCode] when it
 * authenticated as another account, as a guest or as nobody, and one that does not ignores it.
 *
 * Which calls carry it: in a cookie session every one begun under a known account, reads included; the browser attaches
 * the cookies when it sends, and they may be somebody else's by then. With a bearer, which names its owner, the writes: those of a
 * [stapel.wire.DeferredWrite] (any write under a [stapel.wire.CallAccount]) and those whose operation requires a session. Never
 * what signs in, refreshes or asks who is signed in: the `auth` operations open to a visitor, unless under a `CallAccount`.
 *
 * Which services get it ([ExpectedAccountServices], which also shows the outcome): by itself, one that says it checks it
 * (`capabilities.expected_account` at its `api/version/`), asked outside a browser, and in one every service on the page's own
 * origin, not asked. A read never waits for the answer. [services] decides for a module without asking, and is the only way on for a page whose API is
 * on another origin. A service that did not say gets it only with [whenUnknown].
 *
 * A refusal makes the session ask whose it is ([RequestAuthenticator.recheckIdentity]). Still the same account: the
 * request is repeated once. Otherwise it ends as `TransportFailure.Unauthenticated`, never repeated as the other one.
 */
public data class ExpectedAccount(
    /** The request header, sent to the app's API origins only. */
    @Suppress("StapelCredentialHeader") // the name only; the pipeline asks the origins before sending it
    val header: String = DEFAULT_HEADER,
    /** The error code of a refusal. */
    val mismatchCode: String = DEFAULT_MISMATCH_CODE,
    /** By module name (`chat`, `profiles`): true sends the header to its service, false does not; neither asks it. */
    val services: Map<String, Boolean> = emptyMap(),
    /** Whether a service whose flag could not be read gets the header; not one on another origin than the page, which takes [services]. */
    val whenUnknown: Boolean = false,
) {
    /** Holder of the defaults. */
    public companion object {
        /** The header's default name. */
        @Suppress("StapelCredentialHeader") // the public name of the header; nothing is sent here
        public const val DEFAULT_HEADER: String = EXPECTED_ACCOUNT_HEADER

        /** The default error code. */
        public const val DEFAULT_MISMATCH_CODE: String = "error.409.account_mismatch"

        /**
         * What a server answers to an empty or malformed id. It reaches the caller as the operation's own refusal:
         * it says nothing about who is signed in, and the request is not repeated.
         */
        public const val INVALID_CODE: String = "error.400.expected_account_invalid"

        /** The query parameter that names the account when a socket is opened. */
        public const val DEFAULT_SOCKET_PARAMETER: String = "expected_account"

        /** The flag under `capabilities` of a service's `GET <prefix>api/version/` that says it checks the header. */
        public const val CAPABILITY: String = "expected_account"
    }
}
