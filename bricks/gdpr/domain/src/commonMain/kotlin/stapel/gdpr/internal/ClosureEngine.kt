package stapel.gdpr.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.gdpr.AccountClosure
import stapel.gdpr.ClosingFailure
import stapel.gdpr.ClosingState
import stapel.gdpr.ClosureAvailability
import stapel.gdpr.ClosureCancellation
import stapel.gdpr.ClosureOptions
import stapel.gdpr.ClosureRequest
import stapel.gdpr.ClosureSubject
import stapel.gdpr.ConfirmationResult
import stapel.gdpr.HostCancelResult
import stapel.gdpr.HostClosureCancel
import stapel.gdpr.SignInClosure
import stapel.gdpr.api.GdprApi
import stapel.gdpr.error.GdprError
import stapel.gdpr.error.GdprErrorReason
import stapel.result.StapelResult
import stapel.runtime.StapelLogger
import stapel.runtime.info
import stapel.runtime.warn
import stapel.session.SessionEnd
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.SignInIdentifiers
import stapel.wire.sameAccount
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Where the app runs, as far as the token header is concerned.
 *
 * @property browser in a browser page.
 * @property crossOrigin in a page of another origin than the API's.
 */
internal class ClosurePlace(val browser: Boolean, val crossOrigin: Boolean)

