@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.network.internal

import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.config.urlForMessage
import stapel.network.CallEvent
import stapel.network.CredentialOrigins
import stapel.network.CredentialTarget
import stapel.network.CookieOwner
import stapel.network.ExpectedAccountServices
import stapel.network.HttpTransport
import stapel.network.lostKeptConnection
import stapel.network.IdentityVerdict
import stapel.network.NetworkConfig
import stapel.network.NetworkPlugin
import stapel.network.Recovery
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.RequestContext
import stapel.network.SessionCaller
import stapel.network.SessionCredential
import stapel.network.UnreachedReport
import stapel.network.VerificationHandler
import stapel.network.VerificationOutcome
import stapel.network.WireBody
import stapel.network.WireOutcome
import stapel.network.WirePart
import stapel.network.WireRequest
import stapel.network.isCredentialHeader
import stapel.network.isSessionHeader
import stapel.result.ErrorEnvelope
import stapel.result.ServerRefusal
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.classifyFailure
import stapel.result.isTransient
import stapel.runtime.Connectivity
import stapel.runtime.HttpCallEvent
import stapel.runtime.IdGenerator
import stapel.runtime.NetworkStatus
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.runtime.StapelTelemetry
import stapel.runtime.error
import stapel.runtime.info
import stapel.runtime.warn
import stapel.wire.ApiTransport
import stapel.wire.AuthRequirement
import stapel.wire.BinaryBody
import stapel.wire.BodyEncoding
import stapel.wire.CallAccount
import stapel.wire.ErrorDecoder
import stapel.wire.FormPart
import stapel.wire.OperationCall
import stapel.wire.sameAccount
import stapel.wire.OperationKind
import stapel.wire.OperationSpec
import stapel.wire.ResponseKind
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal const val VERIFICATION_TOKEN_HEADER = "X-Verification-Token"
internal const val REQUEST_ID_HEADER = "X-Request-ID"
internal const val AUTH_RECOVERY = "stapel.auth"
internal const val ACCOUNT_RECOVERY = "stapel.account"
internal const val SIGN_IN_SERVICE = "auth"
internal const val VERIFICATION_RECOVERY = "stapel.verification"

/** Everything the pipeline reads from its environment, as plain values (no config types). */
internal class PipelineEnvironment(
    /** Absolute URL of a canonical path on the endpoint answering a module (mount prefix rewritten). */
    val resolve: (module: String, path: String) -> String,
    /** Where the session's credential may go; a call elsewhere goes out without one. */
    val origins: CredentialOrigins,
    /** Headers sent on every request: User-Agent, Accept-Language, client hints. Evaluated per attempt. */
    val defaultHeaders: () -> List<Pair<String, String>>,
    val ids: IdGenerator,
    val clock: Clock,
    val connectivity: Connectivity?,
    val telemetry: StapelTelemetry,
    val random: Random,
)

/**
 * The one loop above the engine: decorate, send, and on failure let each recovery (refresh,
 * step-up, plug-ins) turn it into at most one retry; then the transport retry policy. Nothing
 * below retries on its own.
 */
