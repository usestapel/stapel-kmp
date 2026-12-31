@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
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
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.session.vault.VaultRead
import stapel.wire.CallAccount
import stapel.wire.sameAccount
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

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
    /** The server's id of the session, when the token names it. */
    val sessionId: String? = null,
    /** What a request is of: the generation this account has been signed in since. Signing in over its own session keeps it. */
    val since: Long = generation,
) {
    val credential: SessionCredential
        get() = tokens?.let { SessionCredential.Bearer(it.accessToken, since, accountId) }
            ?: SessionCredential.Cookies(rotation, since, accountId)

    /** This session signed in over [before]; of the same account, a request of [before]'s goes on in it. */
    fun over(before: Live?): Live =
        if (before?.accountId == null || !sameAccount(before.accountId, accountId)) this
        else Live(kind, tokens, accountId, accessExpiry, issuedAt, before.rotation + 1, generation, renewable, sessionId, before.since)

    /** This session on its access cookie alone, until [expiry]. */
    fun accessOnly(expiry: Instant?): Live =
        Live(kind, tokens, accountId, expiry, issuedAt, rotation, generation, renewable = false, sessionId = sessionId, since = since)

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
            sessionId = jwtSessionId(pair.accessToken),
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
        val sessionId: String?,
    ) : CookieFinding {
        fun live(generation: Long) =
            Live(kind, null, accountId, accessExpiry, issuedAt, rotation = 1, generation = generation, renewable = renewable, sessionId = sessionId)
    }

    /** The server's definite "nobody". */
    data object Nobody : CookieFinding

    /** Signed out of here (rule 18), and the server has not cleared the cookies. [marked]: the next load knows it too. */
    class Left(val marked: Boolean) : CookieFinding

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

    /** The refresh a sign-out has waited for in vain. Guarded by [lock]. */
    private var waitedOut: Job? = null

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

    private val marks = SignOutMarks(deps.signOutMarks, "signed-out", shared = cookies, deps.ids, ::markFailed)

    /** The same for the pair of [SessionDependencies.legacyVault], which has a life of its own. */
    private val legacyMarks = SignOutMarks(deps.signOutMarks, "signed-out-earlier", shared = cookies, deps.ids, ::markFailed)

    /** Rule 20. */
    private val journal = TabJournal(deps.otherTabs, deps.ids) { e -> deps.logger.warn(TAG, e) { "the other tabs cannot be told" } }

    /** The refresh tokens the vault may hold: the last one it took, and those it refused since (a refused write may have landed). */
    @Volatile
    private var vaulted: List<String> = emptyList()

    /** False until this process read or wrote the vault: then there may be more in it than [vaulted]. */
    @Volatile
    private var vaultKnown = false

    /** Counts what was given to the vault to store: a deletion that ends late tells by it whether anything came after it. */
    @Volatile
    private var vaultWrites = 0

    /** The live session that is marked as signed out of: nothing more of it is written to the vault. Guarded by [lock]. */
    private var markedSession = 0L

    /** The last session that ended as a sign-out: a refresh answered after its end is revoked too. Guarded by [lock]. */
    private var signedOutOf = 0L

    /** Cookies: when a refresh last set those of the current session, and the session that got them after its farewell. Guarded by [lock]. */
    private var renewedAt: Instant? = null
    private var renewedLeaving = 0L

    /** Cookies: the sessions a late refresh must not bring back ([endReturned]), one an account. Guarded by [lock]. */
    private val gone = mutableListOf<Gone>()

    /** The [epoch] in which another tab was seen to sign in: the cookies are its session's. Guarded by [lock]. */
    private var signInElsewhere = -1L

    /** Rule 19. */
    private val owed = OwedSignOuts(
        deps.owedSignOuts.takeUnless { cookies }, deps.scope, deps.clock, deps.connectivity, deps.logger,
        tell = { debt -> debt.tell { askRevoke(it, accountId = null) } },
        pause = ::pauseOrWake,
        say = !cookies && deps.vault !is InMemoryTokenVault,
    )

    /** Rule 21. */
    private val gate = SignInGate()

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
    private var watching = false

    override suspend fun restore() {
        restoreLock.withLock {
            if (restored) return
            restored = true
            watch()
            try {
                if (cookies) {
                    checkLock.withLock {
                        attempt(force = false)
                        keepAsking()
                    }
                } else {
                    restoreStored()
                    // Signed out of in another tab while the vault was read: nobody was signed in here yet to heed it.
                    deps.scope.launch { heedTabs() }
                    deps.scope.launch { takeUpOwed() }
                }
            } catch (e: CancellationException) {
                // The next call starts anew, or everybody would wait for ever.
                if (!mutableState.value.settled && !retrying) restored = false
                throw e
            }
        }
    }

    /** Once: a start cancelled on the way is followed by another, or by a sign-in. Under [restoreLock]. */
    private fun watch() {
        if (watching) return
        watching = true
        journal.catchUp()
        watchTabs()
        if (cookies) {
            watchReturns()
        } else {
            if (owed.lasting) {
                val network = deps.connectivity?.status?.drop(1)?.filter { it is NetworkStatus.Online }?.map { }
                val chances = heardFromNow(listOfNotNull(network, deps.lifecycle?.returns))
                deps.scope.launch { chances.collect { takeUpOwed() } }
            }
            // Rule 18: what could not be read while the device was locked.
            val returns = deps.lifecycle?.returns ?: return
            deps.scope.launch(start = CoroutineStart.UNDISPATCHED) { returns.collect { readMarkAgain() } }
        }
    }

    /** Settles the state by what the vault and the mark say. Under [restoreLock]. */
    private suspend fun restoreStored() {
        var read = readVault()
        val mark = marks.read()
        (read as? VaultRead.Present)?.session?.let { stored ->
            if (mark == null || stored.tokens.refreshToken in mark) return stayOut(stored, readable = mark != null)
        }
        val marker = (read as? VaultRead.Present)?.session?.rotationStartedAt
        if (marker != null) {
            // Never longer than the window: the clock may have been set back since.
            val age = (deps.clock.now() - marker).coerceAtLeast(Duration.ZERO)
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
        // It names nothing the vault holds: that was deleted, or a sign-in took its place.
        if (mark?.isEmpty == false && read !is VaultRead.Unreadable) marks.remove()
        when (read) {
            VaultRead.Empty -> mutableState.value = SessionState.Unauthenticated(null)
            is VaultRead.Unreadable -> if (read.lost) discardLost(read.reason, signedOut = mark?.isEmpty == false) else {
                deps.logger.warn(TAG) { "vault unreadable: ${read.reason}" }
                // Nobody is known to have signed out: the record may be readable at the next start.
                mutableState.value = SessionState.Unauthenticated(SessionEnd.StorageLost, Erasure.Unknown)
                mutableEvents.tryEmit(SessionEvent.Ended(SessionEnd.StorageLost))
            }
            is VaultRead.Present -> {
                val live = lock.withLock {
                    Live.of(read.session.tokens, read.session.kind, keepTokens = true, rotation = 0, generation = ++generation)
                        .also {
                            current = it
                            owed.forget(it.accountId)
                        }
                }
                mutableState.value = stateFor(live)
            }
        }
    }

    /** Rule 8: nobody can come back through a record that can never be read, so nothing is left even when deleting it fails. */
    private suspend fun discardLost(reason: String, signedOut: Boolean) {
        deps.logger.warn(TAG) { "the stored sign-in is lost: $reason" }
        val told = (mutableState.value as? SessionState.Unauthenticated)?.cause == SessionEnd.StorageLost
        if (clearVault() == true) marks.remove()
        mutableState.value = SessionState.Unauthenticated(SessionEnd.StorageLost.takeUnless { signedOut })
        if (!signedOut && !told) mutableEvents.tryEmit(SessionEvent.Ended(SessionEnd.StorageLost))
    }

    /** Rule 8: the person signs out of whatever it is that could not be read. */
    private suspend fun signOutUnread() {
        restoreLock.withLock {
            adoptLock.withLock {
                if ((mutableState.value as? SessionState.Unauthenticated)?.erasure != Erasure.Unknown) return
                withContext(NonCancellable) {
                    val stored = (readVault() as? VaultRead.Present)?.session
                    // No server was told: until now nobody could say whose it was.
                    val debt = stored?.let { owe(it.tokens, jwtAccountId(it.tokens.accessToken), generation = 0, first = true) }
                    mutableState.value = SessionState.Unauthenticated(SessionEnd.Logout, erase())
                    debt?.let { owed.release(it) }
                }
            }
        }
    }

    /** Rule 20. The person's return counts: a tab that slept may have missed the word. */
    private fun watchTabs() {
        val tabs = deps.otherTabs ?: return
        val words = heardFromNow(listOfNotNull(tabs.changes, deps.lifecycle?.returns))
        deps.scope.launch { words.collect { heedTabs() } }
    }

    /**
     * What any of [sources] says from this call on; several words before the next look are one. `merge()` would begin to
     * listen some turns of the dispatcher later, and a return in between would be lost: the start has already asked.
     */
    private fun heardFromNow(sources: List<Flow<Unit>>): Flow<Unit> {
        val heard = Channel<Unit>(Channel.CONFLATED)
        for (source in sources) deps.scope.launch(start = CoroutineStart.UNDISPATCHED) { source.collect { heard.trySend(Unit) } }
        return heard.receiveAsFlow()
    }

    private suspend fun heedTabs() {
        // Before the news: a session that begins from here on is newer than they are.
        val live = lock.withLock { current.takeUnless { leaving } }
        // Without a session yet: a start that is still asking may find one, and a sign-out is about that one too.
        val news = journal.news(keep = live == null)
        val signIn = news.any { it.out == null }
        val signedOut = live != null && news.any { it.signsOut(live.accountId) }
        if (live != null && signedOut && (cookies || goneFromVault(live))) {
            val ended = teardown(SessionEnd.OtherTab, explicit = false, expected = null, session = live.generation, keepVault = true)
            val renewed = cookies && lock.withLock { renewedAt?.let { deps.clock.now() - it < WORD_OF_ANOTHER_TAB } == true }
            // Before this tab knew, a refresh of its own may have set the cookies the sign-out had cleared.
            if (ended && renewed && !signIn) followAnswer(live, live.accountId)
        }
        if (signIn) lock.withLock { signInElsewhere = epoch }
        noteReturns(news)
        if (signIn) if (cookies) askNow() else takeFromVault(anew = signedOut)
    }

    /** What other tabs did, oldest first, about the accounts that were signed out of here. */
    private suspend fun noteReturns(news: List<TabEvent>) = lock.withLock {
        for (it in gone) for (event in news) {
            val account = it.live.accountId ?: continue
            if (event.out == null) {
                it.returned = event.signsIn(account) == true
                it.mayReturn = event.signsIn(account) != false
            } else if (event.signsOut(account)) {
                it.returned = false
                it.mayReturn = false
            }
        }
    }

    /** Whether the pair of [live] was deleted, replaced by another account's, or marked, by what another tab did. */
    private suspend fun goneFromVault(live: Live): Boolean = when (val read = peekVault()) {
        VaultRead.Empty -> true
        is VaultRead.Present ->
            live.differsFrom(jwtAccountId(read.session.tokens.accessToken)) || marks.read()?.contains(read.session.tokens.refreshToken) == true
        is VaultRead.Unreadable -> false
    }

    /** Another tab signed in: when it shares the vault, its session is this tab's too. [anew]: also when it is of the same account. */
    private suspend fun takeFromVault(anew: Boolean) {
        restoreLock.withLock {
            adoptLock.withLock {
                val stored = (peekVault() as? VaultRead.Present)?.session ?: return
                if (marks.read()?.contains(stored.tokens.refreshToken) != false) return
                val live = lock.withLock { current }
                if (live == null) journal.catchUp()
                val account = jwtAccountId(stored.tokens.accessToken)
                when {
                    live == null -> Unit
                    live.differsFrom(account) -> if (!teardown(SessionEnd.AccountChanged, explicit = false, expected = null, session = live.generation, keepVault = true)) return
                    !anew || live.tokens == stored.tokens -> return
                    // The account signed out and in again: this tab's pair went with the sign-out.
                    else -> {
                        readVault()
                        lock.withLock {
                            if (current?.generation != live.generation || ending) return
                            current = Live.of(stored.tokens, stored.kind, keepTokens = true, rotation = live.rotation + 1, generation = live.generation, known = live.accountId, since = live.since)
                        }
                        return
                    }
                }
                restoreStored()
                following = false
                val found = lock.withLock { current } ?: return
                val from = live?.accountId
                val to = found.accountId
                mutableEvents.tryEmit(if (from != null && to != null) SessionEvent.AccountSwitched(from, to) else SessionEvent.Discovered(to))
            }
        }
    }

    /** Rules 8 and 18: a start could not read the vault, or the mark. Whatever cannot be read now either leaves things as they are. */
    private suspend fun readMarkAgain() {
        restoreLock.withLock {
            adoptLock.withLock {
                if ((mutableState.value as? SessionState.Unauthenticated)?.erasure != Erasure.Unknown) return
                val read = readVault()
                if (read is VaultRead.Unreadable && !read.lost || read is VaultRead.Present && marks.read() == null) return
                restoreStored()
                deps.scope.launch { takeUpOwed() }
                val found = lock.withLock { current } ?: return
                mutableEvents.tryEmit(SessionEvent.Discovered(found.accountId))
            }
        }
    }

    /**
     * Rule 18: the vault still holds the pair of somebody who signed out. When the mark is not [readable] it cannot be said
     * whether they did: nobody is signed in, and nothing is deleted.
     */
    private suspend fun stayOut(stored: StoredSession, readable: Boolean) {
        if (!readable) {
            deps.logger.warn(TAG) { "the sign-out mark cannot be read; nobody is signed in with the stored pair in this run" }
            mutableState.value = SessionState.Unauthenticated(SessionEnd.StorageLost, Erasure.Unknown)
            return
        }
        deps.logger.info(TAG) { "the stored pair was signed out of; deleting it again" }
        // A start cancelled in between would leave a debt that is never told in this run.
        withContext(NonCancellable) {
            val debt = owe(stored.tokens, jwtAccountId(stored.tokens.accessToken), generation = 0, first = true)
            mutableState.value = SessionState.Unauthenticated(null, erase())
            debt?.let { owed.release(it) }
        }
    }

    /**
     * Rule 18 with cookies: ends the sign-out a mark tells of. Null when there is none, or the cookies are of another account
     * by now: then they say who is signed in.
     */
    private suspend fun finishSignOut(asked: Long, known: String? = null): CookieFinding? {
        val mark = marks.read() ?: return CookieFinding.NoVerdict(repeatable = true)
        if (mark.isEmpty) return null
        // A sign-in made meanwhile, here or in another tab, took the mark away.
        return endCookies(mark, known, { cookieMark(it) in mark }) { lock.withLock { epoch } == asked && marks.read()?.isEmpty == false && !signInTold() }
    }

    /** Whether another tab has signed in since this one last looked. */
    private fun signInTold(): Boolean = journal.news(keep = true).any { it.out == null }

    /**
     * The server's sign-out of the cookies, unless they are of an account that is not one of [ours] by now: then null. [known]: whose
     * they are, should the status not say.
     */
    private suspend fun endCookies(mark: SignOutMark, known: String?, ours: (String) -> Boolean, stands: suspend () -> Boolean): CookieFinding? {
        val status = askStatus()
        var account = known
        when (status) {
            is CookieStatus.Unknown -> return CookieFinding.NoVerdict(status.repeatable)
            is CookieStatus.Live -> {
                account = status.accountId ?: (identify(status) as? CookieFinding.Session)?.accountId ?: known
                if (account != null && !ours(account)) return othersCookies()
            }
            // The refresh cookie may be out of the status call's reach.
            CookieStatus.SignedOut, null -> Unit
        }
        var outcome = gate.pass(stands, late = false) { askRevoke(null, account) }
        if (outcome == RevokeOutcome.OtherAccount) {
            // Somebody signed in since, or the access cookie ran out and the server knows nobody: a refresh tells the two apart.
            if (!stands()) return CookieFinding.NoVerdict(repeatable = true)
            val renewed = askRefresh { refresher.refreshCookies() }
            if (renewed is RefreshOutcome.Transient) return CookieFinding.NoVerdict(renewed.repeatable)
            val now = (renewed as? RefreshOutcome.Rotated)?.let { sessionOf(it.tokens).accountId } ?: when (val again = askStatus()) {
                is CookieStatus.Unknown -> return CookieFinding.NoVerdict(again.repeatable)
                is CookieStatus.Live -> again.accountId
                CookieStatus.SignedOut, null -> {
                    // Nothing is left to end, and a call that names nobody would end a sign-in made since in another tab.
                    if (renewed is RefreshOutcome.Rejected && !renewed.unasked) return CookieFinding.Nobody.also { marks.remove() }
                    null
                }
            }
            if (now != null && !ours(now)) return othersCookies()
            // Without a refresh the server would know nobody again.
            outcome = gate.pass(stands, late = false) { askRevoke(null, now.takeIf { renewed is RefreshOutcome.Rotated }) }
        }
        return when (outcome) {
            RevokeOutcome.Revoked -> CookieFinding.Nobody.also { marks.remove() }
            null, is RevokeOutcome.NoAnswer, RevokeOutcome.OtherAccount -> CookieFinding.NoVerdict(repeatable = true)
            RevokeOutcome.Refused, RevokeOutcome.Unsupported -> leftOrNew(mark, status)
        }
    }

    /** The session that was signed out of is gone from the browser: the cookies say who is signed in. */
    private suspend fun othersCookies(): CookieFinding? {
        marks.remove()
        return null
    }

    /**
     * Nobody can end the session of the cookies. A sign-in made elsewhere (a redirect, a link in a mail) is not kept out for
     * ever: another session of the account than the one the mark names is signed in, and where the token names none the mark
     * holds for this load only.
     */
    private suspend fun leftOrNew(mark: SignOutMark, status: CookieStatus?): CookieFinding? {
        if (status == CookieStatus.SignedOut || mark.isEmpty) return CookieFinding.Left(marked = !mark.isEmpty)
        val found = when (val outcome = askRefresh { refresher.refreshCookies() }) {
            is RefreshOutcome.Rotated -> sessionOf(outcome.tokens)
            is RefreshOutcome.Transient -> return CookieFinding.NoVerdict(outcome.repeatable)
            is RefreshOutcome.Rejected ->
                if (status is CookieStatus.Live && status.accessValid) sessionOf(status, renewable = false)
                else return CookieFinding.Nobody.also { marks.remove() }
        }
        val other = found.accountId != null && cookieMark(found.accountId) !in mark
        val named = found.sessionId?.takeUnless { sessionMark(null) in mark }?.let { sessionMark(it) in mark }
        if (named == true && !other) return CookieFinding.Left(marked = true)
        marks.remove()
        return if (named == null && !other) CookieFinding.Left(marked = false) else null
    }

    /**
     * The person has signed out, and a refresh of [left]'s session answered since has set its cookies again. A server that knows a
     * session by its newest token only did not end it: the sign-out is made once more. The mark comes first, for a page
     * closed meanwhile. Under [checkLock].
     */
    private suspend fun signOutAgain(left: Live) {
        val account = left.accountId
        var asked = 0L
        var marked = false
        // Not beside a sign-in: it takes the mark away, and this one would stay after it.
        val due = adoptLock.withLock {
            val out = lock.withLock {
                asked = epoch
                current == null && signInElsewhere != epoch && (mutableState.value as? SessionState.Unauthenticated)?.cause in SIGN_OUTS
            }
            // Somebody signed in in another tab: what the cookies say goes, and is asked by [heedTabs].
            (out && !signInTold()).also { if (it) marked = account != null && marks.add(cookieMarks(left)) }
        }
        if (due) endLeft(account, asked, marked)
    }

    /**
     * A refresh of [left], signed out of or replaced by another tab's sign-in, was answered under [live] and set its cookies again: they
     * are ended on the server, and nobody is signed in, for [live]'s own are gone. Never on as [left]. Under [checkLock].
     */
    private suspend fun endReturned(live: Live, left: Live) {
        val status = askStatus()
        // They are not [left]'s any more.
        if (status is CookieStatus.Live && status.accountId != null && !sameAccount(status.accountId, left.accountId)) {
            recheckLive(live, status)
            return
        }
        val marked = marks.add(cookieMarks(left))
        if (lock.withLock { leaving } || !teardown(SessionEnd.AccountChanged, explicit = false, expected = live)) return
        val asked = lock.withLock { epoch }
        val finding = endLeft(left.accountId, asked, marked)
        // As long as [left]'s cookies may be there, nothing begun under a session goes on with them. A sign-in under way keeps its own word.
        if (finding == CookieFinding.Nobody) adoptLock.withLock { lock.withLock { if (epoch == asked) following = false } }
        // Somebody else's after all: the cookies say whose.
        if (finding == null) attempt(force = true, late = true)
    }

    /** The server's sign-out of the cookies of [account], nobody being signed in here; what is left of them is said. */
    private suspend fun endLeft(account: String?, asked: Long, marked: Boolean): CookieFinding? {
        val finding = if (marked) {
            finishSignOut(asked, account)
        } else {
            endCookies(SignOutMark(emptyList()), account, { account == null || sameAccount(it, account) }) { lock.withLock { epoch == asked && current == null } && !signInTold() }
        }
        if (finding == null || finding == CookieFinding.Nobody) return finding
        lock.withLock {
            val now = mutableState.value as? SessionState.Unauthenticated ?: return finding
            if (epoch != asked || now.erasure != Erasure.Done) return finding
            mutableState.value = SessionState.Unauthenticated(now.cause, if (marks.read()?.isEmpty == false) Erasure.Pending else Erasure.Failed)
        }
        return finding
    }

    private suspend fun askRevoke(ended: TokenPair?, accountId: String?): RevokeOutcome = try {
        refresher.revoke(ended, accountId)
    } catch (e: Throwable) {
        // Here and below: a time limit of the refresher's own is no answer; the end of the caller is the caller's.
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        val failure = vaultFailure(e)
        deps.logger.info(TAG) { "sign-out not repeated: ${failure::class.simpleName}" }
        RevokeOutcome.NoAnswer()
    }

    /**
     * Rule 19: the sign-out of [pair]'s session is owed to the server, and stored where it outlives the process. Before the vault is
     * cleared: a process that ends in between leaves the one or the other. [first]: see [OwedSignOuts.enter]. Null: the account is
     * signed in again.
     */
    private suspend fun owe(pair: TokenPair, accountId: String?, generation: Long, first: Boolean): OwedSignOut? {
        val debt = lock.withLock {
            // Refreshed on the way out, and answered when the account is signed in again.
            if (current != null && sameAccount(current?.accountId, accountId)) return null
            owed.enter(pair, accountId, generation, first)
        }
        owed.keep(debt)
        return debt
    }

    /** [owe] of the session that is still current here; not told before its sign-out is done. Under [lock]. */
    private suspend fun oweAhead(pair: TokenPair, accountId: String?, generation: Long, first: Boolean) =
        owed.keep(owed.enter(pair, accountId, generation, first))

    /** What an earlier process owes, and what was given up for now. Not before it is known who is signed in: it may be of that session. */
    private suspend fun takeUpOwed() {
        if (owed.lasting && !cookies && mutableState.value != SessionState.Initializing && !unread()) owed.takeUp()
    }

    private fun unread() = (mutableState.value as? SessionState.Unauthenticated)?.erasure == Erasure.Unknown

    override suspend fun settleOwedSignOuts(atMost: Duration): Boolean {
        // A cookie sign-out that is owed is made before anybody is signed in (rule 18).
        if (cookies) return true
        val begun = TimeSource.Monotonic.markNow()
        withTimeoutOrNull(atMost) { awaitReady() } ?: return false
        if (unread()) return false
        return owed.settle((atMost - begun.elapsedNow()).coerceAtLeast(Duration.ZERO))
    }

    /**
     * Asks once whether the cookies carry a session and settles the state. A definite "nobody" settles signed out
     * without an [SessionEvent.Ended]: there was no session to lose. [force] asks whatever [CookieProbe] says.
     */
    private suspend fun attempt(force: Boolean, late: Boolean = false) {
        val asked = lock.withLock { epoch }
        noteReturns(journal.news(keep = true))
        journal.catchUp()
        val left = finishSignOut(asked)
        if (left == CookieFinding.Nobody && readLegacy() != null) clearLegacy()
        val legacy = if (left == null) readLegacy() else null
        val hinted = config.cookieProbe != CookieProbe.Never && deps.hint.present()
        val refreshFirst = hinted || config.cookieProbe == CookieProbe.Always
        val insist = force || legacy != null
        var finding = left ?: when {
            refreshFirst -> refreshThenStatus()
            insist || config.cookieProbe == CookieProbe.HintThenStatus -> statusThenRefresh(insist)
            else -> CookieFinding.Nobody
        }
        if (legacy != null && finding !is CookieFinding.NoVerdict) {
            // Deleted before it is sent: a page closed meanwhile must not send a rotated token again.
            clearLegacy()
            // A pair in the body is not refused for the page: it may still open the session.
            if ((finding == CookieFinding.Nobody || finding is CookieFinding.Refused) && lock.withLock { epoch } == asked) {
                finding = when (val outcome = askRefresh { refresher.refresh(legacy) }) {
                    is RefreshOutcome.Rotated -> sessionOf(outcome.tokens)
                    is RefreshOutcome.Rejected -> finding
                    is RefreshOutcome.Transient -> CookieFinding.NoVerdict(outcome.repeatable)
                }
            }
        }
        (finding as? CookieFinding.Session)?.let { found -> lock.withLock { gone.firstOrNull { it.signedOut && it.isSessionOf(found) } } }?.let { back ->
            // Set again by a late answer after another tab's sign-in. A sign-in here meanwhile is looked after by [overtaken].
            val marked = adoptLock.withLock { if (lock.withLock { epoch } == asked) marks.add(cookieMarks(back.live)) else null }
            if (marked != null) finding = endLeft(back.live.accountId, asked, marked) ?: CookieFinding.NoVerdict(repeatable = true)
        }
        refusals = if ((finding as? CookieFinding.NoVerdict)?.repeatable == false) refusals + 1 else 0
        val found = adoptLock.withLock { withContext(NonCancellable) {
            val announced = announceOther(finding, asked)
            lock.withLock {
                if (epoch != asked || current != null || ending) return@withLock null
                if (finding !is CookieFinding.Session) following = false
                when (finding) {
                    is CookieFinding.Session -> name(finding.live(++generation)).also { renewedAt = deps.clock.now() }
                    CookieFinding.Nobody -> {
                        if (!mutableState.value.settled) mutableState.value = SessionState.Unauthenticated(null)
                        null
                    }
                    is CookieFinding.Left -> {
                        if (!mutableState.value.settled) {
                            mutableState.value = SessionState.Unauthenticated(null, if (finding.marked) Erasure.Pending else Erasure.Failed)
                        }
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
        // Signed out of in another tab while the server was asked.
        deps.scope.launch { heedTabs() }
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
        val live = lock.withLock { current }
        if (live == null) {
            if (late is CookieFinding.Session) followAnswer(late.live(generation = 0), late.accountId)
            return
        }
        if (late is CookieFinding.Session && late.accountId != null && !live.differsFrom(late.accountId)) return
        followCookies(live)
    }

    /**
     * The cookies may be of somebody else than [live]: the server says whose they are. No answer is asked about again, as at a
     * start, while [live] is the current session. Under [checkLock].
     */
    private suspend fun followCookies(live: Live) {
        val first = askStatus()
        if (first !is CookieStatus.Unknown) {
            recheckLive(live, first)
            return
        }
        deps.scope.launch {
            var refused = if (first.repeatable) 0 else 1
            var step = 0
            while (refused < MAX_REFUSALS) {
                pauseOrWake(step++)
                checkLock.withLock {
                    if (lock.withLock { current } !== live) return@launch
                    val status = askStatus()
                    if (status !is CookieStatus.Unknown) {
                        recheckLive(live, status)
                        return@launch
                    }
                    refused = if (status.repeatable) 0 else refused + 1
                }
            }
        }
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
        sessionId = jwtSessionId(pair.accessToken),
    )

    private fun sessionOf(status: CookieStatus.Live, renewable: Boolean) =
        CookieFinding.Session(status.kind, status.accountId, status.accessExpiresAt, issuedAt = null, renewable = renewable, sessionId = null)

    private suspend fun askRefresh(call: suspend () -> RefreshOutcome): RefreshOutcome {
        val outcome = try {
            checkNotNull(gate.pass(call = call))
        } catch (e: Throwable) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            RefreshOutcome.Transient(vaultFailure(e)::class.simpleName)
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
        } catch (e: Throwable) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            CookieStatus.Unknown(vaultFailure(e)::class.simpleName)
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
        val returns = heardFromNow(listOfNotNull(deps.lifecycle?.returns, online).ifEmpty { return })
        var last: Instant? = null
        deps.scope.launch {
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
        if (!cookies) {
            readMarkAgain()
            return state.value
        }
        // The question is the session's, not a call of the account a deferred write is being sent as.
        gate.needing { if (currentCoroutineContext()[CallAccount] == null) askNow() else deps.scope.async { askNow() }.await() }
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
    private suspend fun recheckLive(live: Live, usable: Boolean = false): Boolean = recheckLive(live, askStatus(), usable)

    private suspend fun recheckLive(live: Live, status: CookieStatus?, usable: Boolean = false): Boolean {
        return when (status) {
            is CookieStatus.Live -> if (!live.differsFrom(status.accountId)) {
                !usable || status.accessValid || refresh(null) is RefreshVerdict.Refreshed
            } else {
                // Whoever the refresh finds, the cookies are not this account's: the session does not go on under them.
                when (val found = identify(status)) {
                    is CookieFinding.Session -> switchAccount(live, found.named(status.accountId))
                    is CookieFinding.NoVerdict -> switchAccount(live, sessionOf(status, renewable = true))
                    is CookieFinding.Refused, CookieFinding.Nobody, is CookieFinding.Left -> if (!lock.withLock { leaving }) teardown(SessionEnd.AccountChanged, explicit = false, expected = live, nobodyNext = true)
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
        if (accountId != null) this else CookieFinding.Session(kind, other, accessExpiry, issuedAt, renewable, sessionId)

    private fun Live.differsFrom(other: String?): Boolean = accountId != null && other != null && !sameAccount(accountId, other)

    /** Rule 13. False when [found] is the same account, or [session] is no longer the current one. */
    private suspend fun switchAccount(session: Live, found: CookieFinding.Session): Boolean = adoptLock.withLock {
        val from = session.accountId ?: return false
        val to = found.accountId ?: return false
        if (from == to || lock.withLock { leaving }) return false
        lock.withLock { gone.firstOrNull { it.keepsOut(found) } }?.let {
            if (lock.withLock { it.roundsUnder(session) } <= MAX_ROUNDS) {
                followAnswer(it.live, to)
            } else {
                // The status call and the refresh keep naming different people: [session] does not go on under such cookies.
                deps.logger.warn(TAG) { "the status and the refresh name different accounts; the session is ended" }
                marks.add(cookieMarks(it.live))
                teardown(SessionEnd.AccountChanged, explicit = false, expected = session)
            }
            return false
        }
        if (!teardown(SessionEnd.AccountChanged, explicit = false, expected = session)) return false
        // Its last refresh may still be answered.
        lock.withLock { remember(session, signedOut = false) }
        val next = withContext(NonCancellable) {
            announce(to)
            journal.catchUp()
            lock.withLock { name(found.live(++generation)) }
        }
        if (!next.renewable) watchAccessExpiry(next)
        marks.remove()
        mutableEvents.tryEmit(SessionEvent.AccountSwitched(from, to))
        return true
    }

    private fun Gone.keepsOut(found: CookieFinding.Session): Boolean = signedOut && sameAccount(live.accountId, found.accountId) &&
        // A session of another id is a sign-in made since; one of the same id is not, unless that account signed in again.
        if (live.sessionId == null || found.sessionId == null) !mayReturn else isSessionOf(found)

    private fun Gone.isSessionOf(found: CookieFinding.Session): Boolean =
        !returned && live.sessionId != null && live.sessionId == found.sessionId && sameAccount(live.accountId, found.accountId)

    /** Under [lock]. */
    private fun remember(left: Live, signedOut: Boolean) {
        if (!cookies || left.accountId == null) return
        gone.removeAll { sameAccount(it.live.accountId, left.accountId) }
        gone += Gone(left, signedOut)
    }

    /** Makes [next] the session and says so. Under [lock]. */
    private suspend fun name(next: Live): Live {
        current = next
        if (!cookies) owed.forget(next.accountId)
        epoch++
        rotationInterrupted = false
        // Its unsent work is its own again.
        kept.entries.removeAll { sameAccount(it.value, next.accountId) }
        named = next
        gone.removeAll { sameAccount(it.live.accountId, next.accountId) }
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
            is VaultRead.Present -> {
                legacyToken = read.session.tokens.refreshToken
                when {
                    legacyDone -> null
                    // Dealt with in an earlier run, which could not delete it.
                    read.session.tokens.refreshToken in (legacyMarks.read() ?: return null) -> null.also { clearLegacy() }
                    else -> read.session.tokens
                }
            }
            is VaultRead.Unreadable -> null.also { clearLegacy() }
            VaultRead.Empty -> null
        }
    }

    /** Set once the legacy pair was dealt with, so a store that fails to delete it never has it sent again. */
    private var legacyDone = false
    private var legacyToken: String? = null

    private suspend fun clearLegacy() {
        legacyDone = true
        try {
            deps.legacyVault?.clear() ?: return
            legacyMarks.remove()
        } catch (e: Throwable) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            vaultFailure(e)
            deps.logger.warn(TAG, e) { "legacy vault clear failed" }
            legacyToken?.let { legacyMarks.add(listOf(it)) }
        }
    }

    override suspend fun awaitReady(): SessionState = state.first { it !is SessionState.Initializing }

    override suspend fun adopt(tokens: TokenPair, kind: SessionKind) {
        // A start that is still reading what was stored ends first: this sign-in is made over the session it finds.
        gate.holding(restoreLock) {
            if (!restored) {
                restored = true
                watch()
            }
        }
        // Once begun it is carried through: the screen that asked for it may close with the account it was opened for.
        gate.holding(adoptLock) { withContext(NonCancellable) { signIn(tokens, kind) } }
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
            journal.catchUp()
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
        if (cookies) marks.remove()
        journal.tell(signedOut = null, signedIn = account)
        if (owed.lasting) deps.scope.launch { takeUpOwed() }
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
        val ended = teardown(SessionEnd.StorageLost, explicit = false, expected = null, member = member)
        var left = if (ended) Erasure.Done else erase()
        lock.withLock { teardownJob }?.join()
        lock.withLock {
            if (ended) left = (mutableState.value as? SessionState.Unauthenticated)?.erasure ?: left
            if (current == null && !ending) {
                following = false
                mutableState.value = SessionState.Unauthenticated(SessionEnd.StorageLost, left)
            }
        }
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
        val verdict = gate.needing { job.await() }
        if (verdict != RefreshVerdict.SessionEnded) return verdict
        // The same account signed in over it meanwhile: its requests go on with what that brought.
        val next = lock.withLock { current }?.takeIf { it !== live && it.since == live.since } ?: return verdict
        return RefreshVerdict.Refreshed(next.credential.stamp)
    }

    /**
     * A refresh of [left] was answered when that session had ended, and set the cookies of [answered] (null: of nobody it
     * names). After a sign-in the server says whose they are now; after a sign-out that is made once more, whoever is signed in by then.
     */
    private fun followAnswer(left: Live, answered: String?) {
        deps.scope.launch {
            lock.withLock { teardownJob }?.join()
            checkLock.withLock {
                val live = adoptLock.withLock { lock.withLock { current } }
                when {
                    live == null -> signOutAgain(left)
                    live.differsFrom(left.accountId) && lock.withLock { gone.any { it.live.generation == left.generation } } -> endReturned(live, left)
                    answered == null || live.differsFrom(answered) -> followCookies(live)
                }
            }
        }
    }

    private suspend fun rotate(session: Live, accessRefused: Boolean): RefreshVerdict {
        try {
            val pair = session.tokens
            if (pair != null) {
                val marked = StoredSession(pair, session.kind, rotationStartedAt = deps.clock.now())
                lock.withLock { if (current === session && !session.leftBehind) persist(marked) }
            }
            var asked = deps.clock.now()
            val unreached = UnreachedReport()
            // Held back for a sign-in that took the session's place: there is nothing left to renew.
            val first = withContext(unreached) { exchange(pair, { lock.withLock { current === session } }) { asked = deps.clock.now() } }
                ?: return RefreshVerdict.SessionEnded
            val second = if (first is RefreshOutcome.Transient && first.answer == null && first.repeatable && mayAskAgain(session, asked)) {
                deps.logger.info(TAG) { "refresh without an answer (${first.detail}), asked once more" }
                exchange(pair, { stillAsks(session, asked) })
            } else {
                null
            }
            if (second == null) unreached.tell()
            val outcome = second ?: first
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
                            if (!switchAccount(session, found)) followAnswer(session, found.accountId)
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
                            next.tokens?.let {
                                if (!session.leftBehind) persist(StoredSession(it, next.kind))
                                // Without a mark the debt stands for it already, also where the vault kept the pair: the server may
                                // know the session by this one only.
                                if (owed.owes(session.generation)) oweAhead(it, session.accountId, session.generation, first = false)
                            }
                            current = next
                            rotationInterrupted = false
                            if (pair == null) {
                                renewedAt = deps.clock.now()
                                if (farewellDone == session.generation && !leaving) renewedLeaving = session.generation
                            }
                            // The session learnt whose it is.
                            if (session.accountId == null && next.accountId != null) mutableState.value = stateFor(next)
                            true
                        }
                    }
                    // The session this rotation belonged to ended meanwhile: its waiters never get another one's token.
                    if (!applied) {
                        if (pair != null && lock.withLock { signedOutOf == session.generation }) {
                            withContext(NonCancellable) {
                                owe(outcome.tokens, session.accountId, session.generation, first = false)
                                owed.release(session.generation)
                            }
                        }
                        if (pair == null) followAnswer(next, next.accountId)
                        return RefreshVerdict.SessionEnded
                    }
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
                    if (pair != null) lock.withLock { if (current === session && !session.leftBehind) persist(StoredSession(pair, session.kind)) }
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

    /** One refresh. The cookies' waits for a sign-in under way: null when it no longer [stands] by then. [begun]: it goes out now. */
    private suspend fun exchange(pair: TokenPair?, stands: suspend () -> Boolean, begun: () -> Unit = {}): RefreshOutcome? {
        suspend fun ask(): RefreshOutcome = try {
            begun()
            if (pair != null) refresher.refresh(pair) else refresher.refreshCookies()
        } catch (e: Throwable) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            RefreshOutcome.Transient(vaultFailure(e)::class.simpleName)
        }
        return if (pair != null) ask() else gate.pass(stands) { ask() }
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
        return stillAsks(session, asked)
    }

    private suspend fun stillAsks(session: Live, asked: Instant): Boolean =
        lock.withLock { current === session && !ending && !leaving } && timeToAskAgain(asked) != null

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
        signOut(lock.withLock { current?.generation }, revokeLater = false)
    }

    override suspend fun logout(generation: Long): Unit = logout(generation, revokeLater = false)

    override suspend fun logout(generation: Long?, revokeLater: Boolean) {
        awaitReady()
        signOut(generation, revokeLater)
    }

    /** Signs out of [session] and of no other one that began meanwhile; null: nobody was signed in. */
    private suspend fun signOut(session: Long?, revokeLater: Boolean) {
        if (session != null && lock.withLock { session in kept }) giveUp(session)
        if (lock.withLock { current?.let { it.generation != session } == true }) return
        farewell()
        if (teardown(SessionEnd.Logout, explicit = true, expected = null, session = session, revokeLater = revokeLater)) return
        if (!cookies) {
            signOutUnread()
            return
        }
        lock.withLock {
            if (current != null || ending) return
            // A question about the cookies asked before the sign-out must not bring the session back.
            epoch++
            val left = when {
                !revokeLater -> Erasure.Done.also { marks.remove() }
                // Also when the sign-out that is being made once more ([signOutAgain]) stops for this one.
                marks.read()?.isEmpty == false -> Erasure.Pending
                // Said already: the person tapped twice.
                mutableState.value != SessionState.Undetermined -> (mutableState.value as? SessionState.Unauthenticated)?.erasure ?: Erasure.Done
                // Whose the cookies are was never known: there is nobody to mark.
                else -> Erasure.Failed
            }
            mutableState.value = SessionState.Unauthenticated(SessionEnd.Logout, left)
        }
        // Whose session it was is not known here.
        journal.tell(signedOut = null)
    }

    override suspend fun <T> signingIn(block: suspend () -> T): T {
        if (!cookies) return block()
        var begun = false
        try {
            val result = gate.signIn {
                begun = true
                block()
            }
            // Nobody signed in, and the sign-out owed before it was not made meanwhile.
            if (lock.withLock { current } == null && marks.read()?.isEmpty == false) deps.scope.launch { askNow() }
            return result
        } catch (e: CancellationException) {
            // Its request may have been answered, and have set the cookies of an account nobody here was told of.
            if (begun) deps.scope.launch { askNow() }
            throw e
        }
    }

    override suspend fun <T> signingOut(generation: Long, block: suspend () -> T): T {
        awaitReady()
        lock.withLock { departing += generation }
        var returned = false
        try {
            withContext(NonCancellable) { mark(generation) }
            if (cookies) settleRefresh()
            // Ended by itself while the person was asked. Before the requests: the account may be back while they run.
            settleEnded(generation)
            return block().also { returned = true }
        } finally {
            // Cut off is not called off: the person has decided, and the mark stays.
            val cutOff = !returned && !currentCoroutineContext().isActive
            withContext(NonCancellable) {
                if (cutOff && lock.withLock { current?.generation == generation }) {
                    // Where the app goes on, so does the sign-out; where it ends as well, the next start finds the mark.
                    deps.scope.launch {
                        logout(generation, revokeLater = true)
                        endSigningOut(generation)
                    }
                } else {
                    endSigningOut(generation)
                }
            }
        }
    }

    private suspend fun endSigningOut(generation: Long) = withContext(NonCancellable) {
        settleEnded(generation)
        lock.withLock { departing -= generation }
        unmark(generation)
        // Never of a session that goes on.
        if (lock.withLock { current?.generation != generation }) owed.release(generation)
    }

    /**
     * Rule 18, the first step of a sign-out: whatever happens from here on, the next start does not sign in with this credential.
     * When the store does not take the mark, the pair leaves the vault now and is owed (rule 19); the sign-out goes on with the
     * one in memory.
     */
    private suspend fun mark(session: Long) = lock.withLock {
        val live = current?.takeIf { it.generation == session && markedSession != session } ?: return@withLock
        val credentials = if (cookies) cookieMarks(live) else vaulted
        if (credentials.isEmpty()) return@withLock
        if (marks.add(credentials)) {
            markedSession = session
        } else if (marks.exist && !cookies) {
            live.tokens?.let { oweAhead(it, live.accountId, session, first = true) }
            // Still under way: what the vault says later is seen to there ([clearedLate]).
            if (clearVault() != false) markedSession = session
        }
    }

    /** The sign-out of [session] did not end it: it goes on, also after a restart. */
    private suspend fun unmark(session: Long) = lock.withLock {
        val live = current?.takeIf { it.generation == session && session !in departing } ?: return@withLock
        val pair = live.tokens.takeIf { live.leftBehind }
        markedSession = 0
        // Always: an earlier person's deletion may have landed since the vault was last written ([clearedLate] leaves a marked session out).
        if (pair != null) persist(StoredSession(pair, live.kind))
        marks.remove()
        owed.drop(session)
    }

    /** Whether this session is being signed out of, and its next pairs are not stored: the mark names the one that is, or none is. */
    private val Live.leftBehind: Boolean get() = generation == markedSession

    /** How a mark names the cookies of [accountId]; ids are compared without regard to letter case. */
    private fun cookieMark(accountId: String): String = "cookies:${accountId.lowercase()}"

    /** How a mark names one session of an account, or that its id was not known; it is in no mark alone. */
    private fun sessionMark(sessionId: String?): String = "session:${sessionId.orEmpty()}"

    private fun cookieMarks(live: Live): List<String> =
        live.accountId?.let { listOf(cookieMark(it), sessionMark(live.sessionId)) }.orEmpty()

    private fun markFailed(e: Throwable) = deps.logger.warn(TAG, e) { "the sign-out mark store failed" }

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

    override fun keepsUnsent(cause: SessionEnd): Boolean = !discarding && when (cause) {
        SessionEnd.OtherTab -> false
        else -> unasked && !endedGuest || keeps(cause)
    }

    private fun keeps(cause: SessionEnd): Boolean = when (cause) {
        SessionEnd.AccountChanged -> true
        SessionEnd.Expired -> !cookies && !endedGuest
        // Rule 17: the vault refused the pair of the same account. Elsewhere this end is the app's own word (sessionLost).
        SessionEnd.StorageLost -> inBrowser && !cookies && !endedGuest
        else -> false
    }

    override suspend fun farewell() {
        awaitReady()
        var leavingSession = 0L
        val run = lock.withLock {
            if (current == null || ending || leaving || farewellDone == generation) {
                false
            } else {
                leaving = true
                farewellDone = generation
                leavingSession = generation
                true
            }
        }
        if (!run) return
        try {
            withContext(NonCancellable) {
                mark(leavingSession)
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
                // The server's sign-out comes next, and is to name the newest pair.
                settleRefresh()
            }
        } finally {
            withContext(NonCancellable) { lock.withLock { leaving = false } }
        }
    }

    /** Waits, once and for a bounded time, for the refresh on the wire: the server may know the session by its newest token only. */
    private suspend fun settleRefresh() {
        val running = lock.withLock { inflight?.takeIf { it !== waitedOut } } ?: return
        gate.needing { withTimeoutOrNull(REFRESH_PATIENCE) { running.join() } } ?: lock.withLock { waitedOut = running }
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
        revokeLater: Boolean = false,
        keepVault: Boolean = false,
        unasked: Boolean = false,
        nobodyNext: Boolean = false,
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
                    if (explicit || discarding) signedOutOf = live.generation
                    // What [mark] owed ahead: the server heard of this sign-out, or ended the session itself. Here, so that a pair that
                    // is still to be answered is not dropped with it.
                    if (!revokeLater && !(discarding && cause == SessionEnd.AccountChanged)) owed.drop(live.generation)
                    if (cause in SIGN_OUTS || discarding && cause != SessionEnd.AccountChanged) remember(live, signedOut = true)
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
                var left = Erasure.Done
                // Another account's sign-in came into the sign-out of this one: nobody will say any more whether the server heard of it.
                if (revokeLater || discarding && cause == SessionEnd.AccountChanged) {
                    ended.tokens?.let { owe(it, ended.accountId, ended.generation, first = true) }
                }
                if (keepVault) {
                    // What is in it now is the other tab's to delete, or its session.
                    left = if (cause == SessionEnd.OtherTab) leftByOtherTab(ended) else Erasure.Done
                } else if (stored == null || !persist(stored, signIn = true)) {
                    left = if (cookies) leaveCookies(ended, explicit, revokeLater) else erase(successor = stored?.tokens?.refreshToken?.takeUnless { inBrowser })
                    next?.refused = inBrowser && stored != null
                }
                if (end == SessionEnd.Logout) journal.tell(ended.accountId)
                runHooks("logout", hooks.value) { it.onSessionEnd(end) }
                if (ended.accountId != null && keepsUnsent(end)) lock.withLock { kept[ended.generation] = ended.accountId }
                val settled = if (next?.refused == true) SessionEnd.StorageLost else end
                if (next == null || next.refused) {
                    mutableState.value = SessionState.Unauthenticated(settled, left)
                    mutableEvents.tryEmit(SessionEvent.Ended(settled))
                }
            }
        } finally {
            withContext(NonCancellable) {
                if (revokeLater) owed.release(ended.generation)
                lock.withLock {
                    ending = false
                    if (nobodyNext || next?.refused == true) following = false
                    if (teardownJob === finished) teardownJob = null
                }
                finished.complete()
            }
        }
        // The last refresh was answered beside the server's sign-out: its cookies may be the ones that are left.
        if (cookies && end == SessionEnd.Logout && lock.withLock { renewedLeaving == ended.generation }) followAnswer(ended, ended.accountId)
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

        /** A bearer session's account left. Whoever comes brings a token, and opens with that. */
        private val departures = flow {
            var last: String? = null
            mutableState.collect { state ->
                val now = when (state) {
                    is SessionState.Authenticated -> state.accountId
                    is SessionState.Anonymous -> state.accountId
                    else -> null
                }
                val left = last != null && !sameAccount(last, now)
                last = now
                if (left) emit(Unit)
            }
        }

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
            get() = if (!cookies) departures else mutableState.map { caller()?.accountId }.distinctUntilChanged().drop(1).map { }

        override suspend fun settleIdentity() {
            val seen = returnsSeen.value
            gate.needing { returnsAnswered.first { it >= seen } }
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
            val same = gate.needing { open.await() }
            return when {
                lock.withLock { current }?.since != refused.session -> IdentityVerdict.Changed
                same -> IdentityVerdict.Same
                else -> IdentityVerdict.Unknown
            }
        }
    }

    /** A read that timed out is not [VaultRead.Unreadable]: that would delete a session the vault still has. */
    private suspend fun readVault(): VaultRead = peekVault().also { read ->
        vaultKnown = read !is VaultRead.Unreadable
        vaulted = listOfNotNull((read as? VaultRead.Present)?.session?.tokens?.refreshToken)
    }

    private suspend fun peekVault(): VaultRead = try {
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
    private suspend fun persist(session: StoredSession, signIn: Boolean = false): Boolean {
        val token = session.tokens.refreshToken
        if (signIn) marks.forget(token)
        if (!write(session, signIn)) {
            vaulted = (vaulted.take(1) + vaulted.drop(1).takeLast(REFUSED_KEPT) + token).distinct()
            return false
        }
        vaulted = listOf(token)
        vaultKnown = true
        // Only now: until the write what the mark names was still there.
        marks.remove()
        return true
    }

    private suspend fun write(session: StoredSession, signIn: Boolean): Boolean = try {
        vaultWrites++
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

    /**
     * Whether the vault deleted the pair; null when it has not answered within [VAULT_PATIENCE]. Callers hold [lock] or cannot be
     * cancelled, so a vault that hangs is not waited for: it goes on by itself, also when the scope has ended, and [clearedLate] follows.
     */
    private suspend fun clearVault(): Boolean? {
        val writes = vaultWrites
        val answer = CompletableDeferred<Throwable?>()
        deps.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                try {
                    deps.vault.clear()
                    answer.complete(null)
                } catch (e: CancellationException) {
                    // A time limit of the vault's own: a failure for whoever waits.
                    answer.complete(e)
                    throw e
                } catch (e: Throwable) {
                    answer.complete(e)
                }
            }
        }
        // Both from inside: a timeout that fires after the answer must not turn a failure into a deletion.
        var answered = false
        var told: Throwable? = null
        withTimeoutOrNull(VAULT_PATIENCE) {
            told = answer.await()
            answered = true
        }
        val failure = told
        if (!answered) {
            deps.logger.warn(TAG) { "the vault does not answer; the deletion goes on without the sign-out" }
            deps.scope.launch { if (answer.await() == null) clearedLate(writes) }
            return null
        }
        if (failure != null) {
            deps.logger.warn(TAG, vaultFailure(failure)) { "vault clear failed" }
            return false
        }
        vaulted = emptyList()
        vaultKnown = true
        return true
    }

    /**
     * The vault has deleted what it held after [clearVault] stopped waiting. The pair of a session that goes on, a later sign-in's or
     * that of a sign-out called off, may have gone with it, and is stored again. A sign-in under way is over first.
     */
    private suspend fun clearedLate(writes: Int) = adoptLock.withLock {
        lock.withLock {
            val live = current?.takeUnless { it.leftBehind }
            val pair = live?.tokens
            if (live != null && pair != null) {
                persist(StoredSession(pair, live.kind))
            } else if (writes == vaultWrites) {
                vaulted = emptyList()
                vaultKnown = true
            }
        }
    }

    /**
     * Clears the vault, or marks what stays in it (rule 18). Not [successor], the pair of a sign-in that goes on in memory: its
     * refused write may have landed, and it is a session.
     */
    private suspend fun erase(successor: String? = null): Erasure {
        if (clearVault() == true) {
            marks.remove()
            return Erasure.Done
        }
        val stuck = vaulted.filter { it != successor }
        val marked = stuck.isEmpty() || marks.add(stuck)
        return when {
            !marked || !vaultKnown -> Erasure.Failed
            stuck.isEmpty() -> Erasure.Done
            else -> Erasure.Pending
        }
    }

    private suspend fun leftByOtherTab(ended: Live): Erasure {
        val names = if (cookies) listOfNotNull(ended.accountId?.let(::cookieMark)) else vaulted
        val mark = marks.read() ?: return Erasure.Done
        return if (names.any { it in mark }) Erasure.Pending else Erasure.Done
    }

    /** What is left of the browser's cookies when [ended] ends: only a sign-out the server did not hear of leaves them. */
    private suspend fun leaveCookies(ended: Live, explicit: Boolean, revokeLater: Boolean): Erasure {
        clearVault()
        if (!explicit) return Erasure.Done
        if (!revokeLater) {
            marks.remove()
            return Erasure.Done
        }
        val names = cookieMarks(ended)
        val marked = names.isNotEmpty() && marks.add(names)
        return if (marked) Erasure.Pending else Erasure.Failed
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

/**
 * A session that has ended here. [signedOut]: by a sign-out, so it is kept out of the cookies too, not only its own late answer.
 * [mayReturn]: its account may have signed in elsewhere since; then only the same `sid` says that it is the old session.
 * [returned]: it is known to have: a late answer of the old session is then the same person's.
 */
private class Gone(val live: Live, val signedOut: Boolean, var mayReturn: Boolean = false, var returned: Boolean = false) {
    private var under = 0L
    private var rounds = 0

    /** How often this session was found in the cookies of [other], this time included. */
    fun roundsUnder(other: Live): Int {
        rounds = if (under == other.generation) rounds + 1 else 1
        under = other.generation
        return rounds
    }
}

/** The ends that are a person's sign-out. */
private val SIGN_OUTS = listOf(SessionEnd.Logout, SessionEnd.OtherTab)

/** How long after the server's answer the other tabs may learn of a sign-out: its hooks run in between. */
private val WORD_OF_ANOTHER_TAB = 30.seconds

/** How long a sign-out waits for a refresh on the wire. */
private val REFRESH_PATIENCE = 5.seconds

/** How long a deletion from the vault is waited for. */
private val VAULT_PATIENCE = 3.seconds

/** How long a sign-in waits for the word whose the cookies are. */
private val IDENTITY_PATIENCE = 3.seconds

/** Less than the 10 s for which the backend answers a refresh token it has just rotated; after that it ends the session. */
private val REPEAT_WITHIN = 8.seconds

/** Rule 11: how many answers in a row that asking again cannot change end the retries. */
private const val MAX_REFUSALS = 5

/** How often one session asks again whose the cookies are when they were found to be of somebody who had signed out. */
private const val MAX_ROUNDS = 3

/** The pauses between questions without a verdict (rule 11); the last one repeats. */
private val RETRY_BACKOFF = listOf(2.seconds, 5.seconds, 15.seconds, 30.seconds, 60.seconds)

/** Pairs a failing vault refused that are remembered beside the last it took. */
private const val REFUSED_KEPT = 6

/** [configured], clamped to [PROACTIVE_WINDOW_SHARE] of the token's `exp − iat` when it carries `iat`. */
internal fun effectiveProactiveWindow(configured: Duration, issuedAt: Instant?, expiry: Instant): Duration {
    val issued = issuedAt ?: return configured
    val lifetime = expiry - issued
    if (lifetime <= Duration.ZERO) return configured
    return minOf(configured, lifetime * PROACTIVE_WINDOW_SHARE)
}

