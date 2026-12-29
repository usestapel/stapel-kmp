@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.realtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import stapel.config.urlForMessage
import stapel.network.ExpectedAccount
import stapel.network.ExpectedAccountServices
import stapel.network.CredentialOrigins
import stapel.network.RequestAuthenticator
import stapel.network.SessionCredential
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.network.resolveUrl
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The realtime runtime: owns every socket the app has open, resumes each stream by its envelope cursor,
 * answers the heartbeat, and turns close codes into the three answers a client may give (retry, refresh the
 * credential once, or stop).
 *
 * Rules it keeps (each has a test in this module):
 *
 * 1. Every (re)connect opens with `hello{last_seq}` carrying the highest envelope seq the stream holds,
 *    read fresh from the subscriber at connect time (the consumer may have advanced over REST meanwhile).
 * 2. Journal frames at or below the cursor are dropped (the replay/live overlap is invisible); a signal that
 *    carries a `seq` is delivered but never moves the cursor. The cursor moves only after the subscriber
 *    took the frame; a subscriber that throws gets the frame replayed on a fresh socket.
 * 3. A server `ping` is answered with a `pong` at once; silence longer than heartbeat + timeout drops the
 *    socket and reconnects.
 * 4. `resync` is a state, not an error: the subscriber re-hydrates over REST and calls
 *    [RealtimeSubscription.resubscribe].
 * 5. 4400/4403/4404/4410 stop the stream ([StreamState.Refused]); 4401 (or, with a bearer, a refused upgrade, HTTP 401/403) spends
 *    one single-flight refresh of the credential and reconnects at once; a second one without a `welcome`
 *    in between refuses. A refresh without a verdict backs off and keeps the refresh armed.
 * 6. Everything else reconnects with full-jitter backoff and no attempt budget; the backoff resets on
 *    `welcome`, not on the socket opening.
 * 7. Silence is named: [RealtimeState.degradation] says `NeverConnected` (this client never had an open
 *    socket), `ReconnectingLong` (it had one and has been down long), or `Refused`.
 * 8. Renewal ahead of expiry: an open socket whose credential expires ([CredentialExpiry]) asks the
 *    authenticator for a refresh [RealtimeConfig.renewBeforeExpiry] before that moment (at most a quarter
 *    of the time it had left when the socket opened) and, given a new credential, reconnects with it and
 *    `hello{cursor}`; the stream stays `Live` through the swap. No verdict, or the same credential, leaves
 *    the socket as it is: the server's 4401 then takes rule 5's path.
 * 9. A socket names the account it is opened as ([RealtimeConfig.expectedAccountParameter]) to a service that is told it
 *    with its writes ([RealtimeDependencies.expectedAccount]). A server refuses another
 *    account's cookies with a 403 before the upgrade, which a browser reports as any failed connection, or with 4409.
 *    So under a cookie session every failed open and 4409 first ask the session whose it
 *    is ([RequestAuthenticator.recheckIdentity]; one question at a time, shared by all streams): the same account
 *    reconnects by rule 6, another one or nobody refuses with [RealtimeRefusal.Session], and without an answer nothing
 *    is opened: the question is asked again after the backoff. After 4409 the stream is refused at once, before the
 *    answer; only "the same account" brings it back. Such a stream is never reopened as another account, and an open
 *    socket is closed when the session becomes another account's or nobody's
 *    ([RequestAuthenticator.identityChanges]); its owner subscribes anew. A bearer session has nobody to ask: 4409 refuses, everything else is rules 5 and 6.
 * 10. No socket goes out without the credential that is due, because a browser attaches its cookies to every handshake and the
 *    server would take it for whoever those are of. While a bearer session has no token, or a cookie session no known account,
 *    there is no handshake and the stream is [StreamState.Refused] with [RealtimeRefusal.Session]. A cookie subscription made
 *    before anybody was known opens by itself as the first account that is named, and one refused because its account left
 *    once that account is back ([RequestAuthenticator.identityChanges]); every other one after [reconnect]. A subscription is
 *    the first account's that was named, with bearers too ([SessionCredential.Bearer.accountId]): a credential of another one
 *    is as none. Only [RequestAuthenticator.None] (an app without sessions) opens sockets without a credential.
 * 11. A failed handshake whose bearer is at its expiry ([RealtimeConfig.renewBeforeExpiry]) is followed by a refresh before the
 *    next attempt: a browser does not say that the server refused it. One refresh per backoff; without a verdict an expired
 *    bearer is not offered again and nobody is signed out.
 *
 * Credential channel: the session's [RequestAuthenticator.credential]. A bearer travels as the
 * `Authorization: Bearer <token>` handshake header on Android, iOS and desktop (core's channel 1: never
 * ambient, so the backend's origin gate, which guards the cookie only, does not apply; out of URLs and access
 * logs) and as the `["bearer", <token>]` subprotocol in a browser (channel 2). A cookie session
 * (`SessionMode.HttpOnlyCookies`) sends nothing: the browser attaches the httpOnly cookies to the handshake
 * (channel 4) and the backend admits it by the page's `Origin`. A cookie session's expiry is not readable, so
 * rule 8 does not apply to it; its sockets are renewed through rule 5 (4401, one refresh, reconnect).
 *
 * Topology: one socket per stream, the shipped v1 server's shape (chat rows carry their own
 * `socket_path`). A stream has at most one subscription at a time.
 */
