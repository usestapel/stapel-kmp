@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import stapel.network.IdentityVerdict
import stapel.network.RefreshVerdict
import stapel.network.UnreachedReport
import stapel.network.RequestAuthenticator
import stapel.network.SessionCaller
import stapel.network.SessionCredential
import stapel.network.SessionMode
import stapel.runtime.AppPhase
import stapel.runtime.NetworkStatus
import stapel.runtime.SessionTelemetryEvent
import stapel.runtime.error
import stapel.runtime.info
import stapel.runtime.warn
import stapel.session.vault.StoredSession
import stapel.session.vault.VaultRead
import stapel.wire.CallAccount
import stapel.wire.sameAccount
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val TAG = "stapel.session"

/**
 * The session the manager holds. [tokens] is the pair in [SessionMode.BearerTokens] and null in
 * [SessionMode.HttpOnlyCookies], where only what the claims said is kept. [rotation] counts the refreshes of
 * this session (a cookie session's rule-3 identity); [generation] is the session's identity (it changes on
 * every sign-in, never on a refresh) and travels on every credential it issues.
 */
internal class Live(
    val kind: SessionKind,
    val tokens: TokenPair?,
    val accountId: String?,
    val accessExpiry: Instant?,
    val issuedAt: Instant?,
    val rotation: Long,
    val generation: Long,
    /** False once the refresh cookie was refused while the access cookie is still valid: no proactive refresh. */
    val renewable: Boolean = true,
    /** What a request is of: the generation this account has been signed in since. Signing in over its own session keeps it. */
    val since: Long = generation,
) {
    val credential: SessionCredential
        get() = tokens?.let { SessionCredential.Bearer(it.accessToken, since, accountId) }
            ?: SessionCredential.Cookies(rotation, since, accountId)

    /** This session signed in over [before]; of the same account, a request of [before]'s goes on in it. */
    fun over(before: Live?): Live =
        if (before?.accountId == null || !sameAccount(before.accountId, accountId)) this
        else Live(kind, tokens, accountId, accessExpiry, issuedAt, before.rotation + 1, generation, renewable, before.since)

    /** This session on its access cookie alone, until [expiry]. */
    fun accessOnly(expiry: Instant?): Live =
        Live(kind, tokens, accountId, expiry, issuedAt, rotation, generation, renewable = false, since = since)

    companion object {
        /** A live session from an issued [pair]; [keepTokens] is false for a cookie session. [known]: the account so far. */
        fun of(pair: TokenPair, kind: SessionKind, keepTokens: Boolean, rotation: Long, generation: Long, known: String? = null, since: Long = generation): Live = Live(
            kind = kind,
            tokens = if (keepTokens) pair else null,
            accountId = jwtAccountId(pair.accessToken)?.takeUnless { sameAccount(it, known) } ?: known,
            accessExpiry = pair.accessExpiry,
            issuedAt = jwtIssuedAt(pair.accessToken),
            rotation = rotation,
            generation = generation,
            since = since,
        )
    }
}

/** What a session that ends for a sign-in is followed by; [stored] is null when nothing is kept (cookies). */
private class Successor(val stored: StoredSession?) {
    /** The vault did not take [stored] and the sign-in fails for it: nobody follows (rule 17). */
    var refused = false
}

/** What asking about the browser's cookies found. */
private sealed interface CookieFinding {
    class Session(
        val kind: SessionKind,
        val accountId: String?,
        val accessExpiry: Instant?,
        val issuedAt: Instant?,
        val renewable: Boolean,
    ) : CookieFinding {
        fun live(generation: Long) =
            Live(kind, null, accountId, accessExpiry, issuedAt, rotation = 1, generation = generation, renewable = renewable)
    }

    /** The server's definite "nobody". */
    data object Nobody : CookieFinding

    /** [repeatable] false: the server answered, and asking again changes nothing. */
    class NoVerdict(val repeatable: Boolean) : CookieFinding

    /** The server will never renew the session of this page ([RefreshOutcome.Rejected.unasked]). */
    class Refused(val cause: SessionEnd) : CookieFinding
}

