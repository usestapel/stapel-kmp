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
 * idempotency key yet.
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

/** Configuration of the pipeline and its engine. */
public data class NetworkConfig(
    /** Default time limits per exchange. */
    val timeouts: TimeoutPolicy = TimeoutPolicy(),
    /** Transport retry policy. */
    val retry: RetryPolicy = RetryPolicy(),
    /** Certificate pins (none by default). */
    val pins: CertificatePins = CertificatePins.None,
    /**
     * How a write names the account it was made as, and to which services; null sends no such header and handles
     * no such refusal. For a web app whose API is on another origin it is off until that API has [ExpectedAccount.header] in
     * its `Access-Control-Allow-Headers` and [ExpectedAccount.services] turns it on: in that order, for without the first
     * the browser refuses every write.
     */
    val expectedAccount: ExpectedAccount? = ExpectedAccount(),
)

/**
 * The names of the expected-account check, in one place. A write made as an account carries its id in [header],
 * as the server gave it; a server that knows the header refuses the write with [mismatchCode] when the request
 * authenticated as another account, as a guest or as nobody, and one that does not ignores it.
 *
 * Which calls carry it: every write of a [stapel.wire.DeferredWrite] (any call under a [stapel.wire.CallAccount]),
 * and an ordinary write whose operation requires a session. Reads do not, "who am I" among them, nor do operations
 * open to a visitor: every sign-in and the token refresh are among those, and they are what changes the account.
 *
 * Which services get it ([ExpectedAccountServices], which also shows the outcome): by itself, one that says it checks it
 * (`capabilities.expected_account` at its `api/version/`) and is reached without CORS, from outside a browser or from a
 * page of its own origin. [services] decides for a module without asking, and is the only way on for a page whose API is
 * on another origin. A service that did not say gets it only with [whenUnknown].
 *
 * A refusal makes the session ask whose it is ([RequestAuthenticator.recheckIdentity]). Still the same account: the
 * write is repeated once. Otherwise it ends as `TransportFailure.Unauthenticated`, never repeated as the other one.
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
