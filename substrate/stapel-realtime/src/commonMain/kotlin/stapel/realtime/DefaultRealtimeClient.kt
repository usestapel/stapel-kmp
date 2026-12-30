@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.realtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import stapel.network.CredentialTarget
import stapel.network.ExpectedAccountServices
import stapel.network.IdentityVerdict
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCredential
import stapel.runtime.error
import stapel.wire.sameAccount
import kotlin.coroutines.ContinuationInterceptor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

internal class DefaultRealtimeClient(
    private val deps: RealtimeDependencies,
    private val config: RealtimeConfig,
) : RealtimeClient {
    /** One thread of the scope's dispatcher: every piece of mutable state below is confined to it. */
    private val confined: CoroutineDispatcher =
        (deps.scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher)?.limitedParallelism(1)
            ?: error("the realtime scope needs a CoroutineDispatcher")

    private val serial: CoroutineScope =
        CoroutineScope(deps.scope.coroutineContext + SupervisorJob(deps.scope.coroutineContext[Job]) + confined)

    /** Touched only on [serial]. */
    private val subs = LinkedHashMap<String, Sub>()

    /** Stream keys with a live subscription; updated atomically so a duplicate is refused synchronously. */
    private val names = MutableStateFlow<Set<String>?>(emptySet())
    private val _state = MutableStateFlow(RealtimeState())
    override val state: StateFlow<RealtimeState> = _state.asStateFlow()

    private var disposed = false
    private var everConnected = false
    private var firstAttemptAt: Instant? = null
    private var downSince: Instant? = null
    private var refusedAt: Instant? = null
    private var refreshesInFlight = 0
    private var watch: Job? = null

    override fun subscribe(
        stream: String,
        url: String,
        lastSeq: () -> Long,
        onFrame: suspend (RealtimeFrame) -> Unit,
    ): RealtimeSubscription {
        while (true) {
            val current = names.value
            check(current != null) { "the realtime client is closed" }
            check(stream !in current) { "stream $stream already has a subscription" }
            if (names.compareAndSet(current, current + stream)) break
        }
        val sub = Sub(stream, url, lastSeq, onFrame)
        serial.launch {
            if (disposed) return@launch
            subs[stream] = sub
            sub.job = launch { sub.run() }
        }
        return sub
    }

    override fun reconnect() {
        serial.launch {
            if (disposed) return@launch
            for (sub in subs.values) {
                if (sub.opened) continue
                sub.attempt = 0
                sub.refreshArmed = true
                sub.mismatchedAt = null
                sub.wake.trySend(Unit)
            }
        }
    }

    override fun close() {
        if (names.getAndUpdate { null } == null) return
        serial.launch {
            disposed = true
            val all = subs.values.toList()
            subs.clear()
            all.forEach { it.shutdown() }
            watch?.cancel()
            publish()
        }
    }

    // ---- aggregate state ---------------------------------------------------------------------------------

    private fun now(): Instant = deps.clock.now()

    private fun publish() {
        if (disposed) {
            _state.value = RealtimeState(connection = ConnectionState.Closed, everConnected = everConnected)
            return
        }
        val all = subs.values
        // A stream renewing its credential is between two sockets on purpose: it counts as connected.
        val connected = all.any { it.opened || it.renewing }
        val reconnecting = all.any { !it.opened && !it.renewing && it.status.value.state == StreamState.Reconnecting }
        val connecting = all.any { !it.opened && !it.renewing && it.status.value.state == StreamState.Connecting }
        val refused = all.firstOrNull { it.status.value.state == StreamState.Refused }?.status?.value
        val attempt = all.maxOfOrNull { it.attempt } ?: 0
        var connection = when {
            connected -> ConnectionState.Open
            reconnecting -> ConnectionState.Reconnecting
            connecting -> ConnectionState.Connecting
            refused != null -> ConnectionState.Refused
            else -> ConnectionState.Idle
        }
        if (refreshesInFlight > 0 && connection != ConnectionState.Refused) connection = ConnectionState.Reconnecting
        val at = now()
        if (connected) downSince = null else if (downSince == null && all.isNotEmpty()) downSince = at
        if (connection == ConnectionState.Refused) refusedAt = refusedAt ?: at else refusedAt = null
        val degradation = when {
            connection == ConnectionState.Refused -> RealtimeDegradation(
                RealtimeDegradation.Kind.Refused,
                refusedAt ?: at,
                attempt,
                refused?.reason ?: refused?.refusal?.name,
            )
            connected || all.isEmpty() -> null
            !everConnected -> firstAttemptAt?.let { first ->
                if (attempt >= config.neverConnectedAttempts || at - first >= config.neverConnectedAfter) {
                    RealtimeDegradation(RealtimeDegradation.Kind.NeverConnected, first, attempt)
                } else {
                    null
                }
            }
            else -> downSince?.takeIf { at - it >= config.reconnectingLongAfter }
                ?.let { RealtimeDegradation(RealtimeDegradation.Kind.ReconnectingLong, it, attempt) }
        }
        _state.value = RealtimeState(
            connection = connection,
            refreshing = refreshesInFlight > 0,
            everConnected = everConnected,
            attempt = attempt,
            refusal = if (connection == ConnectionState.Refused) refused?.refusal else null,
            reason = if (connection == ConnectionState.Refused) refused?.reason else null,
            degradation = degradation,
        )
        armWatch(connected, connection, degradation, at)
    }

    /** Silence produces no event, so the next threshold is scheduled explicitly. */
    private fun armWatch(connected: Boolean, connection: ConnectionState, degradation: RealtimeDegradation?, at: Instant) {
        watch?.cancel()
        watch = null
        if (connected || connection == ConnectionState.Refused || degradation != null || subs.isEmpty()) return
        val deadline = if (everConnected) {
            downSince?.plus(config.reconnectingLongAfter)
        } else {
            firstAttemptAt?.plus(config.neverConnectedAfter)
        } ?: return
        val wait = deadline - at
        if (!wait.isPositive()) return
        watch = serial.launch {
            delay(wait)
            publish()
        }
    }

    init {
        serial.launch {
            deps.authenticator.identityChanges.collect {
                val (bearers, others) = subs.values.partition { it.withBearer }
                // Before anything is waited for: an account that is back a moment later was gone all the same.
                val caller = deps.authenticator.caller()?.accountId
                others.forEach { it.evict(caller) }
                if (bearers.isNotEmpty()) {
                    val now = (deps.authenticator.credential() as? SessionCredential.Bearer)?.accountId
                    bearers.forEach { it.evict(now) }
                }
            }
        }
    }

    /** The question about the identity that is open now: every stream that fails meanwhile takes its answer. */
    private var question: Deferred<IdentityVerdict>? = null
    private var questionSession: Long? = null

    private suspend fun identityOf(refused: SessionCredential): IdentityVerdict {
        val open = question?.takeIf { it.isActive && questionSession == refused.session }
            ?: serial.async { deps.authenticator.recheckIdentity(refused) }.also {
                question = it
                questionSession = refused.session
            }
        return open.await()
    }

    // ---- one stream ----------------------------------------------------------------------------------------

    private sealed interface Outcome {
        class Retry(val reason: String?) : Outcome
        class Refuse(val refusal: RealtimeRefusal, val reason: String?) : Outcome
        class Unauthenticated(val failedToken: String?, val handshake: Boolean) : Outcome

        /**
         * The socket did not open, or was closed over the account it named. Under a cookie session that may be because
         * the cookies are another account's, and a browser is not told: the session is asked before the next attempt.
         */
        class Doubtful(val reason: String?, val mismatch: Boolean = false, val unanswered: Boolean = false) : Outcome

        /** The credential was renewed ahead of its expiry: reconnect at once with the new one. */
        object Renew : Outcome
    }

    private inner class Sub(
        override val stream: String,
        url: String,
        private val lastSeq: () -> Long,
        private val onFrame: suspend (RealtimeFrame) -> Unit,
    ) : RealtimeSubscription {
        private val statusState = MutableStateFlow(StreamStatus(stream))
        var job: Job? = null
        var socket: RealtimeSocket? = null
        var opened = false
        var everOpened = false
        var attempt = 0
        var refreshArmed = true

        /** When a 4409 came since the last `welcome`, though the session said that the account is still the same. */
        var mismatchedAt: Instant? = null

        var cursor = 0L
        var kickReason: String? = null

        /** Between the socket left for a renewed credential and the next one's catch-up (rule 8). */
        var renewing = false
        val wake = Channel<Unit>(Channel.CONFLATED)
        private var closed = false
        private var closing = false

        override val status: StateFlow<StreamStatus> get() = statusState

        fun setStatus(transform: (StreamStatus) -> StreamStatus) {
            statusState.value = transform(statusState.value).copy(cursor = cursor)
        }

        fun resumeCursor(): Long {
            cursor = maxOf(cursor, lastSeq())
            return cursor
        }

        /** The credential of the current attempt: a refresh is asked for it, so another session's never answers it. */
        private var attemptCredential: SessionCredential? = null

        /** The account that subscribed; where nobody was known then, the one of its first credential. */
        private var maker: String? = deps.authenticator.caller()?.accountId?.ifBlank { null }

        /** Where the socket may open; null = outside the app's origins, refused before any handshake. */
        private val target: CredentialTarget? = deps.origins.target(url)?.takeIf { it.isSocket }

        suspend fun run() {
            while (true) {
                if (target == null) {
                    refuseAndWait(RealtimeRefusal.ForeignOrigin, null)
                    continue
                }
                if (!renewing) {
                    setStatus {
                        it.copy(state = if (everOpened) StreamState.Reconnecting else StreamState.Connecting, attempt = attempt)
                    }
                }
                if (firstAttemptAt == null) firstAttemptAt = now()
                publish()
                // From here on a change of the account ends this attempt, whichever step it lands in: [maker] is known before
                // the first wait that a change can land in.
                evicted = false
                callerNamed = deps.authenticator.caller()?.accountId != null
                val named = namesAccount(deps.authenticator.credential().also(::subscribedAs))
                // Whether the service is told may have been asked: the credential is read after that.
                val credential = deps.authenticator.credential().also(::subscribedAs)
                if (!mayOpenWith(credential)) {
                    renewing = false
                    refuseAndWait(RealtimeRefusal.Session, null)
                    continue
                }
                // This attempt is what an earlier wake asked for; one after an eviction asks for the attempt after this.
                if (!evicted) wake.tryReceive()
                attemptCredential = credential
                // The stamp names the credential to the single-flight refresh; for a bearer it is the token.
                val token = credential?.stamp
                val bearer = (credential as? SessionCredential.Bearer)?.token
                val outcome = when (val opened = handshake(SocketRequest(if (named) addressed(target, credential) else target, bearer))) {
                    null -> Outcome.Refuse(RealtimeRefusal.Protocol, null)
                    is SocketOpen.Opened -> session(opened.socket, token)
                    is SocketOpen.Rejected ->
                        // Under a cookie session a mismatch is a 403 as well: whose it is comes first.
                        if (credential !is SessionCredential.Cookies && (opened.status == 401 || opened.status == 403)) {
                            Outcome.Unauthenticated(token, handshake = true)
                        } else {
                            Outcome.Doubtful("http_${opened.status}")
                        }
                    is SocketOpen.Failed -> Outcome.Doubtful(null, unanswered = true)
                }
                renewing = outcome === Outcome.Renew
                when (outcome) {
                    is Outcome.Retry -> backoff(outcome.reason)
                    is Outcome.Refuse -> refuseAndWait(outcome.refusal, outcome.reason)
                    is Outcome.Unauthenticated -> reauthenticate(outcome)
                    is Outcome.Doubtful -> reidentify(outcome, credential)
                    Outcome.Renew -> Unit
                }
            }
        }

        /** Null: the transport threw, so it cannot make this handshake at all; a failed one is [SocketOpen.Failed]. */
        private suspend fun handshake(request: SocketRequest): SocketOpen? = try {
            deps.transport.open(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deps.logger.error(TAG, e) { "no socket for a stream of ${stream.substringBefore(':')}: the transport cannot open this request" }
            null
        }

        private fun subscribedAs(credential: SessionCredential?) {
            if (maker == null) maker = credential?.accountId?.ifBlank { null }
        }

        /**
         * Whether a socket may go out with [credential]. A browser attaches its cookies to every handshake, so one without
         * the credential that was due is authenticated as whoever those cookies are of, and the server cannot tell.
         */
        @Suppress("StapelSessionFallback") // compared with, never fallen back to
        private fun mayOpenWith(credential: SessionCredential?): Boolean = when {
            // The app declared that it has no sessions: no credential is due.
            deps.authenticator === RequestAuthenticator.None -> true
            // The subscription is the first account's: it does not come back as another one, nor signed out.
            maker != null -> sameAccount(credential?.accountId, maker)
            // A bearer that names no account is sent; cookies of nobody known, or no session at all, are not.
            else -> credential is SessionCredential.Bearer
        }

        private var evicted = false

        /** The authenticator says whose the session is ([RequestAuthenticator.caller]): from here on nobody is an answer too. */
        private var callerNamed = false
        private var events: Channel<SocketEvent>? = null

        /** Its last attempt went out with a bearer, and no caller was ever named: the bearer says whose the session is. */
        val withBearer: Boolean get() = !callerNamed && attemptCredential is SessionCredential.Bearer

        /** The session became another account's or nobody's: an open socket of the former one ends now. */
        fun evict(now: String?) {
            val opened = maker
            if (opened == null) {
                // Refused for want of an account: the first one that is named is this subscription's.
                if (now != null) wake.trySend(Unit)
                return
            }
            if (sameAccount(now, opened)) {
                // Back: what its absence refused, or is about to refuse, is tried again; [mayOpenWith] decides as whom.
                if (evicted || statusState.value.refusal == RealtimeRefusal.Session) wake.trySend(Unit)
                return
            }
            evicted = true
            mismatchedAt = null
            events?.trySend(SocketEvent.Closed(null, null))
        }

        /** The session this attempt was made in is another account's or nobody's now: the socket is the former one's. */
        private fun overtaken(): Boolean {
            if (evicted) return true
            val opened = maker ?: return false
            return callerNamed && !sameAccount(deps.authenticator.caller()?.accountId, opened)
        }

        /** Whether the stream's service is told the account: the switch its writes follow, never one of the socket's own. */
        private suspend fun namesAccount(credential: SessionCredential?): Boolean {
            if (config.expectedAccountParameter == null || credential?.accountId.isNullOrBlank()) return false
            val wait = if (credential is SessionCredential.Cookies) ExpectedAccountServices.COOKIE_WAIT else Duration.ZERO
            return deps.expectedAccount?.tells(stream.substringBefore(':'), wait = wait) == true
        }

        /** [target] naming the account of [credential], where the session names one. */
        private fun addressed(target: CredentialTarget, credential: SessionCredential?): CredentialTarget {
            val parameter = config.expectedAccountParameter ?: return target
            val account = credential?.accountId?.takeIf { it.isNotBlank() } ?: return target
            return target.expectingAccount(parameter, account)
        }

        /** No attempt is made before the session answered; a question without an answer is asked again after the backoff. */
        private suspend fun reidentify(outcome: Outcome.Doubtful, refused: SessionCredential?) {
            if (refused !is SessionCredential.Cookies) {
                // A bearer is whose it is: there is nobody to ask.
                if (outcome.mismatch) return refuseAndWait(RealtimeRefusal.Session, null)
                backoff(outcome.reason)
                if (outcome.unanswered && refused is SessionCredential.Bearer) renewStale(refused)
                return
            }
            val refusedAt = now()
            // A device that slept in between goes on with a new count: what the first one was about may be long over.
            if (outcome.mismatch && mismatchedAt?.let { refusedAt - it < MISMATCH_WITHIN } == true) {
                // Server and session contradict each other, and the one reconnect is spent.
                refuseAndWait(RealtimeRefusal.Session, null)
                mismatchedAt = null
                return
            }
            // 4409 is said about cookies the server read: they are another account's now, whatever the answer turns out to be.
            setStatus {
                if (outcome.mismatch) it.copy(state = StreamState.Refused, refusal = RealtimeRefusal.Session) else it.copy(state = StreamState.Reconnecting)
            }
            publish()
            var waited = false
            while (true) {
                when (identityOf(refused)) {
                    IdentityVerdict.Same -> {
                        if (outcome.mismatch) {
                            mismatchedAt = refusedAt
                            setStatus { it.copy(refusal = null) }
                        }
                        if (!waited) backoff(outcome.reason)
                        return
                    }
                    IdentityVerdict.Changed -> {
                        refuseAndWait(RealtimeRefusal.Session, null)
                        return
                    }
                    IdentityVerdict.Unknown -> {
                        backoff(outcome.reason, state = if (outcome.mismatch) StreamState.Refused else StreamState.Reconnecting)
                        waited = true
                    }
                }
            }
        }

        /**
         * A browser reports a refused handshake as any failed connection, so an expired bearer would be offered for ever: one
         * at its expiry is refreshed before the next attempt. One question per backoff; without a verdict nobody is signed out.
         */
        private suspend fun renewStale(offered: SessionCredential.Bearer) {
            val expiry = deps.credentialExpiry.expiresAt(offered.token) ?: return
            while (expiry - now() <= config.renewBeforeExpiry) {
                when (askRefresh(offered, offered.token)) {
                    is RefreshVerdict.Refreshed -> return
                    RefreshVerdict.SessionEnded, RefreshVerdict.NoSession -> return refuseAndWait(RealtimeRefusal.Session, null)
                    RefreshVerdict.Unavailable, is RefreshVerdict.Deferred -> {
                        // Still valid for a moment: it may be tried.
                        if (expiry > now()) return
                        backoff(null)
                    }
                }
            }
        }

        private suspend fun askRefresh(credential: SessionCredential?, token: String?): RefreshVerdict {
            refreshesInFlight += 1
            publish()
            return try {
                credential?.let { deps.authenticator.refresh(it) } ?: deps.authenticator.refresh(token)
            } finally {
                refreshesInFlight -= 1
            }
        }

        private suspend fun backoff(reason: String?, state: StreamState = StreamState.Reconnecting) {
            attempt += 1
            setStatus { it.copy(state = state, attempt = attempt, reason = reason) }
            publish()
            val woken = withTimeoutOrNull(config.backoff.delay(attempt, deps.random)) { wake.receive() }
            if (woken != null) attempt = 0
        }

        private suspend fun refuseAndWait(refusal: RealtimeRefusal, reason: String?) {
            setStatus { it.copy(state = StreamState.Refused, refusal = refusal, reason = reason) }
            publish()
            wake.receive()
            kickReason = null
            setStatus { it.copy(refusal = null, reason = null) }
        }

        private suspend fun reauthenticate(outcome: Outcome.Unauthenticated) {
            if (!refreshArmed) {
                // A refresh was already spent and the server refused again without a `welcome` between.
                refuseAndWait(if (outcome.handshake) RealtimeRefusal.HandshakeRefused else RealtimeRefusal.Session, null)
                return
            }
            refreshArmed = false
            setStatus { it.copy(state = StreamState.Reconnecting) }
            when (askRefresh(attemptCredential, outcome.failedToken)) {
                // One immediate retry with the fresh credential: no backoff, a person is looking at the screen.
                is RefreshVerdict.Refreshed -> publish()
                // No verdict (network, 5xx, 429): not evidence the credential is dead. Back off and keep it armed.
                RefreshVerdict.Unavailable, is RefreshVerdict.Deferred -> {
                    refreshArmed = true
                    backoff(null)
                }
                RefreshVerdict.SessionEnded, RefreshVerdict.NoSession -> refuseAndWait(RealtimeRefusal.Session, null)
            }
        }

        private suspend fun session(socket: RealtimeSocket, token: String?): Outcome {
            if (overtaken()) {
                // The handshake was under way when the account changed: nothing is said on it.
                withContext(NonCancellable) { socket.close() }
                return Outcome.Refuse(RealtimeRefusal.Session, null)
            }
            this.socket = socket
            opened = true
            everOpened = true
            everConnected = true
            try {
                // `hello` is the subscribe: the server re-runs authorize() on every one.
                socket.send(RealtimeWire.hello(stream, resumeCursor()))
                publish()
                return coroutineScope {
                    // The socket is read by its own coroutine: a timer below never cancels a pending
                    // platform receive (NSURLSessionWebSocketTask drops the message of a cancelled one).
                    val inbound = Channel<SocketEvent>(Channel.UNLIMITED).also { events = it }
                    val pump = launch {
                        while (true) {
                            val event = socket.receive()
                            inbound.send(event)
                            if (event is SocketEvent.Closed) break
                        }
                    }
                    try {
                        converse(socket, token, inbound)
                    } finally {
                        pump.cancel()
                    }
                }
            } finally {
                this.socket = null
                events = null
                opened = false
                withContext(NonCancellable) { socket.close() }
            }
        }

        private suspend fun converse(socket: RealtimeSocket, token: String?, inbound: ReceiveChannel<SocketEvent>): Outcome {
            val silence = config.heartbeatInterval + config.heartbeatTimeout
            var renewAt = renewalDeadline(token)
            var heardAt = now()
            while (true) {
                val renewIn = renewAt?.let { it - now() }
                if (token != null && renewIn != null && !renewIn.isPositive()) {
                    renewAt = null
                    if (renewed(token)) return Outcome.Renew
                    continue
                }
                val quietLeft = silence - (now() - heardAt)
                if (!quietLeft.isPositive()) return Outcome.Retry("heartbeat_silence")
                val wait = if (renewIn != null) minOf(renewIn, quietLeft) else quietLeft
                val event = withTimeoutOrNull(wait) { inbound.receive() } ?: continue
                heardAt = now()
                if (overtaken()) return Outcome.Refuse(RealtimeRefusal.Session, null)
                when (event) {
                    is SocketEvent.Closed -> return closeOutcome(event, token)
                    is SocketEvent.Text -> {
                        val frame = RealtimeWire.decode(event.text) ?: continue
                        if (!deliver(socket, frame)) return Outcome.Retry("subscriber_failed")
                    }
                }
            }
        }

        /**
         * When to renew a socket opened with [token]: [RealtimeConfig.renewBeforeExpiry] before its expiry,
         * capped at [RENEW_SHARE] of the time it has left now; null when renewal is off, the expiry is unknown
         * or already past (the server refuses such a socket; rule 5 handles it).
         */
        private fun renewalDeadline(token: String?): Instant? {
            if (token == null || !config.renewBeforeExpiry.isPositive()) return null
            val expiry = deps.credentialExpiry.expiresAt(token) ?: return null
            val left = expiry - now()
            if (!left.isPositive()) return null
            return expiry - minOf(config.renewBeforeExpiry, left * RENEW_SHARE)
        }

        /** Asks the single-flight refresh for a credential other than [token]; false leaves the socket as it is. */
        private suspend fun renewed(token: String): Boolean {
            val verdict = attemptCredential?.let { deps.authenticator.refresh(it) } ?: deps.authenticator.refresh(token)
            val fresh = (verdict as? RefreshVerdict.Refreshed)?.accessToken ?: return false
            return fresh != token
        }

        private fun closeOutcome(event: SocketEvent.Closed, token: String?): Outcome {
            kickReason?.let { return Outcome.Refuse(RealtimeRefusal.Revoked, it) }
            if (event.code == CloseCodes.ACCOUNT_MISMATCH) return Outcome.Doubtful(event.reason, mismatch = true)
            return when (CloseCodes.disposition(event.code)) {
                CloseDisposition.Terminal -> Outcome.Refuse(
                    when (event.code) {
                        CloseCodes.STREAM_UNKNOWN -> RealtimeRefusal.StreamUnknown
                        CloseCodes.REVOKED -> RealtimeRefusal.Revoked
                        CloseCodes.PROTOCOL_ERROR -> RealtimeRefusal.Protocol
                        else -> RealtimeRefusal.Forbidden
                    },
                    event.reason,
                )
                CloseDisposition.Reauthenticate -> Outcome.Unauthenticated(token, handshake = false)
                CloseDisposition.Reconnect -> Outcome.Retry(event.reason)
            }
        }

        /** Returns false when the subscriber failed to take a frame (it is then replayed on a new socket). */
        private suspend fun deliver(socket: RealtimeSocket, frame: RealtimeFrame): Boolean {
            when (frame.type) {
                RealtimeProtocol.PING -> {
                    socket.send(RealtimeWire.pong(frame.stream ?: stream))
                    return true
                }
                RealtimeProtocol.PONG -> return true
            }
            // Socket-per-stream: a frame for another stream is not ours.
            if (frame.stream != null && frame.stream != stream) return true
            val seq = frame.envelopeSeq
            val journal = seq != null && !frame.signal
            if (journal && seq <= cursor) return true // replay/live overlap
            when (frame.type) {
                RealtimeProtocol.WELCOME -> {
                    // The backoff resets here, not on open: an accepted-then-refused handshake proved nothing.
                    attempt = 0
                    refreshArmed = true
                    mismatchedAt = null
                    val ephemeral = (frame.payload["ephemeral"] as? JsonPrimitive)?.booleanOrNull == true
                    // A renewal's catch-up is the few frames of the swap: the stream stays Live through it.
                    val keepLive = ephemeral || renewing
                    if (ephemeral) renewing = false
                    setStatus {
                        it.copy(
                            state = if (keepLive) StreamState.Live else StreamState.Replaying,
                            attempt = 0,
                            refusal = null,
                            reason = null,
                            gap = null,
                            serverSeq = readLong(frame.payload["server_seq"]),
                        )
                    }
                    publish()
                }
                RealtimeProtocol.REPLAY ->
                    if (!renewing && statusState.value.state != StreamState.Replaying) setStatus { it.copy(state = StreamState.Replaying) }
                RealtimeProtocol.REPLAY_DONE -> {
                    renewing = false
                    setStatus { it.copy(state = StreamState.Live, serverSeq = readLong(frame.payload["up_to_seq"]) ?: it.serverSeq) }
                    publish()
                }
                RealtimeProtocol.RESYNC -> {
                    renewing = false
                    setStatus {
                        it.copy(
                            state = StreamState.Resync,
                            gap = readLong(frame.payload["gap"]),
                            serverSeq = readLong(frame.payload["server_seq"]),
                        )
                    }
                    publish()
                }
                RealtimeProtocol.KICK -> {
                    // The reason arrives before the close (4410); the close carries none.
                    val reason = (frame.payload["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    kickReason = reason ?: "access_revoked"
                }
            }
            try {
                onFrame(frame)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return false
            }
            if (journal) {
                cursor = seq
                setStatus { it }
            }
            return true
        }

        override suspend fun send(type: String, payload: JsonObject): Boolean = withContext(confined) {
            val open = socket?.takeIf { opened && !overtaken() } ?: return@withContext false
            open.send(RealtimeWire.encode(type, payload, stream))
        }

        override suspend fun resubscribe(): Boolean = withContext(confined) {
            val open = socket?.takeIf { opened && !overtaken() } ?: return@withContext false
            open.send(RealtimeWire.hello(stream, resumeCursor()))
        }

        override fun close() {
            if (closing) return
            closing = true
            // The key is released now, so the same stream can be subscribed again at once (a screen
            // reopened); the old socket is torn down on the confined thread before the new one connects.
            names.update { it?.minus(stream) }
            serial.launch {
                if (subs[stream] === this@Sub) subs.remove(stream)
                shutdown()
                publish()
            }
        }

        fun shutdown() {
            if (closed) return
            closed = true
            job?.cancel()
            statusState.value = statusState.value.copy(state = StreamState.Closed)
        }
    }

    private companion object {
        /** The largest share of a credential's remaining life spent before renewing it (rule 8). */
        const val RENEW_SHARE: Double = 0.25

        const val TAG: String = "stapel.realtime"

        /** Two 4409s closer than this are one contradiction. */
        val MISMATCH_WITHIN: Duration = 1.minutes
    }
}