internal class DefaultSessionManager(
    private val deps: SessionDependencies,
    private val refresher: TokenRefresher,
    private val config: SessionConfig,
) : SessionManager {
    /** [SessionMode.HttpOnlyCookies]: no token is kept, the vault is not used. */
    private val cookies = config.mode == SessionMode.HttpOnlyCookies
    override val mode: SessionMode = config.mode ?: SessionMode.BearerTokens

    private val mutableState = MutableStateFlow<SessionState>(SessionState.Initializing)
    override val state: StateFlow<SessionState> = mutableState.asStateFlow()

    private val mutableEvents = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<SessionEvent> = mutableEvents.asSharedFlow()

    private val hooks = MutableStateFlow<List<LogoutHook>>(emptyList())
    private val farewells = MutableStateFlow<List<FarewellHook>>(emptyList())

    private val starts = MutableStateFlow<List<SessionStartHook>>(emptyList())

    /** One sign-in or account change at a time, from ending one session to naming the next. Taken after [restoreLock], before [lock]. */
    private val adoptLock = Mutex()

    /** Guards [current], [generation], [inflight], [ending], [leaving], [farewellDone]. Never held across a refresh call or a hook. */
    private val lock = Mutex()
    private var current: Live? = null

    /** The session named last, for [SessionCaller]: the state says its generation, not since when a request may be of it. */
    @Volatile
    private var named: Live? = null

    /** Between the end of a session, or a sign-in over nobody, and the naming of the account that follows. */
    @Volatile
    private var following = false

    /** The session that ended last, for [announceOther]. Guarded by [lock]. */
    private var last: Live? = null
    private var generation = 0L

    /** Counts adoptions and session ends; an answer about the cookies asked for under another value is stale. */
    private var epoch = 0L
    private var inflight: Deferred<RefreshVerdict>? = null

    /** The session [inflight] rotates; a refresh for another session never joins it. */
    private var inflightSession: Live? = null
    private var ending = false

    /** Sessions the person is signing out of ([signingOut]), once per caller. Guarded by [lock]. */
    private val departing = mutableListOf<Long>()

    /** Ended sessions whose account's unsent work was kept, until it signs in again. Guarded by [lock]. */
    private val kept = mutableMapOf<Long, String>()

    /** About the session that ends or ended last: the person was signing out of it; it was a guest's. */
    @Volatile
    private var discarding = false

    @Volatile
    private var endedGuest = false

    /** The server ended it for a reason nobody chose ([RefreshOutcome.Rejected.unasked]). */
    @Volatile
    private var unasked = false

    /** Completes when the running teardown's hooks finished or were cut off; [adopt] waits for it. */
    private var teardownJob: Job? = null

    /** The farewell hooks are running (rule 6a): a rejected refresh or [sessionLost] does not end the session meanwhile. */
    private var leaving = false

    /** The generation whose farewell already ran. */
    private var farewellDone = 0L
    private var rotationInterrupted = false

    /** One question about the cookies at a time ([attempt], [recheck]). */
    private val checkLock = Mutex()

    /** Rule 11: answers in a row that asking again cannot change, and whether [retryUntilDetermined] runs. Guarded by [checkLock]. */
    private var refusals = 0
    private var retrying = false

    /** Rule 15: how many times the person came back, and which of those the cookies were asked about since. */
    private val returnsSeen = MutableStateFlow(0L)
    private val returnsAnswered = MutableStateFlow(0L)

    /** [returnsSeen] when the last session ended: one more since then, and another tab may have signed in. Guarded by [lock]. */
    private var returnsAtEnd = 0L
    private val restoreLock = Mutex()
    private var restored = false

    override suspend fun restore() {
        restoreLock.withLock {
            if (restored) return
            restored = true
            if (cookies) {
                watchReturns()
                checkLock.withLock {
                    attempt(force = false)
                    keepAsking()
                }
                return
            }
            var read = readVault()
            val marker = (read as? VaultRead.Present)?.session?.rotationStartedAt
            if (marker != null) {
                val age = deps.clock.now() - marker
                if (age < config.rotationHandoffWindow) {
                    // Another process may still be persisting its rotation: wait it out once.
                    delay(config.rotationHandoffWindow - age)
                    read = readVault()
                }
                if ((read as? VaultRead.Present)?.session?.rotationStartedAt != null) {
                    rotationInterrupted = true
                    deps.logger.info(TAG) { "previous process died mid-rotation; the next refresh decides" }
                }
            }
            when (read) {
                VaultRead.Empty -> mutableState.value = SessionState.Unauthenticated(null)
                is VaultRead.Unreadable -> {
                    deps.logger.warn(TAG) { "vault unreadable: ${read.reason}" }
                    clearVault()
                    mutableState.value = SessionState.Unauthenticated(SessionEnd.StorageLost)
                    mutableEvents.tryEmit(SessionEvent.Ended(SessionEnd.StorageLost))
                }
                is VaultRead.Present -> {
                    val live = lock.withLock {
                        Live.of(read.session.tokens, read.session.kind, keepTokens = true, rotation = 0, generation = ++generation)
                            .also { current = it }
                    }
                    mutableState.value = stateFor(live)
                }
            }
        }
    }

    /**
     * Asks once whether the cookies carry a session and settles the state. A definite "nobody" settles signed out
     * without an [SessionEvent.Ended]: there was no session to lose. [force] asks whatever [CookieProbe] says.
     */
    private suspend fun attempt(force: Boolean, late: Boolean = false) {
        val asked = lock.withLock { epoch }
        val legacy = readLegacy()
        val hinted = config.cookieProbe != CookieProbe.Never && deps.hint.present()
        val refreshFirst = hinted || config.cookieProbe == CookieProbe.Always
        val insist = force || legacy != null
        var finding = when {
            refreshFirst -> refreshThenStatus()
            insist || config.cookieProbe == CookieProbe.HintThenStatus -> statusThenRefresh(insist)
            else -> CookieFinding.Nobody
        }
        if (legacy != null && finding !is CookieFinding.NoVerdict) {
            // Deleted before it is sent: a page closed meanwhile must not send a rotated token again.
            clearLegacy()
            if (finding == CookieFinding.Nobody && lock.withLock { epoch } == asked) {
                finding = when (val outcome = askRefresh { refresher.refresh(legacy) }) {
                    is RefreshOutcome.Rotated -> sessionOf(outcome.tokens)
                    is RefreshOutcome.Rejected -> CookieFinding.Nobody
                    is RefreshOutcome.Transient -> CookieFinding.NoVerdict(outcome.repeatable)
                }
            }
        }
        refusals = if ((finding as? CookieFinding.NoVerdict)?.repeatable == false) refusals + 1 else 0
        val found = adoptLock.withLock { withContext(NonCancellable) {
            val announced = announceOther(finding, asked)
            lock.withLock {
                if (epoch != asked || current != null || ending) return@withLock null
                when (finding) {
                    is CookieFinding.Session -> name(finding.live(++generation))
                    CookieFinding.Nobody -> {
                        if (!mutableState.value.settled) mutableState.value = SessionState.Unauthenticated(null)
                        null
                    }
                    is CookieFinding.Refused -> {
                        // No event, as for "nobody"; the state says why, and what the account had not sent is kept.
                        if (!mutableState.value.settled) {
                            unasked = true
                            endedGuest = false
                            mutableState.value = SessionState.Unauthenticated(finding.cause)
                        }
                        null
                    }
                    is CookieFinding.NoVerdict -> {
                        if (!mutableState.value.settled) mutableState.value = SessionState.Undetermined
                        null
                    }
                }
            }.also { if (it == null && announced) endAnnounced() }
        } } ?: return overtaken(finding)
        if (!found.renewable) watchAccessExpiry(found)
        if (late) mutableEvents.tryEmit(SessionEvent.Discovered(found.accountId))
    }

    /** Whether the start hooks ran: a session ended here before, and [finding] is of another account. Under [adoptLock]. */
    private suspend fun announceOther(finding: CookieFinding, asked: Long): Boolean {
        if (finding !is CookieFinding.Session) return false
        val before = lock.withLock { last.takeIf { epoch == asked && current == null && !ending } } ?: return false
        if (sameAccount(before.accountId, finding.accountId)) return false
        announce(finding.accountId)
        return true
    }

    /** Signed out while the start hooks ran: the account they were told of is not named, and what they opened for it closes. */
    private suspend fun endAnnounced() {
        discarding = false
        following = false
        runHooks("logout", hooks.value) { it.onSessionEnd(SessionEnd.AccountChanged) }
    }

    /**
     * A sign-in was adopted while the cookies were asked about. The answer to a refresh sets cookies whoever is signed in by
     * then: unless [late] is of the same account, the server says whose they are now, before anything goes on under them.
     */
    private suspend fun overtaken(late: CookieFinding) {
        val live = lock.withLock { current } ?: return
        if (late is CookieFinding.Session && late.accountId != null && !live.differsFrom(late.accountId)) return
        recheckLive(live)
    }

    private val SessionState.settled: Boolean
        get() = this != SessionState.Initializing && this != SessionState.Undetermined

    private suspend fun refreshThenStatus(): CookieFinding = when (val outcome = askRefresh { refresher.refreshCookies() }) {
        is RefreshOutcome.Rotated -> sessionOf(outcome.tokens)
        is RefreshOutcome.Transient -> CookieFinding.NoVerdict(outcome.repeatable)
        is RefreshOutcome.Rejected -> when (val status = askStatus()) {
            is CookieStatus.Live -> if (status.accessValid) sessionOf(status, renewable = false) else outcome.finding()
            is CookieStatus.Unknown -> CookieFinding.NoVerdict(status.repeatable)
            CookieStatus.SignedOut, null -> outcome.finding()
        }
    }

    /** An origin is refused only with a refresh cookie: there was a session, whatever the hint says. */
    private fun RefreshOutcome.Rejected.finding(): CookieFinding = if (unasked) CookieFinding.Refused(cause) else CookieFinding.Nobody

    /** [insist]: a refresher without a status call is asked to refresh instead of answering "nobody" unasked. */
    private suspend fun statusThenRefresh(insist: Boolean): CookieFinding = when (val status = askStatus()) {
        is CookieStatus.Live -> identify(status)
        is CookieStatus.Unknown -> CookieFinding.NoVerdict(status.repeatable)
        CookieStatus.SignedOut -> CookieFinding.Nobody
        null -> if (insist) refreshThenStatus() else CookieFinding.Nobody
    }

    /** A live answer names little; a refresh brings the claims, and its refusal leaves the access cookie. */
    private suspend fun identify(status: CookieStatus.Live): CookieFinding = when (val outcome = askRefresh { refresher.refreshCookies() }) {
        is RefreshOutcome.Rotated -> sessionOf(outcome.tokens)
        is RefreshOutcome.Rejected -> if (status.accessValid) sessionOf(status, renewable = false) else outcome.finding()
        is RefreshOutcome.Transient ->
            if (status.accessValid) sessionOf(status, renewable = true) else CookieFinding.NoVerdict(outcome.repeatable)
    }

    private fun sessionOf(pair: TokenPair) = CookieFinding.Session(
        kind = if (jwtIsAnonymous(pair.accessToken)) SessionKind.Anonymous else SessionKind.Authenticated,
        accountId = jwtAccountId(pair.accessToken),
        accessExpiry = pair.accessExpiry,
        issuedAt = jwtIssuedAt(pair.accessToken),
        renewable = true,
    )

    private fun sessionOf(status: CookieStatus.Live, renewable: Boolean) =
        CookieFinding.Session(status.kind, status.accountId, status.accessExpiresAt, issuedAt = null, renewable = renewable)

    private suspend fun askRefresh(call: suspend () -> RefreshOutcome): RefreshOutcome {
        val outcome = try {
            call()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RefreshOutcome.Transient(e::class.simpleName)
        }
        note(outcome)
        return outcome
    }

    /** The error code and the page's origin are what tells a misconfigured deployment; nothing of the credential is named. */
    private fun note(outcome: RefreshOutcome) = when (outcome) {
        is RefreshOutcome.Rotated -> Unit
        is RefreshOutcome.Rejected -> deps.logger.warn(TAG) { "refresh refused: ${outcome.code} (${place()})" }
        is RefreshOutcome.Transient ->
            if (outcome.repeatable) {
                deps.logger.info(TAG) { "refresh reached no verdict: ${outcome.detail}" }
            } else {
                deps.logger.warn(TAG) { "refresh reached no verdict, and asking again will not change it: ${outcome.detail} (${place()})" }
            }
    }

    private fun place(): String = pageOrigin()?.let { "page $it" } ?: "no page"

    private suspend fun askStatus(): CookieStatus? {
        val status = try {
            refresher.cookieStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CookieStatus.Unknown(e::class.simpleName)
        }
        if (status is CookieStatus.Unknown) deps.logger.info(TAG) { "cookie status reached no verdict: ${status.detail}" }
        return status
    }

    /** Rule 11. Starts the retries when there is no verdict and asking again may bring one. Under [checkLock]. */
    private fun keepAsking() {
        if (retrying || !askingHelps()) return
        retrying = true
        deps.scope.launch { retryUntilDetermined() }
    }

    private fun askingHelps() = mutableState.value == SessionState.Undetermined && refusals < MAX_REFUSALS

    private suspend fun retryUntilDetermined() {
        var step = 0
        while (true) {
            pauseOrWake(step++)
            checkLock.withLock {
                if (askingHelps()) attempt(force = true, late = true)
                if (!askingHelps()) {
                    retrying = false
                    return
                }
            }
        }
    }

    /** Waits for the [step]th backoff; the network's return or the app's return to the foreground cuts it short. */
    private suspend fun pauseOrWake(step: Int) {
        val network = deps.connectivity?.status?.drop(1)?.filter { it is NetworkStatus.Online } ?: emptyFlow()
        val front = deps.lifecycle?.phase?.drop(1)?.filter { it == AppPhase.Foreground } ?: emptyFlow()
        withTimeoutOrNull(RETRY_BACKOFF[step.coerceAtMost(RETRY_BACKOFF.lastIndex)]) {
            merge(network, front).firstOrNull() ?: awaitCancellation()
        }
    }

    /** Rule 12: [session] lives on its access cookie; asks again when that expires, until there is a verdict. */
    private fun watchAccessExpiry(session: Live) {
        deps.scope.launch {
            val left = session.accessExpiry?.let { it - deps.clock.now() }?.takeIf { it > Duration.ZERO }
            // An expiry already past by this clock while the server calls the cookie valid is clock skew.
            delay(left?.plus(1.seconds) ?: RETRY_BACKOFF.last())
            var step = 0
            while (lock.withLock { current === session }) {
                when (refresh(null)) {
                    RefreshVerdict.Unavailable, is RefreshVerdict.Deferred -> pauseOrWake(step++)
                    else -> return@launch
                }
            }
        }
    }

    /**
     * Rule 15. One question at a time: a return during a question or the pause after it is asked about once more,
     * when the pause is over. A browser reports one return as several events; those are one.
     */
    private fun watchReturns() {
        // The network coming back counts: what was asked offline had no answer, and queued writes are about to go.
        val online = deps.connectivity?.status?.map { it != NetworkStatus.Offline }?.distinctUntilChanged()?.drop(1)?.filter { it }?.map { }
        val returns = listOfNotNull(deps.lifecycle?.returns, online).ifEmpty { return }.merge()
        var last: Instant? = null
        deps.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            returns.filter {
                val now = deps.clock.now()
                val same = last?.let { now - it in Duration.ZERO..SAME_RETURN } ?: false
                last = now
                !same
            }.onEach { returnsSeen.update { it + 1 } }.conflate().collect {
                val seen = returnsSeen.value
                try {
                    checkLock.withLock {
                        val live = lock.withLock { current }
                        when {
                            live != null -> recheckLive(live)
                            // Rule 11: the retries have ended; one more question, and they are back if it may help.
                            mutableState.value == SessionState.Undetermined && !retrying -> {
                                attempt(force = true, late = true)
                                keepAsking()
                            }
                        }
                    }
                } finally {
                    returnsAnswered.value = seen
                }
                delay(config.returnProbePause)
            }
        }
    }

    override suspend fun recheck(): SessionState {
        awaitReady()
        if (!cookies) return state.value
        // The question is the session's, not a call of the account a deferred write is being sent as.
        if (currentCoroutineContext()[CallAccount] == null) askNow() else deps.scope.async { askNow() }.await()
        return state.value
    }

    private suspend fun askNow() = checkLock.withLock {
        val live = lock.withLock { current }
        if (live != null) {
            recheckLive(live)
        } else {
            attempt(force = true, late = true)
            keepAsking()
        }
    }

    /**
     * Whether the answer did not contradict [live]; false also when there was none. [usable]: an access cookie
     * that has expired is renewed too, since a service that is not sent the refresh cookie takes it for nobody.
     */
    private suspend fun recheckLive(live: Live, usable: Boolean = false): Boolean {
        return when (val status = askStatus()) {
            is CookieStatus.Live -> if (!live.differsFrom(status.accountId)) {
                !usable || status.accessValid || refresh(null) is RefreshVerdict.Refreshed
            } else {
                // Whoever the refresh finds, the cookies are not this account's: the session does not go on under them.
                when (val found = identify(status)) {
                    is CookieFinding.Session -> switchAccount(live, found.named(status.accountId))
                    is CookieFinding.NoVerdict -> switchAccount(live, sessionOf(status, renewable = true))
                    is CookieFinding.Refused, CookieFinding.Nobody -> if (!lock.withLock { leaving }) teardown(SessionEnd.AccountChanged, explicit = false, expected = live)
                }
                false
            }
            is CookieStatus.Unknown -> false
            // The refresh cookie may be out of the status call's reach: the refresh decides.
            CookieStatus.SignedOut, null -> refresh(null) is RefreshVerdict.Refreshed
        }
    }

    /** This finding, of account [other] when the answer it came from named none. */
    private fun CookieFinding.Session.named(other: String?) =
        if (accountId != null) this else CookieFinding.Session(kind, other, accessExpiry, issuedAt, renewable)

    private fun Live.differsFrom(other: String?): Boolean = accountId != null && other != null && !sameAccount(accountId, other)

    /** Rule 13. False when [found] is the same account, or [session] is no longer the current one. */
    private suspend fun switchAccount(session: Live, found: CookieFinding.Session): Boolean = adoptLock.withLock {
        val from = session.accountId ?: return false
        val to = found.accountId ?: return false
        if (from == to || lock.withLock { leaving }) return false
        if (!teardown(SessionEnd.AccountChanged, explicit = false, expected = session)) return false
        val next = withContext(NonCancellable) {
            announce(to)
            lock.withLock { name(found.live(++generation)) }
        }
        if (!next.renewable) watchAccessExpiry(next)
        mutableEvents.tryEmit(SessionEvent.AccountSwitched(from, to))
        return true
    }

    /** Makes [next] the session and says so. Under [lock]. */
    private fun name(next: Live): Live {
        current = next
        epoch++
        rotationInterrupted = false
        // Its unsent work is its own again.
        kept.entries.removeAll { sameAccount(it.value, next.accountId) }
        named = next
        following = false
        mutableState.value = stateFor(next)
        return next
    }

    /** The pair an earlier build left, or null. An unreadable one is deleted. */
    private suspend fun readLegacy(): TokenPair? {
        val vault = deps.legacyVault ?: return null
        val read = try {
            vault.read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            VaultRead.Unreadable(vaultFailure(e)::class.simpleName ?: "read failed")
        }
        return when (read) {
            is VaultRead.Present -> read.session.tokens.takeUnless { legacyDone }
            is VaultRead.Unreadable -> null.also { clearLegacy() }
            VaultRead.Empty -> null
        }
    }

    /** Set once the legacy pair was dealt with, so a store that fails to delete it never has it sent again. */
    private var legacyDone = false

    private suspend fun clearLegacy() {
        legacyDone = true
        try {
            deps.legacyVault?.clear()
        } catch (e: Throwable) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            vaultFailure(e)
            deps.logger.warn(TAG, e) { "legacy vault clear failed" }
        }
    }

    override suspend fun awaitReady(): SessionState = state.first { it !is SessionState.Initializing }

    override suspend fun adopt(tokens: TokenPair, kind: SessionKind) {
        // A start that is still reading what was stored ends first: this sign-in is made over the session it finds.
        restoreLock.withLock { restored = true }
        // Once begun it is carried through: the screen that asked for it may close with the account it was opened for.
        adoptLock.withLock { withContext(NonCancellable) { signIn(tokens, kind) } }
    }

    /** Rule 16. Under [adoptLock]. */
    private suspend fun signIn(tokens: TokenPair, kind: SessionKind) {
        val issued = Live.of(tokens, kind, keepTokens = !cookies, rotation = 1, generation = 0)
        val other = otherInTheCookies(issued)
        val account = if (other != null) other.accountId else issued.accountId
        // The browser's session is the one this app already has: the answer is of nobody who is signed in.
        if (other != null && lock.withLock { current }?.let { sameAccount(it.accountId, account) } == true) return
        val stored = StoredSession(tokens, kind).takeUnless { cookies }
        val member = account.takeIf { kind == SessionKind.Authenticated }
        var from: String? = null
        var persisted = false
        var refused = false
        while (true) {
            // The previous session's local erasure finishes (or is cut off) before the next session starts.
            lock.withLock { teardownJob }?.join()
            val before = lock.withLock { current }
            if (before?.differsFrom(account) == true) {
                val successor = Successor(stored)
                if (!teardown(SessionEnd.AccountChanged, explicit = false, expected = before, next = successor)) continue
                if (successor.refused) return
                from = before.accountId
                persisted = true
            }
            if (inBrowser && stored != null && !persisted) {
                // Before anybody is told of the account: a refused pair leaves no hook waiting for a session.
                if (!lock.withLock { persist(stored, signIn = true) }) return failSignIn(member)
                // A refresh of the session it replaces may still write its own pair: then it is written again below.
                persisted = before == null
            }
            if (before == null || from != null || !sameAccount(before.accountId, account)) announce(account)
            val next = lock.withLock {
                if (ending || current?.differsFrom(account) == true) return@withLock null
                if (stored != null && !persisted && !persist(stored, signIn = true) && inBrowser) {
                    refused = true
                    return@withLock null
                }
                name(
                    (other?.live(++generation) ?: Live.of(tokens, kind, keepTokens = !cookies, rotation = 1, generation = ++generation))
                        .over(current),
                )
            }
            if (refused) return failSignIn(member)
            if (next == null) continue
            if (!next.renewable) watchAccessExpiry(next)
            break
        }
        if (cookies && deps.legacyVault != null) clearLegacy()
        when {
            from != null && account != null -> mutableEvents.tryEmit(SessionEvent.AccountSwitched(from, account, signedInHere = other == null))
            other != null -> mutableEvents.tryEmit(SessionEvent.Discovered(account))
        }
    }

    /**
     * Rule 17, over nobody or over a session of the same account: that one ends as well, its pair may be superseded.
     * [member]: the account the server has just named as a member's, who can come back even if its session here was a guest's.
     */
    private suspend fun failSignIn(member: String?) {
        if (!teardown(SessionEnd.StorageLost, explicit = false, expected = null, member = member)) clearVault()
        lock.withLock { teardownJob }?.join()
        lock.withLock { if (current == null && !ending) mutableState.value = SessionState.Unauthenticated(SessionEnd.StorageLost) }
    }

    /**
     * The session of another account than [issued]'s that the browser's cookies carry by now, or null: a sign-in in another
     * tab may have overtaken this one's answer. Asked only when something says so: another account is the current one, or the
     * person was away since the last session ended. Without a verdict in time the answer stands (rule 15 looks again).
     */
    private suspend fun otherInTheCookies(issued: Live): CookieFinding.Session? {
        if (!cookies || issued.accountId == null) return null
        val seen = returnsSeen.value
        val suspect = lock.withLock { current.let { if (it == null) returnsAtEnd != seen else it.differsFrom(issued.accountId) } }
        if (!suspect) return null
        val status = withTimeoutOrNull(IDENTITY_PATIENCE) { askStatus() } as? CookieStatus.Live ?: return null
        if (!issued.differsFrom(status.accountId)) return null
        val found = (identify(status) as? CookieFinding.Session)?.named(status.accountId) ?: sessionOf(status, renewable = true)
        return found.takeIf { issued.differsFrom(it.accountId) }
    }

    override suspend fun accessToken(): String? = (credential() as? SessionCredential.Bearer)?.token

    /**
     * The credential for the next request, refreshing first when the access credential is about to expire. Null when the
     * session it was asked in is over by the time the refresh ends, however that ended: another one's is not handed out.
     */
    internal suspend fun credential(): SessionCredential? {
        awaitReady()
        val session = lock.withLock { current } ?: return null
        val credential = session.credential
        if (!needsProactiveRefresh(session)) return credential
        refresh(credential.stamp, session = null, accessRefused = false)
        return lock.withLock { current }?.takeIf { it.since == session.since }?.credential
    }

    override suspend fun currentTokens(): TokenPair? {
        awaitReady()
        return lock.withLock { current?.tokens }
    }

    private fun needsProactiveRefresh(session: Live): Boolean {
        if (config.proactiveRefreshWindow <= Duration.ZERO || !session.renewable) return false
        if (deps.connectivity?.status?.value == NetworkStatus.Offline) return false
        val expiry = session.accessExpiry ?: return false
        return expiry - deps.clock.now() < effectiveProactiveWindow(config.proactiveRefreshWindow, session.issuedAt, expiry)
    }

    override suspend fun refresh(failedToken: String?): RefreshVerdict = refresh(failedToken, session = null)

    /**
     * Rule 3 with identity: [session] is what the failed request was of ([Live.since]). A request of an
     * ended session is answered [RefreshVerdict.SessionEnded], never with the current session's credential.
     * [accessRefused] is false when no server has refused the access credential (a proactive refresh).
     */
    internal suspend fun refresh(failedToken: String?, session: Long?, accessRefused: Boolean = failedToken != null): RefreshVerdict {
        awaitReady()
        val (live, job) = lock.withLock {
            val live = current ?: return RefreshVerdict.NoSession
            if (session != null && session != live.since) return RefreshVerdict.SessionEnded
            val stamp = live.credential.stamp
            if (failedToken != null && stamp != failedToken) {
                // Rule 3: the credential that failed is already superseded (same session); replay with the current one.
                return RefreshVerdict.Refreshed(stamp)
            }
            live to (inflight?.takeIf { inflightSession === live } ?: deps.scope.async(start = CoroutineStart.LAZY) { rotate(live, accessRefused) }.also {
                inflight = it
                inflightSession = live
                it.start()
            })
        }
        val verdict = job.await()
        if (verdict != RefreshVerdict.SessionEnded) return verdict
        // The same account signed in over it meanwhile: its requests go on with what that brought.
        val next = lock.withLock { current }?.takeIf { it !== live && it.since == live.since } ?: return verdict
        return RefreshVerdict.Refreshed(next.credential.stamp)
    }

    private suspend fun rotate(session: Live, accessRefused: Boolean): RefreshVerdict {
        try {
            val pair = session.tokens
            if (pair != null) {
                val marked = StoredSession(pair, session.kind, rotationStartedAt = deps.clock.now())
                lock.withLock { if (current === session) persist(marked) }
            }
            val asked = deps.clock.now()
            val unreached = UnreachedReport()
            val first = withContext(unreached) { exchange(pair) }
            val outcome = if (first is RefreshOutcome.Transient && first.answer == null && first.repeatable && mayAskAgain(session, asked)) {
                deps.logger.info(TAG) { "refresh without an answer (${first.detail}), asked once more" }
                exchange(pair)
            } else {
                unreached.tell()
                first
            }
            note(outcome)
            return when (outcome) {
                is RefreshOutcome.Rotated -> {
                    if (pair == null) {
                        // An answer that names nobody proves nothing: the status call says whose cookies it set.
                        val found = sessionOf(outcome.tokens).let { answered ->
                            if (answered.accountId != null || session.accountId == null) answered
                            else answered.named((askStatus() as? CookieStatus.Live)?.accountId)
                        }
                        if (session.differsFrom(found.accountId)) {
                            // The waiters' requests belong to the account whose session just ended.
                            switchAccount(session, found)
                            return RefreshVerdict.SessionEnded
                        }
                    }
                    val next = Live.of(
                        outcome.tokens, session.kind, keepTokens = pair != null, rotation = session.rotation + 1,
                        generation = session.generation, known = session.accountId, since = session.since,
                    )
                    val applied = lock.withLock {
                        if (current !== session || ending) {
                            false
                        } else {
                            // Rule 5: in the vault before any waiter sees it.
                            next.tokens?.let { persist(StoredSession(it, next.kind)) }
                            current = next
                            rotationInterrupted = false
                            // The session learnt whose it is.
                            if (session.accountId == null && next.accountId != null) mutableState.value = stateFor(next)
                            true
                        }
                    }
                    // The session this rotation belonged to ended meanwhile: its waiters never get another one's token.
                    if (!applied) return RefreshVerdict.SessionEnded
                    mutableEvents.tryEmit(SessionEvent.Refreshed)
                    RefreshVerdict.Refreshed(next.credential.stamp)
                }
                is RefreshOutcome.Rejected -> {
                    if (pair == null) survivingRefusal(session, accessRefused)?.let { return it }
                    if (rotationInterrupted) {
                        deps.telemetry.sessionEvent(
                            SessionTelemetryEvent("rotation_interrupted", mapOf("cause" to outcome.cause.name)),
                        )
                    }
                    // Rule 6a: a sign-out is under way; it ends the session as Logout right after.
                    if (!lock.withLock { leaving }) teardown(outcome.cause, explicit = false, expected = session, unasked = outcome.unasked)
                    RefreshVerdict.SessionEnded
                }
                is RefreshOutcome.Transient -> {
                    if (pair != null) lock.withLock { if (current === session) persist(StoredSession(pair, session.kind)) }
                    mutableEvents.tryEmit(SessionEvent.RefreshUnavailable)
                    outcome.answer?.let { RefreshVerdict.Deferred(it) } ?: RefreshVerdict.Unavailable
                }
            }
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    if (inflightSession === session) {
                        inflight = null
                        inflightSession = null
                    }
                }
            }
        }
    }

    private suspend fun exchange(pair: TokenPair?): RefreshOutcome = try {
        if (pair != null) refresher.refresh(pair) else refresher.refreshCookies()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RefreshOutcome.Transient(e::class.simpleName)
    }

    /**
     * Rule 4a: whether a refresh begun at [asked] (before its connection was opened) and left without an answer is repeated now.
     * It may have been carried out: then the server still answers the same token, but only for a short while. Offline, waits for
     * the network within that time; the loss itself has not been reported ([UnreachedReport]), so that is somebody else's word.
     */
    private suspend fun mayAskAgain(session: Live, asked: Instant): Boolean {
        val left = timeToAskAgain(asked) ?: return false
        val connectivity = deps.connectivity
        if (connectivity != null) withTimeoutOrNull(left) { connectivity.status.first { it != NetworkStatus.Offline } } ?: return false
        // Read again: an app frozen while it waited comes back later than its timers say.
        return lock.withLock { current === session && !ending && !leaving } && timeToAskAgain(asked) != null
    }

    /** What is left of [REPEAT_WITHIN]; null when nothing is, or the clock was set back. */
    private fun timeToAskAgain(asked: Instant): Duration? =
        (REPEAT_WITHIN - (deps.clock.now() - asked)).takeIf { it > Duration.ZERO && it <= REPEAT_WITHIN }

    /**
     * Rule 12: the refresh cookie was refused. Null when the session is over; otherwise the verdict for the
     * waiting calls of a session that goes on ([RefreshVerdict.SessionEnded] when it went on as another account).
     */
    private suspend fun survivingRefusal(session: Live, accessRefused: Boolean): RefreshVerdict? =
        when (val status = askStatus()) {
            is CookieStatus.Live -> when {
                !status.accessValid -> null
                session.differsFrom(status.accountId) -> {
                    if (switchAccount(session, sessionOf(status, renewable = false))) RefreshVerdict.SessionEnded else null
                }
                else -> {
                    val next = session.accessOnly(status.accessExpiresAt)
                    val kept = lock.withLock { (current === session && !ending).also { if (it) current = next } }
                    if (kept) watchAccessExpiry(next)
                    if (kept) RefreshVerdict.Unavailable else RefreshVerdict.SessionEnded
                }
            }
            is CookieStatus.Unknown -> {
                val expired = session.accessExpiry?.let { it <= deps.clock.now() } ?: false
                if (accessRefused || expired) null else RefreshVerdict.Unavailable
            }
            CookieStatus.SignedOut, null -> null
        }

    override suspend fun logout() {
        awaitReady()
        logout(lock.withLock { current?.generation })
    }

    override suspend fun logout(generation: Long) {
        awaitReady()
        logout(session = generation)
    }

    /** Signs out of [session] and of no other one that began meanwhile; null: nobody was signed in. */
    private suspend fun logout(session: Long?) {
        if (session != null && lock.withLock { session in kept }) giveUp(session)
        if (lock.withLock { current?.let { it.generation != session } == true }) return
        farewell()
        if (teardown(SessionEnd.Logout, explicit = true, expected = null, session = session) || !cookies) return
        lock.withLock {
            if (current != null || ending) return
            // A question about the cookies asked before the sign-out must not bring the session back.
            epoch++
            mutableState.value = SessionState.Unauthenticated(SessionEnd.Logout)
        }
    }

    override suspend fun <T> signingOut(generation: Long, block: suspend () -> T): T {
        awaitReady()
        lock.withLock { departing += generation }
        try {
            // Ended by itself while the person was asked. Before the requests: the account may be back while they run.
            settleEnded(generation)
            return block()
        } finally {
            withContext(NonCancellable) {
                settleEnded(generation)
                lock.withLock { departing -= generation }
            }
        }
    }

    /** What an end of [generation] that came before the mark, or under another cause, has kept is given up. */
    private suspend fun settleEnded(generation: Long) {
        lock.withLock { teardownJob }?.join()
        giveUp(generation)
    }

    private suspend fun giveUp(generation: Long) {
        if (lock.withLock { generation !in kept }) return
        // No sign-in in between: the account's own would bring back what is being deleted.
        adoptLock.withLock {
            val account = lock.withLock { kept.remove(generation) } ?: return
            withContext(NonCancellable) { runHooks("discard", hooks.value) { it.onUnsentDiscarded(account) } }
        }
    }

    override fun keepsUnsent(cause: SessionEnd): Boolean = !discarding && (unasked && !endedGuest || keeps(cause))

    private fun keeps(cause: SessionEnd): Boolean = when (cause) {
        SessionEnd.AccountChanged -> true
        SessionEnd.Expired -> !cookies && !endedGuest
        // Rule 17: the vault refused the pair of the same account. Elsewhere this end is the app's own word (sessionLost).
        SessionEnd.StorageLost -> inBrowser && !cookies && !endedGuest
        else -> false
    }

    override suspend fun farewell() {
        awaitReady()
        val run = lock.withLock {
            if (current == null || ending || leaving || farewellDone == generation) {
                false
            } else {
                leaving = true
                farewellDone = generation
                true
            }
        }
        if (!run) return
        try {
            withContext(NonCancellable) {
                val all = farewells.value
                val finished = withTimeoutOrNull(config.farewellTimeout) {
                    coroutineScope {
                        for (hook in all) {
                            launch {
                                try {
                                    hook.beforeLogout()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    deps.logger.warn(TAG, e) { "farewell hook failed" }
                                }
                            }
                        }
                    }
                }
                if (finished == null) deps.logger.warn(TAG) { "farewell hooks cut off after ${config.farewellTimeout}" }
            }
        } finally {
            withContext(NonCancellable) { lock.withLock { leaving = false } }
        }
    }

    override suspend fun sessionLost(cause: SessionEnd): Boolean {
        awaitReady()
        if (lock.withLock { leaving }) return false
        return teardown(cause, explicit = false, expected = null)
    }

    /**
     * Ends the session. Order: the tokens are dropped from memory (new requests see no session at once), the
     * vault is cleared, every [LogoutHook] runs concurrently under one budget ([SessionConfig.logoutHookTimeout]),
     * then the state is published and [SessionEvent.Ended] emitted: an observer of "signed out" never still
     * finds the account's data, and a hook that hangs delays that moment by the budget at most. The next
     * [adopt] waits for this to finish. With [next], a sign-in made over this session, "signed out" is neither stored nor
     * published: the state goes from one account to the other.
     */
    private suspend fun teardown(
        cause: SessionEnd,
        explicit: Boolean,
        expected: Live?,
        session: Long? = null,
        next: Successor? = null,
        member: String? = null,
        unasked: Boolean = false,
    ): Boolean {
        val finished = Job()
        val ended = lock.withLock {
            val live = current
            when {
                ending -> null
                expected != null && live !== expected -> null
                session != null && live?.generation != session -> null
                live == null -> null
                else -> {
                    ending = true
                    discarding = live.generation in departing
                    this.unasked = unasked
                    endedGuest = live.kind == SessionKind.Anonymous && (member == null || !sameAccount(live.accountId, member))
                    current = null
                    last = live
                    following = cause == SessionEnd.AccountChanged
                    epoch++
                    returnsAtEnd = returnsSeen.value
                    teardownJob = finished
                    live
                }
            }
        } ?: return false
        val end = if (discarding && cause != SessionEnd.AccountChanged) SessionEnd.Logout else cause
        try {
            withContext(NonCancellable) {
                // The successor takes the record's place in one write: a process that ends in the hooks starts again as the
                // successor and sets aside what this account had not sent; as nobody it would delete it.
                val stored = next?.stored
                if (stored == null || !persist(stored, signIn = true)) {
                    clearVault()
                    next?.refused = inBrowser && stored != null
                }
                runHooks("logout", hooks.value) { it.onSessionEnd(end) }
                if (ended.accountId != null && keepsUnsent(end)) lock.withLock { kept[ended.generation] = ended.accountId }
                val settled = if (next?.refused == true) SessionEnd.StorageLost else end
                if (next == null || next.refused) {
                    mutableState.value = SessionState.Unauthenticated(settled)
                    mutableEvents.tryEmit(SessionEvent.Ended(settled))
                }
            }
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    ending = false
                    if (teardownJob === finished) teardownJob = null
                }
                finished.complete()
            }
        }
        deps.logger.info(TAG) { "session ended: $end (explicit=$explicit)" }
        return true
    }

    /** The account's session is named right after this: whoever keeps data by account makes room for it. */
    private suspend fun announce(accountId: String?) {
        following = true
        runHooks("start", starts.value) { it.beforeSession(accountId) }
    }

    /** Every hook starts at once; all of them share [SessionConfig.logoutHookTimeout], after which the rest are cancelled. */
    private suspend fun <H> runHooks(what: String, all: List<H>, call: suspend (H) -> Unit) {
        if (all.isEmpty()) return
        val running = all.map { hook ->
            deps.scope.launch {
                try {
                    call(hook)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    deps.logger.warn(TAG, e) { "$what hook failed" }
                }
            }
        }
        val done = withTimeoutOrNull(config.logoutHookTimeout) { running.joinAll() }
        if (done == null) {
            deps.logger.warn(TAG) { "$what hooks cut off after ${config.logoutHookTimeout}" }
            running.forEach { it.cancel() }
        }
    }

    override fun registerFarewellHook(hook: FarewellHook): AutoCloseable {
        farewells.update { it + hook }
        return AutoCloseable { farewells.update { list -> list - hook } }
    }

    override fun registerLogoutHook(hook: LogoutHook): AutoCloseable {
        hooks.update { it + hook }
        return AutoCloseable { hooks.update { list -> list - hook } }
    }

    override fun registerStartHook(hook: SessionStartHook): AutoCloseable {
        starts.update { it + hook }
        return AutoCloseable { starts.update { list -> list - hook } }
    }

    /** The question after a refusal that is open now, and the session it is about. Guarded by [lock]. */
    private var question: Deferred<Boolean>? = null
    private var questionSession: Long? = null

    override val authenticator: RequestAuthenticator = object : RequestAuthenticator {
        override suspend fun accessToken(): String? = this@DefaultSessionManager.accessToken()

        override suspend fun refresh(failedToken: String?): RefreshVerdict = this@DefaultSessionManager.refresh(failedToken)

        override suspend fun refresh(failed: SessionCredential): RefreshVerdict =
            this@DefaultSessionManager.refresh(failed.stamp, failed.session)

        override suspend fun credential(): SessionCredential? = this@DefaultSessionManager.credential()

        override fun caller(): SessionCaller? = if (cookies) shown() else null

        override suspend fun callerWhenReady(): SessionCaller? {
            awaitReady()
            return shown()
        }

        override fun isSucceeded(left: SessionCaller): Boolean = cookies && following || super.isSucceeded(left)

        private fun shown(): SessionCaller? = when (val now = mutableState.value) {
            is SessionState.Authenticated -> SessionCaller(since(now.generation), now.accountId)
            is SessionState.Anonymous -> SessionCaller(since(now.generation), now.accountId)
            else -> null
        }

        private fun since(generation: Long): Long = named?.takeIf { it.generation == generation }?.since ?: generation

        override val identityChanges: Flow<Unit>
            get() = if (!cookies) emptyFlow() else mutableState.map { caller()?.accountId }.distinctUntilChanged().drop(1).map { }

        override suspend fun settleIdentity() {
            val seen = returnsSeen.value
            returnsAnswered.first { it >= seen }
        }

        override suspend fun recheckIdentity(refused: SessionCredential): IdentityVerdict {
            // A bearer token does not change hands, and there is no call that says whose a refused one is.
            if (!cookies) return IdentityVerdict.Unknown
            // The caller may go away; the question is the session's, and every write and socket refused while it is open
            // takes its answer: a page that comes back to twenty refusals asks once.
            val open = lock.withLock {
                question?.takeIf { it.isActive && questionSession == refused.session } ?: deps.scope.async {
                    checkLock.withLock {
                        lock.withLock { current }?.takeIf { it.since == refused.session }?.let { recheckLive(it, usable = true) } == true
                    }
                }.also {
                    question = it
                    questionSession = refused.session
                }
            }
            val same = open.await()
            return when {
                lock.withLock { current }?.since != refused.session -> IdentityVerdict.Changed
                same -> IdentityVerdict.Same
                else -> IdentityVerdict.Unknown
            }
        }
    }

    /** A read that timed out is not [VaultRead.Unreadable]: that would delete a session the vault still has. */
    private suspend fun readVault(): VaultRead = try {
        deps.vault.read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        VaultRead.Unreadable(vaultFailure(e)::class.simpleName ?: "read failed")
    }

    /**
     * [e], when it is a failure of the vault; rethrown when it is not. What JavaScript throws is no [Exception]
     * (a full or forbidden browser storage), so in a browser every throwable is one.
     * Callers that write or delete rethrow a cancellation only when they were cancelled themselves: a timeout of the
     * vault's own is a failure too.
     */
    private fun vaultFailure(e: Throwable): Throwable = if (e is Exception || inBrowser) e else throw e

    /**
     * Writes [session]; false when it failed: a failing vault keeps the session in memory for this process only, except that
     * in a browser a [signIn] fails for it (rule 17).
     */
    private suspend fun persist(session: StoredSession, signIn: Boolean = false): Boolean = try {
        deps.vault.write(session)
        true
    } catch (e: Throwable) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        vaultFailure(e)
        if (signIn && inBrowser) {
            deps.logger.error(TAG, e) { "$SIGN_IN_REFUSED $BROWSER_SESSION_CHOICES" }
        } else {
            deps.logger.warn(TAG, e) { "vault write failed; the session lives in memory until the process ends" }
        }
        false
    }

    private suspend fun clearVault() {
        try {
            deps.vault.clear()
        } catch (e: Throwable) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            vaultFailure(e)
            deps.logger.warn(TAG, e) { "vault clear failed" }
        }
    }

    private fun stateFor(live: Live): SessionState = when (live.kind) {
        SessionKind.Authenticated -> SessionState.Authenticated(live.generation, live.accountId)
        SessionKind.Anonymous -> SessionState.Anonymous(live.generation, live.accountId)
    }
}