internal class Pipeline(
    private val transport: HttpTransport,
    private val env: PipelineEnvironment,
    private val config: NetworkConfig,
    private val authenticator: RequestAuthenticator,
    private val verification: VerificationHandler?,
    plugins: List<NetworkPlugin>,
    private val json: Json,
    private val expectedAccounts: ExpectedAccountServices? = null,
    private val logger: StapelLogger = NoopLogger,
) : ApiTransport {
    private val plugins = plugins.sortedBy { it.order }

    init {
        val ids = plugins.map { it.id }
        require(ids.size == ids.toSet().size) { "duplicate network plug-in id in $ids" }
    }

    override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> =
        when (val outcome = run(spec, call)) {
            is Final.Failed -> StapelResult.Err(outcome.toError(spec))
            is Final.Succeeded -> decodeSuccess(spec, outcome.response)
        }

    override suspend fun <B, R, E : StapelError> download(
        spec: OperationSpec<B, Unit, E>,
        call: OperationCall<B>,
        consume: suspend (BinaryBody) -> R,
    ): StapelResult<R, E> = when (val outcome = run(spec, call)) {
        is Final.Failed -> StapelResult.Err(outcome.toError(spec))
        is Final.Succeeded -> StapelResult.Ok(consume(BufferedBinaryBody(outcome.response)))
    }

    override fun url(spec: OperationSpec<*, *, *>, call: OperationCall<*>): String =
        buildUrl(env.resolve(spec.module, spec.path), call.pathParams, call.query)

    private sealed interface Final {
        class Succeeded(val response: WireOutcome.Response) : Final

        /** [failure] is null when the server's refusal is decoded as the operation's domain error. */
        class Failed(val failure: TransportFailure?, val envelope: ErrorEnvelope?) : Final {
            fun <E : StapelError> toError(spec: OperationSpec<*, *, E>): E =
                if (failure != null) spec.errors.transport(failure) else spec.errors.domain(envelope!!)

            val code: String? get() = failure?.code?.value ?: envelope?.code?.value
        }
    }

    /** One failed attempt, classified once. */
    private class AttemptFailure(
        val failure: TransportFailure?,
        val envelope: ErrorEnvelope?,
        val requestSent: Boolean,
        val lostKeptConnection: Boolean = false,
    ) {
        /** What recoveries see: the transport failure, or the server refusal as such. */
        val error: StapelError get() = failure ?: ServerRefusal(envelope!!)

        fun final() = Final.Failed(failure, envelope)
    }

    private suspend fun run(spec: OperationSpec<*, *, *>, call: OperationCall<*>): Final {
        // Whose call this is, settled before anything is waited for.
        val made = currentCoroutineContext()[CallAccount]
        val owner = currentCoroutineContext()[CookieOwner]?.id?.takeIf { made == null && it.isNotBlank() }
        val caller = if (spec.auth == AuthRequirement.None) null else authenticator.caller()
        val callId = env.ids.uuid()
        val started = env.clock.now()
        val context = CallContext(spec, callId, url(spec, call), call.headers, encodeBody(spec, call), call.onProgress)
        for (plugin in plugins) plugin.begin(context)
        val target = env.origins.target(context.url)
        val used = mutableSetOf<String>()
        var transportAttempts = 0
        var final: Final
        // The session the call was begun under, else the one of its first credential: no attempt carries another one's.
        var own = caller
        // As [caller], for a call that did not know its session yet: a credential that travels by itself is still known as one.
        var named = caller
        var carried = false
        if (made != null && spec.auth != AuthRequirement.None) authenticator.settleIdentity()

        var checked: Boolean? = null

        attempts@ while (true) {
            context.attempt++
            if (made != null && isMisplaced(spec, target)) {
                val detail = "${spec.id} was called inside CallAccount (a deferred write's delivery) on a transport without a session, " +
                    "so it was not sent. Call it on the session's ApiTransport; to ask whose the session is, use SessionManager.recheck()"
                logger.error(TAG) { detail }
                final = Final.Failed(TransportFailure.Unexpected(detail), null)
                break
            }
            if (env.connectivity?.status?.value == NetworkStatus.Offline) {
                final = Final.Failed(TransportFailure.Offline("device offline"), null)
                break
            }
            var sent: SessionCredential? = null
            if (spec.auth != AuthRequirement.None && target != null) {
                if (own == null) {
                    own = authenticator.callerWhenReady()
                    named = authenticator.caller()
                }
                sent = authenticator.credential()
                val over = own != null && (sent == null || sent.session != own.session)
                if (over && !carried && made == null && goesUnnamed(spec, own, sent, named)) {
                    sent = null
                } else if (over || made != null && (sent == null || !sameAccount(sent.accountId, made.id))) {
                    // The call's session is over (signed out, or signed in as someone else): it is never sent
                    // under another session's credential.
                    final = Final.Failed(TransportFailure.Unauthenticated(null), null)
                    break
                }
                if (own == null && sent != null) own = SessionCaller(sent.session, sent.accountId)
            }
            if (sent == null && spec.auth == AuthRequirement.Required) {
                // A protected call with no session fails locally: no request is sent.
                final = Final.Failed(TransportFailure.Unauthenticated(null), null)
                break
            }
            val names = config.expectedAccount?.takeIf { namesAccount(spec, sent, made, owner) }
            val account = if (sent != null) sent.accountId else owner
            if (names != null && checked == null && !account.isNullOrBlank()) {
                val write = spec.kind == OperationKind.Mutation
                val wait = if (write && sent !is SessionCredential.Bearer) ExpectedAccountServices.COOKIE_WAIT else Duration.ZERO
                checked = expectedAccounts?.tells(spec.module, spec.path, wait) == true
                if (write) {
                    // That may have taken a while: the credential is asked for again, and must still be this session's.
                    context.attempt--
                    continue@attempts
                }
            }
            for (plugin in plugins) plugin.decorate(context)
            transportAttempts++
            val attemptStarted = env.clock.now()
            val expected = names?.takeIf { checked == true }?.let {
                account?.takeIf { id -> id.isNotBlank() }?.let { id -> target?.expectedAccount(it.header, id) }
            }
            carried = carried || sent != null
            val outcome = transport.send(context.wireRequest(target, (sent as? SessionCredential.Bearer)?.token, expected, config, env.defaultHeaders()))
            val failed = classify(outcome, callId, spec.errors)
            if (outcome is WireOutcome.Response) env.connectivity?.reportReachable()
            observe(
                CallEvent.Attempt(
                    spec.id, callId, context.attempt,
                    (outcome as? WireOutcome.Response)?.status,
                    failed?.let { it.failure?.code?.value ?: it.envelope?.code?.value },
                    env.clock.now() - attemptStarted,
                ),
            )
            if (failed == null) {
                // Read while the session asks whose the cookies are (the person just came back): the answer may be another
                // account's, and is handed over once it is known whether the caller's session goes on.
                if (caller != null && spec.kind == OperationKind.Query) {
                    withTimeoutOrNull(ExpectedAccountServices.COOKIE_WAIT) { authenticator.settleIdentity() }
                }
                final = Final.Succeeded(outcome as WireOutcome.Response)
                break
            }

            // Authenticated as someone else: the session asks whose it is. Refused, the call was not carried out, so
            // it may go again, once, when the answer is still this account.
            if ((sent != null || owner != null) && failed.envelope != null && failed.envelope.code.value == config.expectedAccount?.mismatchCode) {
                if (sent != null && ACCOUNT_RECOVERY !in used && authenticator.recheckIdentity(sent) == IdentityVerdict.Same) {
                    used += ACCOUNT_RECOVERY
                    transportAttempts--
                    continue@attempts
                }
                final = Final.Failed(TransportFailure.Unauthenticated(failed.envelope), failed.envelope)
                break
            }

            // Recovery 1: refresh on a 401 for a request that carried a credential (a bearer or the session cookies), unless
            // it is what the person gave that was refused: that is never sent twice, and says nothing about the session.
            if (failed.envelope?.status == 401 && spec.auth != AuthRequirement.None) {
                if (sent == null || AUTH_RECOVERY in used || !mayRenewAfter401(failed.envelope.code, spec.checksProof)) {
                    final = Final.Failed(TransportFailure.Unauthenticated(failed.envelope), failed.envelope)
                    break
                }
                used += AUTH_RECOVERY
                when (val verdict = authenticator.refresh(sent)) {
                    is RefreshVerdict.Refreshed -> {
                        transportAttempts-- // a recovery does not consume a transport attempt
                        continue@attempts
                    }
                    RefreshVerdict.SessionEnded, RefreshVerdict.NoSession -> {
                        // What is open to a visitor was refused for the person only: it goes on as nobody's, unless somebody follows.
                        if (spec.auth == AuthRequirement.Optional && spec.kind == OperationKind.Query && made == null && authenticator.credential() == null) {
                            carried = false
                            transportAttempts--
                            continue@attempts
                        }
                        final = Final.Failed(TransportFailure.Unauthenticated(failed.envelope), failed.envelope)
                        break@attempts
                    }
                    RefreshVerdict.Unavailable -> {
                        // No verdict on the session: the call failed for a transient reason, not
                        // because the user must sign in again.
                        final = Final.Failed(TransportFailure.ConnectionFailed("session refresh reached no server"), null)
                        break@attempts
                    }
                    is RefreshVerdict.Deferred -> {
                        // The server answered the refresh but could not renew now: its answer, not "connection". A refusal
                        // of the refresh (a 404) says nothing about what this call asked for, and must not read as if it did.
                        val answer = verdict.failure
                        final = if (answer.isTransient) {
                            Final.Failed(answer, answer.envelope)
                        } else {
                            val detail = "session refresh answered ${answer.status} (${answer.code.value}); ${spec.id} was not carried out"
                            logger.error(TAG) { detail }
                            Final.Failed(TransportFailure.Unexpected(detail), null)
                        }
                        break@attempts
                    }
                }
            }

            // Recovery 2: step-up verification.
            val challenge = failed.failure as? TransportFailure.VerificationRequired
            if (challenge != null && verification != null && VERIFICATION_RECOVERY !in used) {
                used += VERIFICATION_RECOVERY
                when (val verified = verification.resolve(challenge.challenge, spec.id)) {
                    is VerificationOutcome.Verified -> {
                        verified.token?.let { context.setHeader(VERIFICATION_TOKEN_HEADER, it) }
                        transportAttempts--
                        continue@attempts
                    }
                    VerificationOutcome.Declined -> {
                        final = failed.final()
                        break@attempts
                    }
                }
            }

            // Recovery 3: plug-ins, each at most once per logical call.
            for (plugin in plugins) {
                if (plugin.id in used) continue
                when (val recovery = plugin.recover(context, failed.error)) {
                    Recovery.Pass -> Unit
                    is Recovery.Retry -> {
                        if (outcome is WireOutcome.Failure) log(spec, outcome, transportAttempts, again = true)
                        used += plugin.id
                        recovery.mutate(context)
                        transportAttempts--
                        continue@attempts
                    }
                    is Recovery.Fail -> {
                        if (outcome is WireOutcome.Failure) log(spec, outcome, transportAttempts, again = false)
                        reportUnreached(outcome)
                        final = Final.Failed(recovery.failure, recovery.failure.envelope)
                        break@attempts
                    }
                }
            }

            // Last: the transport retry policy.
            val wait = retryDelay(spec, failed, transportAttempts)
            if (outcome is WireOutcome.Failure) log(spec, outcome, transportAttempts, again = wait != null)
            if (wait != null) {
                delay(wait)
                continue@attempts
            }
            reportUnreached(outcome)
            final = failed.final()
            break
        }

        val duration = env.clock.now() - started
        val code = (final as? Final.Failed)?.code
        observe(CallEvent.Finished(spec.id, callId, context.attempt, code, duration))
        env.telemetry.httpCall(
            HttpCallEvent(spec.id, spec.method, (final as? Final.Succeeded)?.response?.status, code, duration, context.attempt),
        )
        return final
    }

    /**
     * Whether a call whose session is over, and that was never sent as it, goes out as nobody's. Only what is open to a
     * visitor. A bearer's then carries nothing. The browser attaches its cookies whatever is said here ([caller] answers), so
     * there only a read does, and only while nobody follows the person: it says nothing for them.
     */
    private fun goesUnnamed(spec: OperationSpec<*, *, *>, own: SessionCaller, sent: SessionCredential?, caller: SessionCaller?): Boolean {
        if (spec.auth != AuthRequirement.Optional) return false
        if (caller == null && authenticator.caller() == null) return true
        return spec.kind == OperationKind.Query && sent == null && !authenticator.isSucceeded(own)
    }

    /**
     * Whether a call says which account it is of. In a browser every one does, for the cookies may be somebody else's by the
     * time it is sent; a bearer names its owner, so only its writes do. What signs in and refreshes does not, for it is about
     * to change the account: the operations of [SIGN_IN_SERVICE] that are open to a visitor, unless made as an account (a logout).
     * Without a session only what is said to be about somebody's cookies does ([CookieOwner]).
     */
    private fun namesAccount(spec: OperationSpec<*, *, *>, sent: SessionCredential?, made: CallAccount?, owner: String?): Boolean = when {
        sent == null -> owner != null
        made != null || spec.auth == AuthRequirement.Required -> spec.kind == OperationKind.Mutation || sent is SessionCredential.Cookies
        else -> sent is SessionCredential.Cookies && spec.module != SIGN_IN_SERVICE
    }

    /**
     * A call made as an account on a transport that has no session, now or later. "Unauthenticated" would read as the
     * session of a write that has to wait. A call that needs no credential is not one of these.
     */
    @Suppress("StapelSessionFallback") // compared with, never fallen back to
    private fun isMisplaced(spec: OperationSpec<*, *, *>, target: CredentialTarget?): Boolean =
        authenticator === RequestAuthenticator.None &&
            (spec.auth == AuthRequirement.Required || spec.auth == AuthRequirement.Optional && target != null)

    private fun classify(outcome: WireOutcome, callId: String, errors: ErrorDecoder<*>): AttemptFailure? = when (outcome) {
        is WireOutcome.Failure -> AttemptFailure(outcome.error, null, outcome.requestSent, outcome.lostKeptConnection)
        is WireOutcome.Response -> if (outcome.status in 200..299) {
            null
        } else {
            val requestId = outcome.header(REQUEST_ID_HEADER) ?: callId
            val decoded = decodeError(outcome.status, outcome.body, requestId)
            val failure = classifyFailure(decoded.envelope, decoded.challenge, parseRetryAfter(outcome.header("Retry-After")), errors::binds)
            AttemptFailure(failure, decoded.envelope, requestSent = true)
        }
    }

    /**
     * How long to wait before the call goes again, or null when it does not. What may have arrived goes again only when a
     * second one changes nothing: a read, unless it checks a proof (the server may have counted it or used a one-time token up).
     */
    private fun retryDelay(spec: OperationSpec<*, *, *>, failed: AttemptFailure, sent: Int): Duration? {
        val policy = config.retry
        if (sent >= policy.maxAttempts) return null
        val repeatable = spec.kind == OperationKind.Query && !spec.checksProof
        val failure = failed.failure
        // A closed kept connection is no sign of trouble at the server: the first repetition, on a new one, does not wait.
        val backoff = { if (failed.lostKeptConnection && sent == 1) Duration.ZERO else backoff(sent) }
        return when {
            failure is TransportFailure.TlsRejected || failure is TransportFailure.Offline -> null
            failure is TransportFailure.NoResponse && !failed.requestSent -> backoff()
            failure is TransportFailure.NoResponse && repeatable -> backoff()
            failure is TransportFailure.Unavailable && repeatable -> backoff()
            failure is TransportFailure.RateLimited && repeatable -> failure.retryAfter?.takeIf { it <= policy.maxHonouredRetryAfter }
            else -> null
        }
    }

    /** Full jitter: uniform in [0, min(maxDelay, baseDelay · 2^(retry-1))]. */
    private fun backoff(retry: Int): Duration {
        val policy = config.retry
        val ceiling = (policy.baseDelay * (1 shl (retry - 1).coerceAtMost(16))).coerceAtMost(policy.maxDelay)
        val millis = ceiling.inWholeMilliseconds
        return if (millis <= 0) Duration.ZERO else env.random.nextLong(0, millis + 1).milliseconds
    }

    /**
     * The server was not reached: said when the call gives up, not per attempt, or a platform without a network observer
     * would refuse the next attempt as offline. A kept connection that was closed or went silent says nothing about the network.
     */
    private suspend fun reportUnreached(outcome: WireOutcome) {
        if (outcome !is WireOutcome.Failure || outcome.error is TransportFailure.TlsRejected) return
        if (outcome.cause?.connectionReused == true) return
        val connectivity = env.connectivity ?: return
        val later = currentCoroutineContext()[UnreachedReport]
        if (later == null) connectivity.reportUnreachable() else later.hold(connectivity::reportUnreachable)
    }

    /** The cause of a failed attempt, by the operation's name: a URL, a header or a body is never logged. */
    private fun log(spec: OperationSpec<*, *, *>, failure: WireOutcome.Failure, attempt: Int, again: Boolean) {
        val line = {
            val sent = if (failure.requestSent) "the request may have arrived" else "the request was not sent"
            "${spec.id}: attempt $attempt failed, $sent, ${if (again) "trying again" else "giving up"}: ${failure.cause ?: failure.error.code.value}"
        }
        if (again) logger.info(TAG, line) else logger.warn(TAG, message = line)
    }

    private fun observe(event: CallEvent) {
        for (plugin in plugins) plugin.observe(event)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T, E : StapelError> decodeSuccess(spec: OperationSpec<*, T, E>, response: WireOutcome.Response): StapelResult<T, E> {
        val value: Any? = try {
            when (spec.responseKind) {
                ResponseKind.Empty -> Unit
                ResponseKind.Text -> response.body.decodeToString()
                ResponseKind.Binary -> response.body
                ResponseKind.Json -> {
                    val serializer = if (response.status in spec.success) {
                        spec.success[response.status]
                    } else {
                        spec.success.values.firstOrNull { it != null }
                    }
                    if (serializer == null) {
                        Unit
                    } else {
                        json.decodeFromString(serializer, response.body.decodeToString())
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SerializationException) {
            return StapelResult.Err(spec.errors.transport(TransportFailure.ContractViolation(spec.id, e.message ?: "decode failed", response.status)))
        } catch (e: IllegalArgumentException) {
            return StapelResult.Err(spec.errors.transport(TransportFailure.ContractViolation(spec.id, e.message ?: "decode failed", response.status)))
        }
        return StapelResult.Ok(value as T)
    }

    @Suppress("UNCHECKED_CAST")
    private fun encodeBody(spec: OperationSpec<*, *, *>, call: OperationCall<*>): BodyState {
        val serializer = spec.body as KSerializer<Any?>?
        val payload: JsonElement? = if (serializer != null && call.body != null) json.encodeToJsonElement(serializer, call.body) else null
        return when (spec.bodyEncoding) {
            BodyEncoding.None -> BodyState.None
            BodyEncoding.Json -> if (payload == null) BodyState.None else BodyState.Json(payload)
            BodyEncoding.Form -> BodyState.Form(fieldsOf(payload).toMutableList())
            BodyEncoding.Multipart -> BodyState.Multipart(
                fieldsOf(payload).map { WirePart.Field(it.first, it.second) as WirePart }.toMutableList().apply {
                    for (part in call.parts) {
                        add(
                            when (part) {
                                is FormPart.Text -> WirePart.Field(part.name, part.value)
                                is FormPart.File -> WirePart.File(
                                    part.name,
                                    part.file.fileName,
                                    part.file.contentType,
                                    part.file.open().buffered().use { it.readByteArray() },
                                )
                            },
                        )
                    }
                },
            )
        }
    }

    private fun fieldsOf(payload: JsonElement?): List<Pair<String, String>> {
        val obj = payload as? JsonObject ?: return emptyList()
        return obj.flatMap { (name, value) ->
            when (value) {
                JsonNull -> emptyList()
                is JsonPrimitive -> listOf(name to value.content)
                is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.let { p -> name to p.content } }
                is JsonObject -> listOf(name to value.toString())
            }
        }
    }

    /** The mutable state of one logical call, shared by its attempts. */
    private inner class CallContext(
        override val operation: OperationSpec<*, *, *>,
        override val callId: String,
        override val url: String,
        private val callHeaders: List<Pair<String, String?>>,
        var body: BodyState,
        private val onUpload: ((sent: Long, total: Long?) -> Unit)?,
    ) : RequestContext {
        override var attempt: Int = 0
        override val attributes: MutableMap<String, Any> = mutableMapOf()
        private val headers = linkedMapOf<String, Pair<String, String>>()

        override fun header(name: String): String? =
            headers[name.lowercase()]?.second ?: callHeaders.firstOrNull { it.second != null && it.first.equals(name, ignoreCase = true) }?.second

        override fun setHeader(name: String, value: String) {
            headers[name.lowercase()] = name to value
        }

        override fun removeHeader(name: String) {
            headers.remove(name.lowercase())
        }

        override fun setBodyField(name: String, value: String): Boolean = when (val current = body) {
            is BodyState.Json -> {
                val obj = current.value as? JsonObject
                if (obj == null) {
                    false
                } else {
                    body = BodyState.Json(JsonObject(obj + (name to JsonPrimitive(value))))
                    true
                }
            }
            is BodyState.Form -> {
                current.fields.removeAll { it.first == name }
                current.fields += name to value
                true
            }
            is BodyState.Multipart -> {
                current.parts.removeAll { it is WirePart.Field && it.name == name }
                current.parts += WirePart.Field(name, value)
                true
            }
            BodyState.None -> false
        }

        fun wireRequest(
            target: CredentialTarget?,
            token: String?,
            expected: Pair<String, String>?,
            config: NetworkConfig,
            defaults: List<Pair<String, String>>,
        ): WireRequest {
            val lines = ArrayList<Pair<String, String>>()
            val taken = mutableSetOf<String>()
            fun add(name: String, value: String) {
                if (taken.add(name.lowercase())) lines += name to value
            }
            // Explicit per-call state wins over defaults; the session's own headers are the pipeline's alone, and a
            // call outside the credential origins carries no credential header at all.
            fun own(name: String) = name.equals(config.expectedAccount?.header, ignoreCase = true) ||
                if (target == null) isCredentialHeader(name) else isSessionHeader(name)
            var removed = false
            fun addUnlessOwn(name: String, value: String) {
                if (!own(name)) add(name, value) else if (name.equals(config.expectedAccount?.header, ignoreCase = true)) removed = true
            }
            for ((name, value) in headers.values) addUnlessOwn(name, value)
            if (token != null) target?.authorization(token)?.let { (name, value) -> add(name, value) }
            expected?.let { (name, value) -> add(name, value) }
            add("Accept", "application/json")
            add(REQUEST_ID_HEADER, callId)
            for ((name, value) in defaults) add(name, value)
            for ((name, value) in callHeaders) if (value != null) addUnlessOwn(name, value)
            if (removed) expectedAccounts?.hostHeaderRemoved(operation.module)
            return WireRequest(operation.method.uppercase(), target?.url ?: url, lines, body.toWire(json), config.timeouts, onUpload)
        }
    }
}

private const val TAG = "stapel.network"

/** The body of a call, kept structured so a recovery can add a field before the retry. */
internal sealed interface BodyState {
    data object None : BodyState

    class Json(val value: JsonElement) : BodyState

    class Form(val fields: MutableList<Pair<String, String>>) : BodyState

    class Multipart(val parts: MutableList<WirePart>) : BodyState

    fun toWire(json: kotlinx.serialization.json.Json): WireBody = when (this) {
        None -> WireBody.Empty
        is Json -> WireBody.Bytes(json.encodeToString(JsonElement.serializer(), value).encodeToByteArray(), "application/json")
        is Form -> WireBody.Bytes(
            fields.joinToString("&") { (k, v) -> "${k.encodeURLParameter()}=${v.encodeURLParameter()}" }.encodeToByteArray(),
            "application/x-www-form-urlencoded",
        )
        is Multipart -> WireBody.Multipart(parts.toList())
    }
}

/** Fills `{placeholders}` of [template] in order with percent-encoded [pathParams] and appends [query] (null values dropped). */
internal fun buildUrl(template: String, pathParams: List<String>, query: List<Pair<String, String?>>): String {
    var index = 0
    val resolved = PLACEHOLDER.replace(template) {
        require(index < pathParams.size) { "missing path parameter ${it.value} for ${urlForMessage(template)}" }
        pathParams[index++].encodeURLPathPart().replace("/", "%2F")
    }
    require(index == pathParams.size) { "too many path parameters for ${urlForMessage(template)}" }
    val pairs = query.mapNotNull { (k, v) -> v?.let { "${k.encodeURLParameter()}=${it.encodeURLParameter()}" } }
    return resolved + if (pairs.isEmpty()) "" else "?" + pairs.joinToString("&")
}

private val PLACEHOLDER = Regex("\\{[^}/]+\\}")

private class BufferedBinaryBody(private val response: WireOutcome.Response) : BinaryBody {
    override val contentType: String? get() = response.header("Content-Type")
    override val contentLength: Long get() = response.body.size.toLong()

    override suspend fun readBytes(): ByteArray = response.body

    override suspend fun writeTo(sink: RawSink) {
        val buffer = Buffer()
        buffer.write(response.body)
        sink.write(buffer, buffer.size)
        sink.flush()
    }
}