public interface RealtimeClient {
    /** The aggregate state a shell indicator renders. */
    public val state: StateFlow<RealtimeState>

    /**
     * Subscribes to [stream] at [url] (absolute `ws://`/`wss://`, within [RealtimeDependencies.origins]; any other
     * URL is [RealtimeRefusal.ForeignOrigin] and no handshake is sent). Nothing connects before this call.
     *
     * @param lastSeq the highest envelope seq the subscriber holds, asked at every connect (never a
     *   payload seq).
     * @param onFrame receives every frame of the stream except heartbeats, in order; the cursor moves
     *   after it returns.
     * @throws IllegalStateException when [stream] already has a subscription or the client is closed.
     */
    public fun subscribe(
        stream: String,
        url: String,
        lastSeq: () -> Long = { 0L },
        onFrame: suspend (RealtimeFrame) -> Unit,
    ): RealtimeSubscription

    /** Try again now: clears refusals and cuts backoffs short. Open streams are left alone. */
    public fun reconnect()

    /** Tears every socket and subscription down; the client cannot be reused. Idempotent. */
    public fun close()
}

/** One stream's subscription. */
public interface RealtimeSubscription {
    /** The stream key. */
    public val stream: String

    /** This stream's state. */
    public val status: StateFlow<StreamStatus>

    /**
     * Sends a client frame on this stream's socket (`hello`/`ping`/`pong` are the protocol's; a module may
     * accept its own, as chat accepts `send`, `read`, `activity`). Returns false when no socket is open.
     */
    public suspend fun send(type: String, payload: JsonObject = JsonObject(emptyMap())): Boolean

    /** Sends a fresh `hello` with the subscriber's current cursor (after re-hydrating on `resync`). */
    public suspend fun resubscribe(): Boolean

    /** Drops this subscription and closes its socket. Idempotent. */
    public fun close()
}

/** Aggregate connection state. */
public enum class ConnectionState {
    /** Nothing subscribed. */
    Idle,

    /** The first connect of a stream is under way. */
    Connecting,

    /** At least one socket is open. */
    Open,

    /** Down and retrying (or refreshing the credential). */
    Reconnecting,

    /** A stream was refused and will not come back on its own. */
    Refused,

    /** The client was closed. */
    Closed,
}

/** A stream's state. */
public enum class StreamState {
    /** Not started. */
    Idle,

    /** First connect under way. */
    Connecting,

    /** Accepted; catching up on the journal. */
    Replaying,

    /** Current. */
    Live,

    /** Down and retrying. */
    Reconnecting,

    /** The gap exceeds the server's replay window: re-hydrate over REST, then resubscribe. */
    Resync,

    /** Refused; see [StreamStatus.refusal]. */
    Refused,

    /** Closed by the subscriber or the client. */
    Closed,
}

/** Why a stream will not come back on its own. */
public enum class RealtimeRefusal {
    /**
     * The credential is dead (4401 after a refresh, or the session ended), or nobody is known to be signed in, and then no
     * handshake was made (rule 10). The person signs in again.
     */
    Session,

    /**
     * The server refused the upgrade of a bearer session itself (HTTP 401/403 before `accept`), again after a refreshed
     * credential: a first-connect `authorize()` refusal, or a credential the server will not take.
     */
    HandshakeRefused,