/** Rule 17, in the log of a page whose vault did not take the pair. */
private const val SIGN_IN_REFUSED =
    "sign-in failed: the TokenVault refused the token pair, and a browser session is not kept in page memory alone."

/** Events closer than this are one return of the person (a tab shown reports its visibility and its focus). */
private val SAME_RETURN = 300.milliseconds

/** How long a sign-in waits for the word whose the cookies are. */
private val IDENTITY_PATIENCE = 3.seconds

/** Less than the 10 s for which the backend answers a refresh token it has just rotated; after that it ends the session. */
private val REPEAT_WITHIN = 8.seconds

/** Rule 11: how many answers in a row that asking again cannot change end the retries. */
private const val MAX_REFUSALS = 5

/** The pauses between questions without a verdict (rule 11); the last one repeats. */
private val RETRY_BACKOFF = listOf(2.seconds, 5.seconds, 15.seconds, 30.seconds, 60.seconds)

/** [configured], clamped to [PROACTIVE_WINDOW_SHARE] of the token's `exp − iat` when it carries `iat`. */
internal fun effectiveProactiveWindow(configured: Duration, issuedAt: Instant?, expiry: Instant): Duration {
    val issued = issuedAt ?: return configured
    val lifetime = expiry - issued
    if (lifetime <= Duration.ZERO) return configured
    return minOf(configured, lifetime * PROACTIVE_WINDOW_SHARE)
}