/** [AccountClosure] over the session manager. Every call and every record belongs to one account; see [Asker] and [Target]. */
internal class ClosureEngine(
    override val api: GdprApi,
    private val wire: ClosureWire,
    private val records: ClosureRecords,
    private val options: ClosureOptions,
    private val sessions: SessionManager,
    private val identifiers: SignInIdentifiers?,
    place: ClosurePlace,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val logger: StapelLogger,
) : AccountClosure {
    /** The session a closing was asked in. */
    private class Asker(val generation: Long, val accountId: String)

    /**
     * Who [onSignIn] is about. [generation] is the session that ended with the closing; [bySession] is false for a
     * refused sign-in, whose news goes with the refusal.
     */
    private class Target(val subject: ClosureSubject, val bySession: Boolean, val generation: Long? = null) {
        val record = MutableStateFlow<ClosureRecord?>(null)
    }

    private enum class Outcome { Done, NotStarted, Unknown }

    private val host: HostClosureCancel? = (options.cancellation as? ClosureCancellation.Host)?.seam

    override val availability: ClosureAvailability = when (val by = options.cancellation) {
        is ClosureCancellation.Host -> ClosureAvailability.Available()
        is ClosureCancellation.DeviceToken ->
            if (place.crossOrigin && !by.allowedCrossOrigin) ClosureAvailability.CrossOriginPage
            else ClosureAvailability.Available(cancelOnlyWhileOpen = place.browser)
    }

    private val mutableClosing = MutableStateFlow<ClosingState>(ClosingState.Idle)
    override val closing: StateFlow<ClosingState> = mutableClosing.asStateFlow()

    private val mutableOnSignIn = MutableStateFlow<SignInClosure>(SignInClosure.None)
    override val onSignIn: StateFlow<SignInClosure> = mutableOnSignIn.asStateFlow()

    /** The closing that runs; a second one is not started beside it. */
    private val running = MutableStateFlow<Asker?>(null)
    private val target = MutableStateFlow<Target?>(null)

    /** Closing and [settle] take turns: both read and write one account's record. */
    private val work = Mutex()

    init {
        sessions.registerLogoutHook { cause ->
            // The state still names the account while the hooks run. A closing that runs tells its own outcome.
            val account = sessions.state.value.accountId()
            if (cause == SessionEnd.AccountDisabled && account != null && !sameAccount(running.value?.accountId, account)) {
                val refused = Target(ClosureSubject(account, null), bySession = true, generation = sessions.state.value.generation())
                scope.launch {
                    val record = records.of(account)
                    if (record == null && host == null) return@launch
                    target.value = refused
                    present(refused, record)
                }
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) { sessions.state.collect(::onSession) }
    }

    /** Somebody is signed in: what was said about another session is not for them. */
    private fun onSession(state: SessionState) {
        if (state.generation() == null) return
        if (target.value?.generation != state.generation()) {
            target.value = null
            mutableOnSignIn.value = SignInClosure.None
        }
        val closer = running.value
        if (closer == null || !sameAccount(closer.accountId, state.accountId())) mutableClosing.value = ClosingState.Idle
        val now = asker() ?: return
        scope.launch { work.withLock { if (stands(now)) settle(now) } }
    }

    // --- closing -------------------------------------------------------------------------------------------------

    override fun request(): ClosureRequest? = asker()?.let { ClosureRequest(it.generation, it.accountId) }

    override fun close(request: ClosureRequest): Boolean {
        // Asked about one session, answered in another: nothing is closed.
        val asked = asker()?.takeIf { it.generation == request.generation && sameAccount(it.accountId, request.accountId) } ?: return false
        start(asked) { who0 ->
            val who = confirmed(who0) ?: return@start
            publish(who, ClosingState.Closing)
            work.withLock { send(who) }
        }
        return true
    }

    override fun recheck() {
        if (closing.value != ClosingState.Unconfirmed) return
        start(asker() ?: return) { who ->
            publish(who, ClosingState.Closing)
            work.withLock {
                when (settle(who) ?: return@withLock publish(who, ClosingState.Idle)) {
                    Outcome.Done -> Unit
                    Outcome.NotStarted -> fail(who, ClosingFailure.Network)
                    Outcome.Unknown -> publish(who, ClosingState.Unconfirmed)
                }
            }
        }
    }

    override fun dismissFailure() {
        val shown = closing.value
        if (shown is ClosingState.Failed) mutableClosing.compareAndSet(shown, ClosingState.Idle)
    }

    /** Runs [block] for [who], unless a closing runs. */
    private fun start(who: Asker, block: suspend (Asker) -> Unit) {
        if (availability == ClosureAvailability.CrossOriginPage) return fail(who, ClosingFailure.CrossOriginPage)
        if (!running.compareAndSet(null, who)) return
        scope.launch {
            try {
                block(who)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG) { "closing stopped: ${e::class.simpleName}" }
                publish(running.value ?: who, ClosingState.Failed(ClosingFailure.Other))
            } finally {
                running.value = null
            }
        }
    }

    /** The host's "confirm it is you"; null when it is not to go on. A fresh sign-in of the same account goes on as its new session. */
    private suspend fun confirmed(asked: Asker): Asker? {
        val confirmation = options.confirmation ?: return asked
        publish(asked, ClosingState.Confirming)
        val said = try {
            confirmation.confirm(asked.accountId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG) { "the host's confirmation failed: ${e::class.simpleName}" }
            ConfirmationResult.Failed()
        }
        val now = asker()?.takeIf { sameAccount(it.accountId, asked.accountId) }
        if (now == null) {
            mutableClosing.value = ClosingState.Idle
            return null
        }
        running.value = now
        when (said) {
            ConfirmationResult.Confirmed -> return now
            ConfirmationResult.Dismissed -> publish(now, ClosingState.Idle)
            is ConfirmationResult.Failed -> fail(now, ClosingFailure.NotConfirmed, said.error?.let(GdprError::of))
        }
        return null
    }

    private suspend fun send(who: Asker) {
        // What was asked for earlier comes first: asking again would throw away its token.
        when (settle(who)) {
            Outcome.Done -> return
            Outcome.Unknown -> return publish(who, ClosingState.Unconfirmed)
            Outcome.NotStarted, null -> Unit
        }
        val names = if (identifiers == null) emptySet() else identifiers.of(who.accountId)
        // Without a name the closure could not be found again at the sign-in, nor cancelled there.
        if (names == null) return fail(who, ClosingFailure.Network)
        if (!stands(who)) return
        // Written before the request: if the app dies before the answer is kept, the next start knows what was asked.
        val asked = ClosureRecord(
            account = ClosureRecords.digest(who.accountId),
            names = names.mapNotNull(ClosureRecords::nameDigest).toSet(),
            askedMs = clock.now().toEpochMilliseconds(),
        )
        if (!records.put(asked) && host == null) {
            records.remove(asked.account)
            return fail(who, ClosingFailure.CannotKeepToken)
        }
        withContext(NonCancellable) {
            when (val answer = wire.close(who.accountId)) {
                is StapelResult.Ok -> accepted(who, asked, answer.value.token, answer.value.graceEndsAt)
                is StapelResult.Err -> refused(who, asked, answer.error)
            }
        }
    }

    private suspend fun refused(who: Asker, asked: ClosureRecord, error: GdprError) {
        val reason = when (error.reason) {
            // Requested, and the answer could not be read.
            GdprErrorReason.Other -> if (error.status in 200..299) return accepted(who, asked, null, null) else ClosingFailure.Other
            GdprErrorReason.ClosureAlreadyPending -> ClosingFailure.AlreadyRunning
            GdprErrorReason.LegalHold -> ClosingFailure.LegalHold
            GdprErrorReason.RateLimited -> ClosingFailure.RateLimited
            GdprErrorReason.ClosureUnavailable -> ClosingFailure.Unavailable
            GdprErrorReason.Offline -> ClosingFailure.Network
            GdprErrorReason.Network, GdprErrorReason.Unavailable -> return when (ask(who, asked)) {
                Outcome.Done -> Unit
                Outcome.NotStarted -> fail(who, if (error.reason == GdprErrorReason.Network) ClosingFailure.Network else ClosingFailure.Unavailable, error)
                Outcome.Unknown -> publish(who, ClosingState.Unconfirmed)
            }
            else -> ClosingFailure.Other
        }
        records.remove(asked.account)
        if (reason == ClosingFailure.AlreadyRunning) {
            val known = (wire.status(who.accountId) as? StapelResult.Ok)?.value
            publish(who, ClosingState.Failed(reason, error, known?.takeIf { it.running }?.graceEndsAt))
        } else {
            fail(who, reason, error)
        }
    }

    /** Asks what became of a request whose answer did not arrive. The token is lost with that answer. */
    private suspend fun ask(who: Asker, record: ClosureRecord): Outcome = when (val answer = wire.status(who.accountId)) {
        is StapelResult.Ok -> when {
            answer.value.running -> {
                accepted(who, record, null, answer.value.graceEndsAt)
                Outcome.Done
            }
            answer.value.cancelled -> {
                records.remove(record.account)
                Outcome.NotStarted
            }
            else -> Outcome.Unknown
        }
        is StapelResult.Err -> when {
            answer.error.reason == GdprErrorReason.NoActiveClosure -> {
                records.remove(record.account)
                Outcome.NotStarted
            }
            // A session the server ended because the account is disabled: the request was carried out.
            (sessions.state.value as? SessionState.Unauthenticated)?.cause == SessionEnd.AccountDisabled -> {
                accepted(who, record, null, null)
                Outcome.Done
            }
            else -> Outcome.Unknown
        }
    }

    /** The closure runs: keeps what cancels it, then ends the session it was asked in, once, and no other one. */
    private suspend fun accepted(who: Asker, asked: ClosureRecord, token: String?, graceEndsAt: Instant?) {
        val record = asked.copy(accepted = true, token = token.takeIf { host == null }, graceEndsMs = graceEndsAt?.toEpochMilliseconds())
        withContext(NonCancellable) { if (!records.put(record)) records.put(record) }
        logger.info(TAG) { "closure requested" }
        val closed = Target(ClosureSubject(who.accountId, null), bySession = true, generation = who.generation)
        val live = sessions.state.value.generation()
        val own = live == null || live == who.generation
        if (own) {
            publish(who, ClosingState.Requested(graceEndsAt))
            closed.record.value = record
            target.value = closed
            show(closed, SignInClosure.Pending(graceEndsAt, canCancel = record.token != null))
        }
        sessions.logout(who.generation)
        if (own && host != null) present(closed, record)
    }

    /**
     * What became of the closure asked for here of the account that is signed in: the app died in between, or it was
     * cancelled elsewhere. A kept token is asked with and never lost by asking. Null when none was asked for.
     */
    private suspend fun settle(who: Asker): Outcome? {
        val record = records.of(who.accountId) ?: return null
        val token = record.token ?: return ask(who, record)
        val answer = wire.statusBy(token)
        return when {
            answer is StapelResult.Ok && answer.value.running -> {
                accepted(who, record, token, answer.value.graceEndsAt ?: record.graceEndsAt)
                Outcome.Done
            }
            answer is StapelResult.Ok && answer.value.cancelled || answer is StapelResult.Err && answer.error.reason in NOT_RUNNING -> {
                records.remove(record.account)
                Outcome.NotStarted
            }
            else -> Outcome.Unknown
        }
    }

    // --- without a session -----------------------------------------------------------------------------------------

    override fun signInRefused(identifier: String?) {
        val shown = target.value
        if (identifier.isNullOrBlank()) {
            if (shown != null && !shown.bySession && onSignIn.value != SignInClosure.Cancelled) dismissOnSignIn()
            return
        }
        if (shown?.subject?.identifier == identifier && onSignIn.value is SignInClosure.Pending) return
        val refused = Target(ClosureSubject(null, identifier), bySession = false)
        target.value = refused
        mutableOnSignIn.value = SignInClosure.None
        scope.launch { present(refused, records.named(identifier)) }
    }

    override fun dismissOnSignIn() {
        target.value = null
        mutableOnSignIn.value = SignInClosure.None
    }

    /** Shows what is known of [who]'s closure, then what the server or the host says of it. */
    private suspend fun present(who: Target, record: ClosureRecord?) {
        who.record.value = record
        if (host != null) {
            val offer = asHost { host.offer(who.subject) }
            return when {
                offer != null -> show(who, SignInClosure.Pending(offer.graceEndsAt ?: record?.graceEndsAt, canCancel = true))
                record != null -> show(who, SignInClosure.Pending(record.graceEndsAt, canCancel = false))
                else -> show(who, SignInClosure.None)
            }
        }
        if (record == null) return
        show(who, SignInClosure.Pending(record.graceEndsAt, canCancel = record.token != null))
        val token = record.token ?: return
        val answer = wire.statusBy(token)
        // The person was faster: the cancelling says how it ended.
        if ((onSignIn.value as? SignInClosure.Pending)?.cancelling != false) return
        when (answer) {
            is StapelResult.Ok -> when {
                answer.value.cancelled -> forget(who, record, SignInClosure.None)
                answer.value.over -> forget(who, record, SignInClosure.TooLate)
                else -> show(who, SignInClosure.Pending(answer.value.graceEndsAt ?: record.graceEndsAt, canCancel = answer.value.canCancel != false))
            }
            is StapelResult.Err -> when (answer.error.reason) {
                GdprErrorReason.ClosureOver -> forget(who, record, SignInClosure.TooLate)
                GdprErrorReason.NoActiveClosure -> forget(who, record, SignInClosure.None)
                GdprErrorReason.TokenRefused -> tokenRefused(who, record)
                else -> Unit
            }
        }
    }

    override fun cancel() {
        val who = target.value ?: return
        val shown = onSignIn.value as? SignInClosure.Pending ?: return
        if (!shown.canCancel || shown.cancelling) return
        if (!mutableOnSignIn.compareAndSet(shown, shown.copy(cancelling = true, error = null, failed = false))) return
        scope.launch {
            val record = who.record.value
            if (host != null) cancelByHost(host, who, record, shown) else if (record?.token != null) cancelByToken(who, record, record.token, shown)
        }
    }

    private suspend fun cancelByHost(host: HostClosureCancel, who: Target, record: ClosureRecord?, shown: SignInClosure.Pending) {
        when (val said = asHost { host.cancel(who.subject) }) {
            HostCancelResult.Cancelled -> forget(who, record, SignInClosure.Cancelled)
            HostCancelResult.Dismissed -> show(who, shown.copy(error = null, failed = false))
            is HostCancelResult.Failed -> show(who, shown.copy(error = said.error?.let(GdprError::of), failed = true))
            null -> show(who, shown.copy(error = null, failed = true))
        }
    }

    private suspend fun cancelByToken(who: Target, record: ClosureRecord, token: String, shown: SignInClosure.Pending) {
        val error = when (val answer = wire.cancelBy(token)) {
            is StapelResult.Ok -> return forget(who, record, SignInClosure.Cancelled)
            is StapelResult.Err -> answer.error
        }
        when (error.reason) {
            GdprErrorReason.ClosureOver -> return forget(who, record, SignInClosure.TooLate)
            GdprErrorReason.TokenRefused -> return tokenRefused(who, record)
            GdprErrorReason.NoActiveClosure, GdprErrorReason.Network, GdprErrorReason.Unavailable -> Unit
            else -> return show(who, shown.copy(error = error, failed = true))
        }
        // An earlier attempt whose answer was lost may have cancelled it: the state says so.
        val now = wire.statusBy(token)
        val state = (now as? StapelResult.Ok)?.value
        val refusal = (now as? StapelResult.Err)?.error?.reason
        when {
            state?.cancelled == true -> forget(who, record, SignInClosure.Cancelled)
            state?.over == true || refusal == GdprErrorReason.ClosureOver -> forget(who, record, SignInClosure.TooLate)
            error.reason == GdprErrorReason.NoActiveClosure && state == null -> forget(who, record, SignInClosure.NothingToCancel)
            else -> show(who, shown.copy(error = error, failed = true))
        }
    }

    private suspend fun tokenRefused(who: Target, record: ClosureRecord) {
        val spent = record.copy(token = null)
        records.put(spent)
        who.record.value = spent
        show(who, SignInClosure.Pending(record.graceEndsAt, canCancel = false))
    }

    private suspend fun forget(who: Target, record: ClosureRecord?, state: SignInClosure) {
        if (record != null) records.remove(record.account)
        show(who, state)
    }

    private suspend fun <T> asHost(call: suspend () -> T): T? = try {
        call()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(TAG) { "the host's cancelling failed: ${e::class.simpleName}" }
        null
    }

    // --- whose it is ----------------------------------------------------------------------------------------------

    private fun show(who: Target, state: SignInClosure) {
        if (!isFor(who)) return
        mutableOnSignIn.value = state
        if (!isFor(who) && target.value.let { it == null || it === who }) mutableOnSignIn.value = SignInClosure.None
    }

    /** [who] is still who is asked about, and nobody else is signed in. */
    private fun isFor(who: Target): Boolean {
        val live = sessions.state.value.generation()
        return target.value === who && (live == null || live == who.generation)
    }

    private fun publish(who: Asker, state: ClosingState) {
        fun shown() = sessions.state.value.generation().let { it == null || it == who.generation }
        if (!shown()) return
        mutableClosing.value = state
        if (!shown()) mutableClosing.value = ClosingState.Idle
    }

    private fun fail(who: Asker, reason: ClosingFailure, error: GdprError? = null) = publish(who, ClosingState.Failed(reason, error))

    /** The signed-in member; a guest has no account to close, and a session that names nobody cannot be bound. */
    private fun asker(): Asker? = (sessions.state.value as? SessionState.Authenticated)?.let { now -> now.accountId?.let { Asker(now.generation, it) } }

    private fun stands(who: Asker): Boolean = sessions.state.value.generation() == who.generation

    private fun SessionState.generation(): Long? = when (this) {
        is SessionState.Authenticated -> generation
        is SessionState.Anonymous -> generation
        else -> null
    }

    private fun SessionState.accountId(): String? = when (this) {
        is SessionState.Authenticated -> accountId
        is SessionState.Anonymous -> accountId
        else -> null
    }

    private companion object {
        const val TAG = "stapel.gdpr"

        /** Answers to a kept token that say the closure does not run for an account that is signed in. */
        val NOT_RUNNING = setOf(GdprErrorReason.NoActiveClosure, GdprErrorReason.ClosureOver, GdprErrorReason.TokenRefused)
    }
}
