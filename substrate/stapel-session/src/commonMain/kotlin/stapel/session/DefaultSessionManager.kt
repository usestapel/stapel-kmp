package stapel.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCredential
import stapel.network.SessionMode
import stapel.runtime.NetworkStatus
import stapel.runtime.SessionTelemetryEvent
import stapel.runtime.info
import stapel.runtime.warn
import stapel.session.vault.StoredSession
import stapel.session.vault.VaultRead
import kotlin.time.Duration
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
) {
    val credential: SessionCredential
        get() = tokens?.let { SessionCredential.Bearer(it.accessToken, generation) } ?: SessionCredential.Cookies(rotation, generation)

    companion object {
        /** A live session from an issued [pair]; [keepTokens] is false for a cookie session. */
        fun of(pair: TokenPair, kind: SessionKind, keepTokens: Boolean, rotation: Long, generation: Long): Live = Live(
            kind = kind,
            tokens = if (keepTokens) pair else null,
            accountId = jwtAccountId(pair.accessToken),
            accessExpiry = pair.accessExpiry,
            issuedAt = jwtIssuedAt(pair.accessToken),
            rotation = rotation,
            generation = generation,
        )
    }
}

internal class DefaultSessionManager(
    private val deps: SessionDependencies,
    private val refresher: TokenRefresher,
    private val config: SessionConfig,
) : SessionManager {
    /** [SessionMode.HttpOnlyCookies]: no token is kept, the vault is not used. */
    private val cookies = config.mode == SessionMode.HttpOnlyCookies

    private val mutableState = MutableStateFlow<SessionState>(SessionState.Initializing)
    override val state: StateFlow<SessionState> = mutableState.asStateFlow()

    private val mutableEvents = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<SessionEvent> = mutableEvents.asSharedFlow()

    private val hooks = MutableStateFlow<List<LogoutHook>>(emptyList())
    private val farewells = MutableStateFlow<List<FarewellHook>>(emptyList())

    /** Guards [current], [generation], [inflight], [ending], [leaving], [farewellDone]. Never held across a refresh call or a hook. */
    private val lock = Mutex()
    private var current: Live? = null
    private var generation = 0L
    private var inflight: Deferred<RefreshVerdict>? = null

    /** The session [inflight] rotates; a refresh for another session never joins it. */
    private var inflightSession: Live? = null
    private var ending = false

    /** Completes when the running teardown's hooks finished or were cut off; [adopt] waits for it. */
    private var teardownJob: Job? = null

    /** The farewell hooks are running (rule 6a): a rejected refresh or [sessionLost] does not end the session meanwhile. */
    private var leaving = false

    /** The generation whose farewell already ran. */
    private var farewellDone = 0L
    private var rotationInterrupted = false

    private val restoreLock = Mutex()
    private var restored = false

    override suspend fun restore() {
        restoreLock.withLock {
            if (restored) return
            restored = true
            if (cookies) {
                probeCookies()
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
     * The cold start of a cookie session: the cookies are httpOnly, so only the refresh endpoint can say whether
     * they exist. A probe that finds nothing (refused, unreachable, not attempted) settles signed out without an
     * [SessionEvent.Ended]: there was no session to lose.
     */
    private suspend fun probeCookies() {
        val probe = when (config.cookieProbe) {
            CookieProbe.Always -> true
            CookieProbe.Never -> false
            CookieProbe.WhenHinted -> deps.hint.present()
        }
        val outcome = if (!probe) {
            null
        } else {
            try {
                refresher.refreshCookies()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RefreshOutcome.Transient(e::class.simpleName)
            }
        }
        if (outcome is RefreshOutcome.Rotated) {
            val kind = if (jwtIsAnonymous(outcome.tokens.accessToken)) SessionKind.Anonymous else SessionKind.Authenticated
            val live = lock.withLock {
                Live.of(outcome.tokens, kind, keepTokens = false, rotation = 1, generation = ++generation).also { current = it }
            }
            mutableState.value = stateFor(live)
            return
        }
        if (outcome is RefreshOutcome.Transient) deps.logger.info(TAG) { "cookie probe reached no verdict: ${outcome.detail}" }
        mutableState.value = SessionState.Unauthenticated(null)
    }

    override suspend fun awaitReady(): SessionState = state.first { it !is SessionState.Initializing }

    override suspend fun adopt(tokens: TokenPair, kind: SessionKind) {
        // The previous session's local erasure finishes (or is cut off) before the next session starts.
        lock.withLock { teardownJob }?.join()
        val next = lock.withLock {
            val live = Live.of(tokens, kind, keepTokens = !cookies, rotation = 1, generation = ++generation)
            if (!cookies) persist(StoredSession(tokens, kind))
            current = live
            rotationInterrupted = false
            live
        }
        restoreLock.withLock { restored = true }
        mutableState.value = stateFor(next)
    }

    override suspend fun accessToken(): String? = (credential() as? SessionCredential.Bearer)?.token

    /** The credential for the next request, refreshing first when the access credential is about to expire. */
    internal suspend fun credential(): SessionCredential? {
        awaitReady()
        val session = lock.withLock { current } ?: return null
        val credential = session.credential
        if (!needsProactiveRefresh(session)) return credential
        return when (refresh(credential.stamp)) {
            is RefreshVerdict.Refreshed -> lock.withLock { current }?.credential
            RefreshVerdict.Unavailable, is RefreshVerdict.Deferred -> credential
            RefreshVerdict.SessionEnded, RefreshVerdict.NoSession -> null
        }
    }

    override suspend fun currentTokens(): TokenPair? {
        awaitReady()
        return lock.withLock { current?.tokens }
    }

    private fun needsProactiveRefresh(session: Live): Boolean {
        if (config.proactiveRefreshWindow <= Duration.ZERO) return false
        if (deps.connectivity?.status?.value == NetworkStatus.Offline) return false
        val expiry = session.accessExpiry ?: return false
        return expiry - deps.clock.now() < effectiveProactiveWindow(config.proactiveRefreshWindow, session.issuedAt, expiry)
    }

    override suspend fun refresh(failedToken: String?): RefreshVerdict = refresh(failedToken, session = null)

    /**
     * Rule 3 with identity: [session] is the generation the failed request was issued under. A request of an
     * ended session is answered [RefreshVerdict.SessionEnded], never with the current session's credential.
     */
    internal suspend fun refresh(failedToken: String?, session: Long?): RefreshVerdict {
        awaitReady()
        val job = lock.withLock {
            val live = current ?: return RefreshVerdict.NoSession
            if (session != null && session != live.generation) return RefreshVerdict.SessionEnded
            val stamp = live.credential.stamp
            if (failedToken != null && stamp != failedToken) {
                // Rule 3: the credential that failed is already superseded (same session); replay with the current one.
                return RefreshVerdict.Refreshed(stamp)
            }
            inflight?.takeIf { inflightSession === live } ?: deps.scope.async(start = CoroutineStart.LAZY) { rotate(live) }.also {
                inflight = it
                inflightSession = live
                it.start()
            }
        }
        return job.await()
    }

    private suspend fun rotate(session: Live): RefreshVerdict {
        try {
            val pair = session.tokens
            if (pair != null) {
                val marked = StoredSession(pair, session.kind, rotationStartedAt = deps.clock.now())
                lock.withLock { if (current === session) persist(marked) }
            }
            val outcome = try {
                if (pair != null) refresher.refresh(pair) else refresher.refreshCookies()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RefreshOutcome.Transient(e::class.simpleName)
            }
            return when (outcome) {
                is RefreshOutcome.Rotated -> {
                    val next = Live.of(outcome.tokens, session.kind, keepTokens = pair != null, rotation = session.rotation + 1, generation = session.generation)
                    val applied = lock.withLock {
                        if (current !== session || ending) {
                            false
                        } else {
                            // Rule 5: in the vault before any waiter sees it.
                            next.tokens?.let { persist(StoredSession(it, next.kind)) }
                            current = next
                            rotationInterrupted = false
                            true
                        }
                    }
                    // The session this rotation belonged to ended meanwhile: its waiters never get another one's token.
                    if (!applied) return RefreshVerdict.SessionEnded
                    mutableEvents.tryEmit(SessionEvent.Refreshed)
                    RefreshVerdict.Refreshed(next.credential.stamp)
                }
                is RefreshOutcome.Rejected -> {
                    if (rotationInterrupted) {
                        deps.telemetry.sessionEvent(
                            SessionTelemetryEvent("rotation_interrupted", mapOf("cause" to outcome.cause.name)),
                        )
                    }
                    // Rule 6a: a sign-out is under way; it ends the session as Logout right after.
                    if (!lock.withLock { leaving }) teardown(outcome.cause, explicit = false, expected = session)
                    RefreshVerdict.SessionEnded
                }
                is RefreshOutcome.Transient -> {
                    if (pair != null) lock.withLock { if (current === session) persist(StoredSession(pair, session.kind)) }
                    deps.logger.info(TAG) { "refresh reached no verdict: ${outcome.detail}" }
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

    override suspend fun logout() {
        awaitReady()
        farewell()
        teardown(SessionEnd.Logout, explicit = true, expected = null)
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
     * [adopt] waits for this to finish.
     */
    private suspend fun teardown(cause: SessionEnd, explicit: Boolean, expected: Live?): Boolean {
        val finished = Job()
        val proceed = lock.withLock {
            when {
                ending -> false
                expected != null && current !== expected -> false
                current == null -> false
                else -> {
                    ending = true
                    current = null
                    teardownJob = finished
                    true
                }
            }
        }
        if (!proceed) return false
        try {
            withContext(NonCancellable) {
                clearVault()
                runLogoutHooks(cause)
                mutableState.value = SessionState.Unauthenticated(cause)
                mutableEvents.tryEmit(SessionEvent.Ended(cause))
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
        deps.logger.info(TAG) { "session ended: $cause (explicit=$explicit)" }
        return true
    }

    /** Every hook starts at once; all of them share [SessionConfig.logoutHookTimeout], after which the rest are cancelled. */
    private suspend fun runLogoutHooks(cause: SessionEnd) {
        val all = hooks.value
        if (all.isEmpty()) return
        val running = all.map { hook ->
            deps.scope.launch {
                try {
                    hook.onSessionEnd(cause)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    deps.logger.warn(TAG, e) { "logout hook failed" }
                }
            }
        }
        val done = withTimeoutOrNull(config.logoutHookTimeout) { running.joinAll() }
        if (done == null) {
            deps.logger.warn(TAG) { "logout hooks cut off after ${config.logoutHookTimeout}" }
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

    override val authenticator: RequestAuthenticator = object : RequestAuthenticator {
        override suspend fun accessToken(): String? = this@DefaultSessionManager.accessToken()

        override suspend fun refresh(failedToken: String?): RefreshVerdict = this@DefaultSessionManager.refresh(failedToken)

        override suspend fun refresh(failed: SessionCredential): RefreshVerdict =
            this@DefaultSessionManager.refresh(failed.stamp, failed.session)

        override suspend fun credential(): SessionCredential? = this@DefaultSessionManager.credential()
    }

    private suspend fun readVault(): VaultRead = try {
        deps.vault.read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        VaultRead.Unreadable(e::class.simpleName ?: "read failed")
    }

    /** Writes [session]; a failing vault keeps the session in memory for this process only. */
    private suspend fun persist(session: StoredSession) {
        try {
            deps.vault.write(session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deps.logger.warn(TAG, e) { "vault write failed; the session lives in memory until the process ends" }
        }
    }

    private suspend fun clearVault() {
        try {
            deps.vault.clear()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deps.logger.warn(TAG, e) { "vault clear failed" }
        }
    }

    private fun stateFor(live: Live): SessionState = when (live.kind) {
        SessionKind.Authenticated -> SessionState.Authenticated(live.generation, live.accountId)
        SessionKind.Anonymous -> SessionState.Anonymous(live.generation, live.accountId)
    }
}

/** [configured], clamped to [PROACTIVE_WINDOW_SHARE] of the token's `exp − iat` when it carries `iat`. */
internal fun effectiveProactiveWindow(configured: Duration, issuedAt: Instant?, expiry: Instant): Duration {
    val issued = issuedAt ?: return configured
    val lifetime = expiry - issued
    if (lifetime <= Duration.ZERO) return configured
    return minOf(configured, lifetime * PROACTIVE_WINDOW_SHARE)
}