    /** `authorize()` said no on an accepted socket (4403). */
    Forbidden,

    /** The URL names no servable stream (4404). */
    StreamUnknown,

    /** Rights withdrawn mid-socket (`kick`, 4410). */
    Revoked,

    /**
     * The server could not read what this client sent (4400), its account id included, or the transport threw instead of
     * opening (nothing was sent; the log says why): a defect to report, not to retry.
     */
    Protocol,

    /** The URL is not a socket URL of the app's own origins ([RealtimeDependencies.origins]); nothing was sent. */
    ForeignOrigin,
}

/**
 * One stream's status.
 *
 * @property stream the stream key.
 * @property state the stream's state.
 * @property refusal set only in [StreamState.Refused].
 * @property reason the server's own words when it gave any (a `kick` reason, a close reason).
 * @property attempt consecutive failed connects since the last `welcome`.
 * @property cursor the resume cursor (envelope seq) when this status was published.
 * @property gap how far behind the replay window the stream fell; set only in [StreamState.Resync].
 * @property serverSeq the server's tip from `welcome`, `replay_done` or `resync`.
 */
public data class StreamStatus(
    val stream: String,
    val state: StreamState = StreamState.Idle,
    val refusal: RealtimeRefusal? = null,
    val reason: String? = null,
    val attempt: Int = 0,
    val cursor: Long = 0L,
    val gap: Long? = null,
    val serverSeq: Long? = null,
)

/**
 * The aggregate state.
 *
 * @property connection what a shell indicator renders; never [ConnectionState.Idle] while [refreshing].
 * @property refreshing a credential refresh for a 4401 is in flight.
 * @property everConnected this client has had an open socket at least once.
 * @property attempt the highest consecutive-failure count across streams.
 * @property refusal the first refused stream's refusal, when [connection] is [ConnectionState.Refused].
 * @property reason that stream's reason.
 * @property degradation the named silence, or null while nothing is wrong or nothing is subscribed.
 */
public data class RealtimeState(
    val connection: ConnectionState = ConnectionState.Idle,
    val refreshing: Boolean = false,
    val everConnected: Boolean = false,
    val attempt: Int = 0,
    val refusal: RealtimeRefusal? = null,
    val reason: String? = null,
    val degradation: RealtimeDegradation? = null,
)

/**
 * "Live updates are not working, and this is the honest name for it." A UI renders the [kind]; it must not
 * render all three as one spinner.
 *
 * @property kind which silence.
 * @property since when it began on the client's clock.
 * @property attempts consecutive failed connects behind it.
 * @property reason the server's words, or the refusal's name.
 */
public data class RealtimeDegradation(
    val kind: Kind,
    val since: Instant,
    val attempts: Int,
    val reason: String? = null,
) {
    /** The three kinds of degradation. */
    public enum class Kind {
        /** This client never had an open socket: the deployment may never have worked here. */
        NeverConnected,

        /** It worked, then went away and stayed away. */
        ReconnectingLong,

        /** The server gave a verdict; retrying will not change it. */
        Refused,
    }
}

/**
 * Tunables; the defaults mirror the backend's (`HEARTBEAT_S` 25, `HEARTBEAT_TIMEOUT_S` 10) and the web
 * client's degradation thresholds.
 *
 * @property heartbeatInterval the server's ping interval.
 * @property heartbeatTimeout the grace on top of it before silence drops the socket.
 * @property backoff reconnect timing.
 * @property neverConnectedAttempts failed connects before a never-opened client is named.
 * @property neverConnectedAfter time since the first attempt before a never-opened client is named.
 * @property reconnectingLongAfter time down, after having been open, before it is named.
 * @property renewBeforeExpiry how long before the socket's credential expires it is renewed (rule 8),
 *   capped at a quarter of the time the credential had left when the socket opened; [Duration.ZERO]
 *   turns renewal off. After a failed handshake a bearer this close to its expiry is refreshed (rule 11).
 * @property expectedAccountParameter the query parameter that names the session's account when a socket is opened,
 *   so that a server can refuse one that authenticated as another ([CloseCodes.ACCOUNT_MISMATCH]). Sent to the
 *   services [RealtimeDependencies.expectedAccount] says; null sends none.
 */
