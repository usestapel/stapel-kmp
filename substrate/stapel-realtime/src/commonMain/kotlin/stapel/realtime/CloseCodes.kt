package stapel.realtime

import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The fleet's WebSocket close codes, mirrored from the backend substrate (`stapel_realtime.close_codes`).
 * Each mirrors the HTTP status it corresponds to.
 */
public object CloseCodes {
    /** The client sent frames that are not v1 envelopes, repeatedly, or named a malformed expected account. A defect of the client: terminal. */
    public const val PROTOCOL_ERROR: Int = 4400

    /** No or invalid credential, or the token's `exp` passed while the socket was open. Not terminal. */
    public const val UNAUTHENTICATED: Int = 4401

    /** `authorize()` said no for this stream (at connect or on a re-check). Terminal. */
    public const val FORBIDDEN: Int = 4403

    /** The URL named no servable stream. Terminal. */
    public const val STREAM_UNKNOWN: Int = 4404

    /** No `pong` inside the heartbeat window. */
    public const val HEARTBEAT_TIMEOUT: Int = 4408

    /**
     * The socket authenticated as another account than the one it was opened as
     * ([RealtimeConfig.expectedAccountParameter]). Neither terminal nor retried blindly: the session is asked first.
     */
    public const val ACCOUNT_MISMATCH: Int = 4409

    /** Rights withdrawn while connected; a `kick` frame precedes it. Terminal. */
    public const val REVOKED: Int = 4410

    /** The client could not keep up; the per-socket send queue overflowed. */
    public const val OVERFLOW: Int = 4413

    /** The tenant's data home could not be resolved. */
    public const val DATA_HOME_UNAVAILABLE: Int = 4503

    /** Closes a client must not retry with the same credential (`TERMINAL_CLOSE_CODES`). */
    public val TERMINAL: Set<Int> = setOf(FORBIDDEN, STREAM_UNKNOWN, REVOKED)

    /** What a client does about [code]. */
    public fun disposition(code: Int?): CloseDisposition = when {
        code == UNAUTHENTICATED -> CloseDisposition.Reauthenticate
        code != null && (code in TERMINAL || code == PROTOCOL_ERROR) -> CloseDisposition.Terminal
        else -> CloseDisposition.Reconnect
    }
}

/** The three answers to a close code; collapsing any two of them is a known production defect. */
public enum class CloseDisposition {
    /** A verdict: asking again with the same credential changes nothing. */
    Terminal,

    /** The credential is stale: refresh it once (single-flight), reconnect, and only then refuse. */
    Reauthenticate,

    /** A fault: back off with full jitter and try again, with no attempt budget. */
    Reconnect,
}

/**
 * Reconnect timing: exponential, capped, full jitter (a uniform draw over the whole window), so a fleet of
 * clients that dropped on one server blip does not return as one wave. There is deliberately no attempt
 * limit: `reconnecting` is a state a UI shows, not a budget that quietly runs out.
 *
 * @property base the first window, doubled per consecutive failure.
 * @property max the ceiling of the window.
 */
public data class BackoffPolicy(
    val base: Duration = 1.seconds,
    val max: Duration = 30.seconds,
) {
    init {
        require(base.isPositive() && max >= base) { "backoff needs 0 < base <= max" }
    }

    /** The delay before retry number [attempt] (1-based), drawn from [random]; never below one millisecond. */
    public fun delay(attempt: Int, random: Random): Duration {
        val shift = (attempt - 1).coerceIn(0, 30)
        val windowMs = minOf(base.inWholeMilliseconds.toDouble() * (1L shl shift), max.inWholeMilliseconds.toDouble())
        return maxOf(1.0, kotlin.math.round(windowMs * random.nextDouble())).toLong().milliseconds
    }
}