public data class RealtimeConfig(
    val heartbeatInterval: Duration = 25.seconds,
    val heartbeatTimeout: Duration = 10.seconds,
    val backoff: BackoffPolicy = BackoffPolicy(),
    val neverConnectedAttempts: Int = 3,
    val neverConnectedAfter: Duration = 30.seconds,
    val reconnectingLongAfter: Duration = 60.seconds,
    val renewBeforeExpiry: Duration = 30.seconds,
    val expectedAccountParameter: String? = ExpectedAccount.DEFAULT_SOCKET_PARAMETER,
)

/**
 * Collaborators of a [RealtimeClient].
 *
 * @property transport opens sockets ([platformRealtimeTransport] in an app).
 * @property authenticator the session's authenticator: the bearer for the handshake and the single-flight
 *   refresh for 4401 (`SessionManager.authenticator`; [RequestAuthenticator.None] without sessions).
 * @property origins where a socket may open and carry the session (`apiOrigins(environment)`, stapel-network); a
 *   realtime host of its own is named there (`extraOrigins`).
 * @property scope the application scope; the client's work runs confined to one thread of its dispatcher.
 * @property clock time source for the degradation timestamps.
 * @property random jitter source for the backoff.
 * @property credentialExpiry when a bearer the socket was opened with expires ([CredentialExpiry.Jwt]
 *   reads its `exp`), for renewal ahead of the server's 4401; [CredentialExpiry.None] turns it off.
 * @property expectedAccount which services are told the account ([RealtimeConfig.expectedAccountParameter]): the instance
 *   the app's transport has, so that a service's sockets and its writes follow one switch. A stream's service is the first
 *   segment of its key (`chat:conv:7` is `chat`'s). Null tells none.
 * @property logger is told, as an error, of a transport that threw ([RealtimeRefusal.Protocol]).
 */
public class RealtimeDependencies(
    public val transport: RealtimeTransport,
    public val authenticator: RequestAuthenticator,
    public val origins: CredentialOrigins,
    public val scope: CoroutineScope,
    public val clock: Clock,
    public val random: Random,
    public val credentialExpiry: CredentialExpiry = CredentialExpiry.Jwt,
    public val expectedAccount: ExpectedAccountServices? = null,
    public val logger: StapelLogger = NoopLogger,
) {
    /** The constructor without a logger, for code compiled against it. */
    @Deprecated("Binary compatibility only.", level = DeprecationLevel.HIDDEN)
    public constructor(
        transport: RealtimeTransport,
        authenticator: RequestAuthenticator,
        origins: CredentialOrigins,
        scope: CoroutineScope,
        clock: Clock,
        random: Random,
        credentialExpiry: CredentialExpiry = CredentialExpiry.Jwt,
        expectedAccount: ExpectedAccountServices? = null,
    ) : this(transport, authenticator, origins, scope, clock, random, credentialExpiry, expectedAccount, NoopLogger)
}

/** Creates a realtime client. Plain function: usable without a DI container. */
public fun RealtimeClient(deps: RealtimeDependencies, config: RealtimeConfig = RealtimeConfig()): RealtimeClient =
    DefaultRealtimeClient(deps, config)

/**
 * The socket URL beside an HTTP base URL: `https://host/api` + `/ws/chat/7` → `wss://host/ws/chat/7`.
 *
 * @param path the module's path on that host; for one a server sent (`socket_path`) use [socketUrlOrNull].
 * @throws IllegalArgumentException when [httpBaseUrl] is not an absolute http(s) URL or [path] is not a path.
 */
public fun socketUrl(httpBaseUrl: String, path: String): String =
    requireNotNull(socketUrlOrNull(httpBaseUrl, path)) {
        "socketUrl needs an http(s) base URL and a path on it; base: ${urlForMessage(httpBaseUrl)}, path: ${urlForMessage(path)}"
    }

/**
 * [socketUrl] for a [path] that is server data: null when it is not a path (an absolute URL of any scheme and any
 * host, the base's own included, `//host/…`, a backslash). Report it; do not fall back to another path.
 */
public fun socketUrlOrNull(httpBaseUrl: String, path: String): String? {
    if (path.startsWith("//") || '\\' in path || resolveUrl(httpBaseUrl, path) == path) return null
    val http = resolveUrl(httpBaseUrl, "/" + path.trimStart('/')) ?: return null
    return if (http.startsWith("http")) "ws" + http.removePrefix("http") else null
}
