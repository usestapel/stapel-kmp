package stapel.push

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.runtime.AppPhase
import stapel.runtime.NetworkStatus
import stapel.runtime.info
import stapel.runtime.warn
import stapel.session.Erasure
import stapel.session.SessionState
import stapel.wire.CallAccount
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** How long anything waits for a token deletion while it holds the lock: a hung SDK call holds up neither a sign-out nor the next person. */
private val DELETE_BUDGET = 2.seconds

/** The same for a deletion that is owed while nobody is signed in: no person waits for it. */
private val OWED_BUDGET = 5.seconds

/** A deletion without an answer for so long is asked for anew. */
private val DELETION_LOST = 1.minutes

/** How long the registration of the next person waits for the server to hear of the sign-outs before it. */
private val SETTLE_BUDGET = 3.seconds

/** How long the session end waits for a cancelled report to give the lock back. */
private val LOCK_WAIT = 500.milliseconds

/** [DefaultPushController.endedGeneration] when the session that ended had no generation to name. */
private const val ANY_GENERATION = Long.MIN_VALUE

/** How many offers after sign-in the OS's silence may end per account in a process. */
private const val MAX_SILENT_OFFERS = 3

/** How long a time zone or locale the registry refused is left out of reports (unless the app version changes). */
private val REFUSED_FIELD_MEMORY = 7.days

/** What made the controller send a device report. Only [Foreground] honours the freshness window. */
internal enum class Trigger { Start, SignIn, Foreground, Permission, Rotation, Context, Enable, Resume, Retry }

internal class DefaultPushController(
    private val deps: PushDependencies,
    private val options: PushOptions,
) : PushController {
    private val provider = deps.provider
    private val availability: ProviderAvailability =
        provider?.availability ?: ProviderAvailability.Unsupported("no push provider installed")
    private val ready get() = availability == ProviderAvailability.Ready

    private val mutableState = MutableStateFlow(
        PushState(
            availability = availability,
            permission = if (ready) PushPermission.NotDetermined else PushPermission.Unsupported,
            registration = Registration.Off,
            enabled = false,
            permissionKnown = !ready,
        ),
    )
    override val state: StateFlow<PushState> = mutableState.asStateFlow()

    private val mutableEvents = MutableSharedFlow<PushEvent>(extraBufferCapacity = 64)
    override val events: Flow<PushEvent> = mutableEvents.asSharedFlow()

    /**
     * Serializes every registry/provider operation of the lifecycle and guards every mutable field below:
     * each is read and written only while it is held. Never held across the rationale or a backoff wait.
     */
    private val ops = Mutex()
    private var record = PushRecord()

    /** The stored record as this process last read or wrote it: the base of [mergeRecord]. */
    private var base = PushRecord()

    /** The store was read at least once: until then [record] knows no opt-out, so nothing is asked or reported on it. */
    private var read = false
    private val loaded = MutableStateFlow(false)

    /** The provider token was deleted for the session end in progress and none was minted since. */
    private var deletedForEnd = false

    /**
     * No report may start: a farewell or a session end ran here, or the record shows the session ended or
     * changed in another process ([DrainCause]). Lifted only when the session state shows the session over or
     * a session of another generation, by [resume], or (a stop for the session ending elsewhere only) when the
     * record's session evidence names this process's account again.
     */
    private var drain: Drain? = null
    private val drained: Boolean get() = drain != null

    /** The account this process wrote into [PushRecord.sessionAccount] for its session; null while it has none. */
    private var joined: String? = null

    /** The session ended or changed in another process: this one is stale and acts on nothing shared. */
    private val endedElsewhere: Boolean get() = drain?.cause == DrainCause.EndedElsewhere

    /** The last report the registry acknowledged in this process: its key and when. Never persisted. */
    private var acknowledged: Pair<String, Instant>? = null

    /** The last report the registry settled (refused for good): not sent again in this process while unchanged. */
    private var settled: String? = null

    private var retryJob: Job? = null
    private var retryAttempt = 0

    /** Reports in a row the registry answered with a 409, each of which had the token deleted. From the second on only the backoff goes on. */
    private var conflicts = 0

    /** The next try of a token deletion that is owed ([PushRecord.tokenDeletionOwed]). */
    private var owedJob: Job? = null
    private var owedAttempt = 0

    /** The debt was noted by the farewell of the session that is live: called off, that sign-out owes nothing ([resume]). */
    private var owedByFarewell = false

    /** The deletions the provider has not answered: they go on when nobody waits for them any longer. */
    private val deletions = MutableStateFlow<List<Deletion>>(emptyList())

    /** The generation before whose first report the owed sign-outs were told. */
    private var settledFor: Long? = null

    /**
     * The two handles a session end touches without [ops] (both thread-safe): the generation whose session ended
     * (no report runs for it, even one already holding the lock) and the report running now, which the session
     * end cancels. Without them the logout hook could wait out its budget behind a report whose own request is
     * ending the session.
     */
    private val endedGeneration = MutableStateFlow<Long?>(null)
    private val inFlight = MutableStateFlow<Job?>(null)

    /** [AskPolicy.AfterSignIn] is offering right now: a second session emission does not offer again. */
    private var offering = false

    /** Guarded by [ops]: offers after sign-in the OS's silence ended, per account. */
    private val silentOffers = mutableMapOf<String, Int>()

    /** Guards the order of what the OS said ([settle]); held for no call. */
    private val readings = Mutex()
    private var asked = 0L
    private var applied = 0L
    private var heard = Reading(0, null)

    private val opener = MutableStateFlow<PushLinkOpener?>(null)
    private val opens = Channel<PushEvent.Opened>(Channel.UNLIMITED)

    fun start() {
        deps.sessions.registerFarewellHook { farewell() }
        deps.sessions.registerLogoutHook { onSessionEnd() }
        deps.scope.launch {
            ops.withLock {
                // Unreadable now (iOS before the first unlock): push stays off until a later read, which every decision makes.
                syncLocked()
                publishEnabled()
            }
            loaded.value = true
            launch { deps.store.changes.collect { ops.withLock { syncLocked() } } }
            val p = provider
            if (p == null || !ready) {
                log("unavailable ${availability.marker()}")
                return@launch
            }
            p.setForegroundPresentation(options.foreground)
            p.ensureChannels(options.routing.channels)
            // Beside the rest: a silent OS holds up neither a tap nor the session.
            launch { refreshPermission() }
            launch { p.permissionAnswers.collect { onPermissionAnswer(it) } }
            launch { p.events.collect { onEvent(it) } }
            launch { p.tokens.collect { onRotated(it) } }
            launch { routeOpens() }
            launch {
                var first = true
                deps.sessions.state.collect { session ->
                    onSession(session, if (first) Trigger.Start else Trigger.SignIn)
                    if (session !is SessionState.Initializing && session !is SessionState.Undetermined) first = false
                }
            }
            deps.lifecycle?.let { lifecycle ->
                launch { lifecycle.phase.drop(1).collect { if (it == AppPhase.Foreground) onForeground() } }
            }
            deps.connectivity?.let { net -> launch { net.status.drop(1).filterIsInstance<NetworkStatus.Online>().collect { onOccasion() } } }
            deps.timeZone?.let { zone -> launch { zone.timeZoneId.drop(1).collect { trigger(Trigger.Context) } } }
            deps.locale?.let { locale -> launch { locale.locale.drop(1).collect { trigger(Trigger.Context) } } }
        }
    }

    // --- person's choice -----------------------------------------------------------------------

    override suspend fun enable(): PushState {
        loaded.first { it }
        val p = provider
        if (p == null || !ready) {
            log("unavailable ${availability.marker()}")
            return state.value
        }
        var acknowledgedBefore: Pair<String, Instant>? = null
        val refused = ops.withLock {
            acknowledgedBefore = acknowledged
            syncLocked()
            if (endedElsewhere) return@withLock "the session ended in another process"
            if (!read) {
                // Whose opt-outs it holds is not known: nothing changes, and the person can try again.
                setRegistration(Registration.Failed)
                return@withLock "the push store cannot be read"
            }
            val account = currentAccount()
            record = record.copy(
                enabled = true,
                optedOut = if (account != null) record.optedOut - account else record.optedOut,
                installationOptedOut = false,
            )
            save()
            rememberTurnedOffLocked(false)
            publishEnabled()
            null
        }
        if (refused != null) {
            log("enable ignored: $refused")
            return state.value
        }
        val before = settle(read(p))
        // Rationale and OS prompt outside the lock: a person may take minutes.
        val asked = before?.let { ask(p, it, provisional = false) }
        return ops.withLock {
            val permission = asked?.let { settle(it) }
            if (permission == null || asked.permission == null) {
                // Another reader may have been answered while this waited for the lock.
                val known = state.value.permission.takeIf { state.value.permissionKnown }
                if (known != null) {
                    reportLocked(Trigger.Enable, known)
                } else if (currentAccount() != null) {
                    permissionUnknownLocked(currentAccount(), Trigger.Enable)
                }
                // Silent to this call: nobody was asked, and the caller must not read a "not now". A silence that
                // came to someone else while the sheet was open does not take the person's answer back.
                return@withLock state.value.let { it.copy(permission = asked?.permission ?: it.permission, permissionKnown = asked?.permission != null) }
            }
            if (before == PushPermission.NotDetermined && permission == PushPermission.Denied) rememberTurnedOffLocked(true)
            // Granted through the rationale: the new token is reported now, not at the next foreground. Unless the
            // page's return from the prompt has just reported the same.
            val reported = acknowledged != null && acknowledged !== acknowledgedBefore
            reportLocked(if (reported) Trigger.Foreground else Trigger.Enable)
            state.value
        }
    }

    override suspend fun disable(): PushState {
        loaded.first { it }
        ops.withLock {
            syncLocked()
            if (endedElsewhere) {
                // The cookies may be another account's now: no request, no token or record change.
                log("disable ignored: the session ended in another process")
                return@withLock
            }
            if (!read) {
                // The choice could not be kept, and the next start would register again: the switch stays as it is.
                log("disable ignored: the push store cannot be read")
                setRegistration(Registration.Failed)
                return@withLock
            }
            cancelRetryLocked()
            val account = currentAccount()
            if (account == null) {
                // Signed out: nothing is registered for anyone; the installation's choice is off.
                record = record.copy(enabled = false)
                rememberTurnedOffLocked(true)
                save()
                publishEnabled()
                setRegistration(Registration.Off)
                return@withLock
            }
            val registry = deps.registry
            if (ready && registry != null) {
                if (!withContext(CallAccount(account)) { unregisterLocked() }) {
                    // The server may still send: the switch stays on, so the person can try again.
                    setRegistration(Registration.Failed)
                    return@withLock
                }
                deleteTokenLocked()
            }
            forgetReportsLocked()
            rememberTurnedOffLocked(true)
            record = record.copy(optedOut = record.optedOut + account, registeredFingerprint = null, registeredAccount = null)
            save()
            publishEnabled()
            setRegistration(Registration.Off)
        }
        return state.value
    }

    override suspend fun resume(): PushState {
        loaded.first { it }
        ops.withLock {
            if (!drained) return@withLock
            drain = null
            log("resumed")
            if (owedByFarewell && record.tokenDeletionOwed) {
                record = record.copy(tokenDeletionOwed = false)
                save()
            }
            owedByFarewell = false
            reportLocked(Trigger.Resume)
        }
        return state.value
    }

    override suspend fun currentPermission(): PushPermission {
        val p = provider
        if (p == null || !ready) return state.value.permission
        settle(read(p))
        return state.value.permission
    }

    /**
     * [current] NotDetermined → rationale → OS prompt; anything else is answered as it is. The reading is null
     * when the OS did not answer on the way: nobody said "not now". Where the OS was not asked, the reading is
     * [notAsked]: a sheet stays open for as long as the person likes, and the permission may change meanwhile.
     */
    private suspend fun ask(p: PushProvider, current: PushPermission, provisional: Boolean): Reading {
        if (current != PushPermission.NotDetermined) return notAsked(current)
        if (provisional) return asked(p, provisional = true)
        val proceed = deps.rationale?.let { rationale ->
            try {
                if (rationale is LayerRationale) {
                    rationale.proceed() ?: return Reading(nextReading(), null)
                } else {
                    rationale.explain()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deps.logger.warn(PUSH_LOG_TAG, e) { "push rationale failed" }
                false
            }
        } ?: true
        return if (proceed) asked(p, provisional = false) else notAsked(current)
    }

    /** The answer to a request is numbered when it comes: it is newer than every query sent before. */
    private suspend fun asked(p: PushProvider, provisional: Boolean): Reading {
        val permission = p.requestKnownPermission(provisional)
        return Reading(nextReading(), permission)
    }

    // --- triggers --------------------------------------------------------------------------------

    private suspend fun onSession(session: SessionState, trigger: Trigger) {
        when (session) {
            is SessionState.Authenticated -> {
                ops.withLock {
                    // A drain belongs to the session that was signing out; a new one is not leaving.
                    if (drain?.let { it.generation != session.generation } == true) drain = null
                    if (!drained) joinLocked(session.accountId)
                }
                offerAfterSignIn(session.accountId)
                trigger(trigger)
            }
            is SessionState.Anonymous, is SessionState.Unauthenticated, SessionState.Initializing, SessionState.Undetermined ->
                ops.withLock {
                    // The session that was leaving is gone: a drain does not outlive it.
                    drain = null
                    joined = null
                    endedGeneration.value = null
                    publishEnabled()
                    if (state.value.registration != Registration.Blocked) setRegistration(Registration.Off)
                    // A process that ended before the deletion was confirmed. An end in this one has set its own next try.
                    if (trigger == Trigger.Start) payOwedLocked()
                }
        }
    }

    /**
     * [AskPolicy.AfterSignIn]: once per account (persisted before anything is shown), never while
     * another offer runs, never to an account that turned push off. iOS asks for provisional
     * authorization (no prompt); elsewhere the rationale comes first, and without one nothing is asked.
     * [answered] is the OS's answer when the caller has just had it. An offer the OS's silence ended is not
     * spent, and comes back at most [MAX_SILENT_OFFERS] times in a process. True when one was made.
     */
    private suspend fun offerAfterSignIn(account: String?, answered: PushPermission? = null): Boolean {
        if (options.ask != AskPolicy.AfterSignIn || account == null) return false
        val p = provider ?: return false
        val provisional = p.platform == DevicePlatform.Ios
        val go = ops.withLock {
            syncLocked()
            val due = read && !offering && (silentOffers[account] ?: 0) < MAX_SILENT_OFFERS &&
                !record.installationOptedOut && account !in record.offered &&
                account !in record.optedOut && !wanted(account)
            if (due) {
                offering = true
                record = record.copy(offered = record.offered + account)
                save()
            }
            due
        }
        if (!go) return false
        try {
            val current = answered ?: settle(read(p))
            if (current == null) {
                ops.withLock { keepOfferLocked(account) }
                return false
            }
            if (!provisional && deps.rationale == null && current == PushPermission.NotDetermined) {
                log("after sign-in: no rationale bound, not asking")
                return false
            }
            val asked = !provisional && current == PushPermission.NotDetermined
            val reading = ask(p, current, provisional)
            return ops.withLock {
                val permission = settle(reading)
                if (reading.permission == null && (permission ?: PushPermission.NotDetermined) == PushPermission.NotDetermined) {
                    // Counted: a system that is late every time would be asked for ever.
                    silentOffers[account] = (silentOffers[account] ?: 0) + 1
                    keepOfferLocked(account)
                    return@withLock false
                }
                if (permission?.allowsDelivery == true) {
                    record = record.copy(enabled = true)
                    save()
                    if (asked) rememberTurnedOffLocked(false)
                    publishEnabled()
                } else if (asked) {
                    rememberTurnedOffLocked(true)
                }
                true
            }
        } finally {
            withContext(NonCancellable) { ops.withLock { offering = false } }
        }
    }

    /** The OS did not answer, so the person was not asked: the account keeps its one offer. */
    private suspend fun keepOfferLocked(account: String) {
        log("after sign-in: permission unknown, the offer is kept")
        record = record.copy(offered = record.offered - account)
        save()
    }

    /**
     * Explicit sign-out, bearer still valid: wait for a report in flight, note that the token's deletion is owed (the app may be
     * closed while the server is asked), unregister by installation id, delete the token, and stay drained until the session ends (or [resume]): a trigger queued behind the
     * farewell never registers the row again.
     */
    private suspend fun farewell() {
        if (!ready) return
        val generation = currentGeneration()
        try {
            ops.withLock {
                val stale = endedElsewhere
                drainLocked(generation, DrainCause.Farewell)
                // Stale (the session ended or changed in another process): the row and the token are not ours.
                if (!stale) {
                    val before = record.tokenDeletionOwed
                    oweLocked(joined)
                    owedByFarewell = !before && record.tokenDeletionOwed
                    currentAccount()?.let { account -> withContext(CallAccount(account)) { unregisterLocked() } }
                    deletedForEnd = deleteTokenLocked()
                    if (deletedForEnd) save()
                } else {
                    deletedForEnd = true
                }
            }
        } catch (e: CancellationException) {
            // The farewell budget ran out while a report held the lock: drain right after it all the same.
            deps.scope.launch { ops.withLock { if (currentGeneration() == generation) drainLocked(generation, DrainCause.Farewell) } }
            throw e
        }
    }

    private fun drainLocked(generation: Long?, cause: DrainCause) {
        drain = Drain(generation, cause)
        forgetReportsLocked()
    }

    /**
     * Writes the session evidence for [account]'s session in this process ([PushRecord.sessionAccount]): another
     * process that joined as another account, or whose account signed out here, stops on reading it.
     */
    private suspend fun joinLocked(account: String?) {
        syncLocked()
        // Unread, the evidence there would later look like another process's: joined by the first report after a read.
        if (endedElsewhere || !read) return
        joined = account
        if (account == null || record.sessionAccount == account) return
        val seen = base.sessionAccount
        var moved = false
        record = record.copy(sessionAccount = account)
        // The evidence check and the write are one step: what another process wrote since this one read the
        // evidence (its sign-out, another account's sign-in) is not overwritten, and this process stops on it.
        save { merged, theirs ->
            moved = theirs.sessionAccount != seen && theirs.sessionAccount != account
            if (moved) merged.copy(sessionAccount = theirs.sessionAccount) else merged
        }
        if (moved) {
            log("session ended in another process")
            drainLocked(currentGeneration(), DrainCause.EndedElsewhere)
            if (state.value.registration != Registration.Blocked) setRegistration(Registration.Off)
            publishEnabled()
        }
    }

    /**
     * Every session end, after the tokens are gone: the next account must get a fresh token. The session
     * state still says signed in until every logout hook returned, so the controller stays drained until it
     * sees the state move on.
     */
    private suspend fun onSessionEnd() {
        if (!ready) return
        val generation = currentGeneration()
        endedGeneration.value = generation ?: ANY_GENERATION
        // A report in flight yields: its request is cancelled and the lock comes free.
        inFlight.value?.cancel()
        // Noted where the lock is taken: a timeout or a cancelled hook loses the result of withTimeoutOrNull, not the lock.
        var locked = false
        try {
            withTimeoutOrNull(LOCK_WAIT) {
                ops.lock()
                locked = true
            }
            if (locked) {
                endLocked(generation)
                return
            }
        } finally {
            if (locked) ops.unlock()
        }
        // The lock holder cannot yield: a report whose own request ended the session runs this hook inside that
        // request (stapel-session tears down inline). Delete the token now; the bookkeeping follows the report.
        log("session end behind a report")
        withTimeoutOrNull(DELETE_BUDGET) {
            val account = currentAccount()
            newDebt()
            try {
                // [record] is the lock holder's; it takes this in when it reads or writes the store.
                deps.store.update { if (it.usesPush && !it.isOfAnother(account)) it.copy(tokenDeletionOwed = true) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deps.logger.warn(PUSH_LOG_TAG, e) { "push store write failed" }
            }
            provider?.let { askDeletion(it).answer.await() }
        }
        deps.scope.launch {
            ops.withLock {
                val now = currentGeneration()
                if (now == null || now == generation) endLocked(generation)
            }
        }
    }

    private suspend fun endLocked(generation: Long?) {
        val stale = endedElsewhere
        val account = joined
        drainLocked(generation, DrainCause.SessionEnd)
        joined = null
        owedByFarewell = false
        // A stale process's token is the next session's: it stays.
        if (!deletedForEnd && !stale) {
            oweLocked(account)
            deleteTokenLocked(debt = true)
        }
        deletedForEnd = false
        val owed = record.tokenDeletionOwed
        record = record.copy(registeredFingerprint = null, registeredAccount = null, sessionAccount = null)
        // What another process wrote for another account (its sign-in, its registration) stays.
        save { merged, theirs ->
            var out = merged
            if (theirs.sessionAccount != null && theirs.sessionAccount != account) out = out.copy(sessionAccount = theirs.sessionAccount)
            if (theirs.registeredAccount != null && theirs.registeredAccount != account) {
                out = out.copy(registeredFingerprint = theirs.registeredFingerprint, registeredAccount = theirs.registeredAccount)
            }
            // Said outright: a tab that was still registered may have taken it back since [oweLocked].
            if (stale || theirs.isOfAnother(account)) out.copy(tokenDeletionOwed = theirs.tokenDeletionOwed) else out.copy(tokenDeletionOwed = owed)
        }
        if (record.tokenDeletionOwed && !stale) {
            owedAttempt = 0
            scheduleOwedLocked()
        }
        if (state.value.registration != Registration.Blocked) setRegistration(Registration.Off)
    }

    // --- a token deletion that is owed ---------------------------------------------------------------

    private val PushRecord.usesPush: Boolean
        get() = enabled || registeredAccount != null || registeredFingerprint != null || tokenDeletionOwed

    /** Whether another process's sign-in or registration is in it: the token is that account's now. */
    private fun PushRecord.isOfAnother(account: String?): Boolean =
        sessionAccount != null && sessionAccount != account || registeredAccount != null && registeredAccount != account

    /**
     * Stored before the provider is asked at a session end: without a network, or when the process ends, the next start knows that the
     * token is still live. [deleteTokenLocked] takes it back.
     */
    private suspend fun oweLocked(account: String?) {
        if (!record.usesPush) return
        newDebt()
        record = record.copy(tokenDeletionOwed = true)
        save { merged, theirs ->
            merged.copy(tokenDeletionOwed = theirs.tokenDeletionOwed || !(account != null && theirs.sessionAccount != null && theirs.sessionAccount != account))
        }
    }

    /**
     * With nobody signed in, a registration that is still in the record is a former person's: the app was closed before its sign-out
     * noted anything. Not in a tab while the record names a session: that may be another tab's. Not while a stored sign-in cannot be
     * read either: nobody is known to have signed out.
     */
    private suspend fun oweLeftoverLocked() {
        if (record.tokenDeletionOwed || record.registeredAccount == null) return
        when (val session = deps.sessions.state.value) {
            is SessionState.Anonymous -> Unit
            is SessionState.Unauthenticated -> if (session.erasure == Erasure.Unknown) return
            else -> return
        }
        if (provider?.platform == DevicePlatform.Web && record.sessionAccount != null) return
        log("a registration was left by a sign-out")
        record = record.copy(tokenDeletionOwed = true)
        save()
    }

    /** The network or the app is back. */
    private suspend fun onOccasion() = ops.withLock {
        owedAttempt = 0
        payOwedLocked()
    }

    /** Asks for the owed deletion again. With somebody signed in their report does it first ([payBeforeReportLocked]). */
    private suspend fun payOwedLocked() {
        if (read && !record.tokenDeletionOwed && record.registeredAccount == null) return
        syncLocked()
        if (!read || endedElsewhere) return
        oweLeftoverLocked()
        if (!record.tokenDeletionOwed) return
        when (deps.sessions.state.value) {
            is SessionState.Authenticated -> reportLocked(Trigger.Context)
            is SessionState.Anonymous, is SessionState.Unauthenticated -> payWithNobodyLocked()
            SessionState.Initializing, SessionState.Undetermined -> Unit
        }
    }

    private suspend fun payWithNobodyLocked() {
        // Another tab has somebody signed in: its report pays, and may be minting that person's token right now.
        if (provider?.platform == DevicePlatform.Web && record.sessionAccount != null && record.sessionAccount != record.registeredAccount) return
        if (deleteTokenLocked(OWED_BUDGET, debt = true)) owedPaidLocked() else scheduleOwedLocked()
    }

    /**
     * Before anything is reported for [session]'s account, also when it turned push off: a former person's token is deleted, or this
     * one would be shown that person's pushes. A registration of another account is a former person's whose sign-out noted nothing (the
     * app was closed first). A token registered for this account is this account's: the sign-out did not go on.
     */
    private suspend fun payBeforeReportLocked(session: SessionState.Authenticated) {
        if (!record.tokenDeletionOwed) {
            if (record.registeredAccount == null || record.registeredAccount == session.accountId) return
            record = record.copy(tokenDeletionOwed = true)
            save()
        }
        if (record.registeredAccount != null && record.registeredAccount == session.accountId) {
            record = record.copy(tokenDeletionOwed = false)
            save()
            return
        }
        settleSignOutsLocked(session)
        if (stopped(session)) return
        when {
            deleteTokenLocked(debt = true) -> owedPaidLocked()
            // Otherwise the report goes on with the token there is, and its own retries come here again; one that has no token to
            // report sees to that itself ([payLaterLocked]).
            !wanted(session.accountId) -> scheduleOwedLocked()
        }
    }

    private suspend fun owedPaidLocked() {
        log("owed token deletion done")
        owedAttempt = 0
        owedJob?.cancel()
        owedJob = null
        record = record.copy(registeredFingerprint = null, registeredAccount = null)
        save()
    }

    /** The present person has push on and the OS does not allow it: no registration takes the former person's token over. */
    private fun payLaterLocked() {
        if (record.tokenDeletionOwed && owedJob == null) scheduleOwedLocked()
    }

    private fun scheduleOwedLocked() {
        val wait = options.retryBackoff.getOrNull(owedAttempt) ?: return
        owedAttempt++
        owedJob?.cancel()
        owedJob = deps.scope.launch {
            delay(wait)
            ops.withLock {
                owedJob = null
                payOwedLocked()
            }
        }
    }

    /**
     * The server hears of the sign-outs it missed before the next person's device is registered, or it would refuse the token as the
     * former account's (409). Once for a session, and the registration goes on whatever was answered. No sign-in waits for it.
     */
    private suspend fun settleSignOutsLocked(session: SessionState.Authenticated) {
        if (settledFor == session.generation) return
        settledFor = session.generation
        try {
            deps.sessions.settleOwedSignOuts(SETTLE_BUDGET)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deps.logger.warn(PUSH_LOG_TAG, e) { "owed sign-outs not told" }
        }
    }

    /** True when [session] is over for this controller: drained by a farewell, or ended. */
    private fun stopped(session: SessionState.Authenticated): Boolean {
        val ended = endedGeneration.value
        return drained || ended == ANY_GENERATION || ended == session.generation
    }

    private suspend fun onRotated(token: PushToken) {
        ops.withLock {
            syncLocked()
            if (token.fingerprint == record.registeredFingerprint) return@withLock
            reportRotationLocked()
        }
    }

    /**
     * There is, or may be, another token. At once, unless it only follows from the deletions that conflicts led to: a registry that
     * refuses every token would otherwise have each one deleted for ever.
     */
    private suspend fun reportRotationLocked() {
        if (conflicts > 1) {
            if (retryJob == null) scheduleRetryLocked()
            return
        }
        cancelRetryLocked()
        reportLocked(Trigger.Rotation)
    }

    private suspend fun onForeground() {
        val p = provider ?: return
        if (currentAccount() == null) onOccasion()
        // Read outside the lock: a silent OS does not hold up the person's own act.
        val reading = read(p)
        val answered = ops.withLock {
            val before = state.value
            val permission = settle(reading)
            cancelRetryLocked()
            if (permission == null) {
                if (currentAccount() != null) permissionUnknownLocked(currentAccount(), Trigger.Foreground)
                return@withLock null
            }
            // Back from the system settings with another answer: a permission change, never deduplicated.
            reportLocked(if (permission != before.permission) Trigger.Permission else Trigger.Foreground, permission)
            // The offer that waited for this answer, or that a silence inside its request ended.
            permission.takeIf { !before.permissionKnown || currentAccount() in silentOffers }
        }
        if (answered != null) offerNow(answered)
    }

    /** The OS answered a query the controller had given up on. In-time answers are the asker's own to use. */
    private suspend fun onPermissionAnswer(permission: PushPermission) {
        // Kept for a question that ends in silence after this and has not been applied yet.
        readings.withLock { heard = Reading(++asked, permission) }
        val late = ops.withLock {
            if (state.value.permissionKnown) return@withLock false
            settle(Reading(nextReading(), permission))
            cancelRetryLocked()
            // The answer itself, not another query: a system that is always late would be asked for ever.
            reportLocked(Trigger.Permission, permission)
            true
        }
        if (late) offerNow(permission)
    }

    /** The offer after sign-in that waited for the OS to say where the permission stands. */
    private fun offerNow(answered: PushPermission) {
        val account = currentAccount() ?: return
        deps.scope.launch {
            // Only an offer that was made reports, and with what it ended in: once per account, no new question.
            if (!offerAfterSignIn(account, answered)) return@launch
            ops.withLock { if (state.value.permissionKnown) reportLocked(Trigger.Permission, state.value.permission) }
        }
    }

    private suspend fun refreshPermission() {
        settle(read(provider ?: return))
    }

    private suspend fun trigger(trigger: Trigger) {
        ops.withLock {
            cancelRetryLocked()
            reportLocked(trigger)
        }
    }

    /**
     * An opt-out saved before the choice was kept per account belongs to the account that record names as
     * registered, when it names one. Otherwise nobody can tell whose it was: it stays on the installation
     * (nothing reported, nothing offered, for every account) until [enable].
     */
    private suspend fun migrateInstallationOptOutLocked() {
        val account = record.registeredAccount
        if (!record.installationOptedOut || account == null) return
        record = record.copy(optedOut = record.optedOut + account, offered = record.offered + account, installationOptedOut = false)
        save()
        log("opt-out handed to the account it was registered for")
    }

    // --- the device report (callers hold [ops]) ------------------------------------------------------

    /** True when push is wanted for [account]: turned on here and not turned off by that account. */
    private fun wanted(account: String?): Boolean =
        record.enabled && !record.installationOptedOut && (account == null || account !in record.optedOut)

    /**
     * Sends the device report when everything allows it; schedules a retry when it was not acknowledged. The
     * report runs as a child job a session end may cancel ([onSessionEnd]); a cancelled report just stops.
     * [answered] is the OS's answer the caller has just read; without it the report asks.
     */
    private suspend fun reportLocked(trigger: Trigger, answered: PushPermission? = null) {
        if (trigger != Trigger.Retry && trigger != Trigger.Rotation) conflicts = 0
        coroutineScope {
            val job = launch { reportNowLocked(trigger, answered) }
            inFlight.value = job
            job.join()
            inFlight.compareAndSet(job, null)
        }
    }

    /** The report is the signed-in account's: every request of it is sent as that account's or not at all. */
    private suspend fun reportNowLocked(trigger: Trigger, answered: PushPermission?) {
        val p = provider ?: return
        if (!ready) return
        val session = deps.sessions.state.value as? SessionState.Authenticated ?: return
        try {
            withContext(CallAccount(session.accountId)) { reportForLocked(p, session, trigger, answered) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The installation id is unreadable now, as the store may be: nothing of this may reach the app scope.
            deps.logger.warn(PUSH_LOG_TAG, e) { "push report failed" }
            notAcknowledged(trigger, "report")
        }
    }

    private suspend fun reportForLocked(p: PushProvider, session: SessionState.Authenticated, trigger: Trigger, answered: PushPermission?) {
        // Every report decides on the stored record: another process (a browser tab) may have changed it.
        syncLocked()
        if (!read) return log("no report: the push store cannot be read")
        if (joined == null && session.accountId != null && !stopped(session)) joinLocked(session.accountId)
        if (stopped(session)) return
        val account = session.accountId
        publishEnabled()
        payBeforeReportLocked(session)
        if (stopped(session)) return
        val registry = deps.registry ?: return
        val platform = p.platform ?: return
        if (record.installationOptedOut || (account != null && account in record.optedOut)) return
        val permission = answered ?: settle(read(p))
        if (permission == null) return permissionUnknownLocked(account, trigger)
        settleSignOutsLocked(session)
        if (stopped(session)) return
        when {
            permission.allowsDelivery && wanted(account) -> reportTokenLocked(p, registry, platform, session, permission, trigger)
            permission == PushPermission.Denied -> {
                payLaterLocked()
                reportDeniedLocked(registry, platform, session, trigger)
            }
            else -> {
                payLaterLocked()
                setRegistration(if (wanted(account)) Registration.Blocked else Registration.Off)
            }
        }
    }

    /**
     * The OS did not say what it allows: nothing is reported, least of all a refusal. A wanted report walks the
     * bounded backoff; a return to the foreground leaves a registration that stands as it is.
     */
    private fun permissionUnknownLocked(account: String?, trigger: Trigger) {
        if (!wanted(account)) return
        if (trigger == Trigger.Foreground && state.value.registration == Registration.Registered) return
        notAcknowledged(trigger, "permission unknown")
    }

    private suspend fun reportTokenLocked(
        p: PushProvider,
        registry: PushDeviceRegistry,
        platform: DevicePlatform,
        session: SessionState.Authenticated,
        permission: PushPermission,
        trigger: Trigger,
    ) {
        val account = session.accountId
        // A previous account's registration that was never cleared (process died mid-sign-out):
        // its token is not this account's to reuse.
        if (record.registeredAccount != null && record.registeredAccount != account) {
            // Its deletion was asked for a moment ago ([payBeforeReportLocked]), in vain, and stays owed.
            record = record.copy(registeredFingerprint = null, registeredAccount = null)
        }
        var token = when (val t = tokenLocked(p)) {
            is StapelResult.Ok -> t.value
            is StapelResult.Err -> return notAcknowledged(trigger, "token ${t.error.code.value}")
        }
        val deviceId = deps.identity.deviceId()
        var device = deviceOf(token, platform, deviceId, permission)
        if (skipped(trigger, keyOf(session, device))) return
        if (state.value.registration != Registration.Registered) setRegistration(Registration.Registering)
        // The registry's view of a token it holds is read when a session comes up, not on every report.
        if ((trigger == Trigger.Start || trigger == Trigger.SignIn) && token.fingerprint == record.registeredFingerprint) {
            val status = registry.status(token)
            if (stopped(session)) return
            if (status is StapelResult.Ok && status.value == DeviceStatus.Inactive) {
                log("token inactive; minting a new one")
                token = freshTokenLocked(p) ?: return notAcknowledged(trigger, "token after inactive")
                device = device.copy(token = token)
            }
        }
        var (sent, result) = sendLocked(registry, device)
        if (stopped(session)) return
        if (result is StapelResult.Err && result.error is RegistryError.HeldByAnotherAccount) {
            // One new token and one retry; a second 409 is a refusal, never a loop.
            conflicts++
            token = freshTokenLocked(p) ?: return notAcknowledged(trigger, "token after conflict")
            val second = sendLocked(registry, sent.copy(token = token))
            sent = second.first
            result = second.second
            if (stopped(session)) return
        }
        val key = keyOf(session, sent)
        when (result) {
            is StapelResult.Ok -> {
                acknowledgedNow(key)
                // The registry takes the token from whoever had it on this installation: nothing is owed any more.
                record = record.copy(registeredFingerprint = token.fingerprint, registeredAccount = account, tokenDeletionOwed = false)
                var owner: String? = account
                save { merged, theirs ->
                    owner = theirs.sessionAccount
                    // The session ended or changed in another process while the request ran: the registration
                    // is not written over that.
                    if (joined != null && theirs.sessionAccount != joined) {
                        merged.copy(
                            registeredFingerprint = theirs.registeredFingerprint, registeredAccount = theirs.registeredAccount,
                            tokenDeletionOwed = theirs.tokenDeletionOwed,
                        )
                    } else {
                        merged
                    }
                }
                if (joined != null && owner != joined) {
                    log("session ended elsewhere meanwhile")
                    forgetReportsLocked()
                    // Signed out there: the row registered after that sign-out goes, and the token with it. Another
                    // account signed in: the row and the token are that account's now.
                    if (owner == null) {
                        unregisterLocked()
                        deleteTokenLocked()
                    }
                    drainLocked(currentGeneration(), DrainCause.EndedElsewhere)
                    setRegistration(Registration.Off)
                    return
                }
                if (record.installationOptedOut || (account != null && account in record.optedOut)) {
                    // Turned off in another process while this request ran: take the registration back.
                    log("turned off elsewhere meanwhile")
                    unregisterLocked()
                    deleteTokenLocked()
                    forgetReportsLocked()
                    record = record.copy(registeredFingerprint = null, registeredAccount = null)
                    save()
                    publishEnabled()
                    setRegistration(Registration.Off)
                    return
                }
                setRegistration(Registration.Registered)
            }
            is StapelResult.Err -> when (val error = result.error) {
                is RegistryError.NotAllowed -> {
                    settleLocked(key, "not allowed")
                    setRegistration(Registration.Off)
                }
                // The registry refuses this token as it is, or has no device registry: sending it again changes nothing.
                is RegistryError.Rejected -> {
                    settleLocked(key, "rejected ${error.code.value}")
                    setRegistration(Registration.Failed)
                }
                else -> refusedLocked(trigger, error, "register")
            }
        }
    }

    /** No token can be shown here: the installation reports itself denied, so the server stops sending to it. */
    private suspend fun reportDeniedLocked(
        registry: PushDeviceRegistry,
        platform: DevicePlatform,
        session: SessionState.Authenticated,
        trigger: Trigger,
    ) {
        val device = deviceOf(null, platform, deps.identity.deviceId(), PushPermission.Denied)
        val blocked = if (wanted(session.accountId)) Registration.Blocked else Registration.Off
        if (skipped(trigger, keyOf(session, device))) return setRegistration(blocked)
        val (sent, result) = sendLocked(registry, device)
        if (stopped(session)) return
        val key = keyOf(session, sent)
        when (result) {
            is StapelResult.Ok -> {
                acknowledgedNow(key)
                setRegistration(blocked)
            }
            is StapelResult.Err -> when (val error = result.error) {
                is RegistryError.NotAllowed -> {
                    settleLocked(key, "not allowed")
                    setRegistration(Registration.Off)
                }
                is RegistryError.Rejected -> {
                    // A registry without the device report refuses a report without a token: settled. The
                    // row it still holds would keep being sent to, so it goes.
                    settleLocked(key, "rejected ${error.code.value}")
                    if (record.registeredFingerprint != null || record.registeredAccount != null) {
                        unregisterLocked()
                        record = record.copy(registeredFingerprint = null, registeredAccount = null)
                        save()
                    }
                    setRegistration(blocked)
                }
                else -> refusedLocked(trigger, error, "report")
            }
        }
    }

    /**
     * Sends [device]; a field the registry refuses as malformed is remembered, dropped and the report sent
     * again at once (each field at most once). Returns what was last sent and the registry's answer.
     */
    private suspend fun sendLocked(registry: PushDeviceRegistry, device: PushDevice): Pair<PushDevice, StapelResult<Unit, RegistryError>> {
        var report = device
        while (true) {
            val result = registry.register(report)
            val refused = (result as? StapelResult.Err)?.error as? RegistryError.InvalidField ?: return report to result
            val value = when (refused.field) {
                ReportField.TimeZone -> report.timeZone
                ReportField.Locale -> report.locale
            } ?: return report to result
            val entry = RefusedValue(value, deps.clock.now(), appVersion())
            log("refused ${refused.field.name.lowercase()}")
            report = when (refused.field) {
                ReportField.TimeZone -> {
                    record = record.copy(refusedTimeZone = entry)
                    report.copy(timeZone = null)
                }
                ReportField.Locale -> {
                    record = record.copy(refusedLocale = entry)
                    report.copy(locale = null)
                }
            }
            save()
        }
    }

    /** The refused value of [entry] while it is remembered: younger than seven days and sent by this app version. */
    private fun stillRefused(entry: RefusedValue?): String? {
        entry ?: return null
        val now = deps.clock.now()
        val live = entry.appVersion == appVersion() && entry.at <= now && now - entry.at < REFUSED_FIELD_MEMORY
        return entry.value.takeIf { live }
    }

    private fun deviceOf(token: PushToken?, platform: DevicePlatform, deviceId: String, permission: PushPermission) = PushDevice(
        token = token,
        platform = platform,
        installationId = deviceId,
        permission = permission.takeIf { it != PushPermission.Unsupported },
        timeZone = deps.timeZone?.timeZoneId?.value?.let(::reportableTimeZone)?.takeIf { it != stillRefused(record.refusedTimeZone) },
        locale = deps.locale?.locale?.value?.value?.let(::reportableLocale)?.takeIf { it != stillRefused(record.refusedLocale) },
        appVersion = appVersion(),
    )

    private fun appVersion(): String? = options.appVersion?.trim()?.takeIf { it.isNotEmpty() }?.take(APP_VERSION_MAX)

    /** The acknowledged-report key: account, installation and session, then everything the report says. */
    private fun keyOf(session: SessionState.Authenticated, device: PushDevice): String = listOf(
        session.accountId.orEmpty(),
        device.installationId,
        session.generation.toString(),
        device.token?.fingerprint.orEmpty(),
        device.platform.wire,
        device.permission?.name.orEmpty(),
        device.timeZone.orEmpty(),
        device.locale.orEmpty(),
        device.appVersion.orEmpty(),
    ).joinToString("\u0000")

    /**
     * True when [key] need not be sent: a return to the foreground within the freshness window of its
     * acknowledgement, or a report the registry settled in this process (only a deliberate act sends that again).
     */
    private fun skipped(trigger: Trigger, key: String): Boolean {
        // A drain forgets the settled key, so a resumed report is always sent.
        if (key == settled && trigger != Trigger.Enable) return true
        if (trigger != Trigger.Foreground) return false
        val (last, at) = acknowledged ?: return false
        return last == key && deps.clock.now() - at < options.foregroundRefresh
    }

    private fun acknowledgedNow(key: String) {
        acknowledged = key to deps.clock.now()
        settled = null
        retryAttempt = 0
        conflicts = 0
    }

    /** Refused for good: not retried, and not sent again in this process while the report stays [key]. */
    private fun settleLocked(key: String, what: String) {
        log("settled $what")
        settled = key
        retryAttempt = 0
    }

    /**
     * A refusal that is not settled: a transient one (transport, timeout, rate limit, the server's fault) walks
     * the backoff; any other one is retried once, at the first backoff step, then waits for the next trigger.
     */
    private fun refusedLocked(trigger: Trigger, error: RegistryError, what: String) {
        if (transient(error)) return notAcknowledged(trigger, "$what ${error.code.value}")
        log("failed $what ${error.code.value}")
        setRegistration(Registration.Failed)
        if (trigger == Trigger.Retry) return
        retryAttempt = 0
        scheduleRetryLocked()
    }

    /** Not acknowledged: [Registration.Failed] and the next backoff step, if one is left. */
    private fun notAcknowledged(trigger: Trigger, what: String) {
        log("failed $what")
        setRegistration(Registration.Failed)
        if (trigger != Trigger.Retry) retryAttempt = 0
        scheduleRetryLocked()
    }

    private fun scheduleRetryLocked() {
        val wait = options.retryBackoff.getOrNull(retryAttempt) ?: return
        retryAttempt++
        retryJob?.cancel()
        retryJob = deps.scope.launch {
            delay(wait)
            // A superseded retry is cancelled under the lock; a cancelled lock wait never resumes (prompt cancellation).
            ops.withLock {
                retryJob = null
                reportLocked(Trigger.Retry)
            }
        }
    }

    private fun cancelRetryLocked() {
        retryJob?.cancel()
        retryJob = null
    }

    /** Forgets everything about the reports of the session that is over: acknowledgement, settlement, retry. */
    private fun forgetReportsLocked() {
        cancelRetryLocked()
        acknowledged = null
        settled = null
        retryAttempt = 0
        conflicts = 0
    }

    /** The provider token; anything held from now on is deleted at the session end. */
    private suspend fun tokenLocked(p: PushProvider): StapelResult<PushToken, PushError> {
        deletedForEnd = false
        // A deletion that is still out may take this one with it, also after it was registered.
        for (deletion in deletions.value) if (!deletion.answer.isCompleted) deletion.tokenSince = true
        return p.token()
    }

    private suspend fun freshTokenLocked(p: PushProvider): PushToken? {
        deleteTokenLocked()
        return (tokenLocked(p) as? StapelResult.Ok)?.value
    }

    /**
     * Removes this installation's rows of the caller by installation id: token rows and the tokenless one alike.
     * False when the registry did not confirm it, or the installation id cannot be read.
     */
    private suspend fun unregisterLocked(): Boolean {
        val registry = deps.registry ?: return false
        return try {
            when (val r = registry.unregister(deps.identity.deviceId())) {
                is StapelResult.Ok -> true.also { log("unregistered") }
                is StapelResult.Err -> false.also { log("unregister failed ${r.error.code.value}") }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deps.logger.warn(PUSH_LOG_TAG, e) { "push unregister failed" }
            false
        }
    }

    /**
     * True when the provider confirmed the deletion within [atMost]: none is owed then. The caller stores that. Otherwise the deletion
     * goes on without this wait ([landedLocked]). One that is out already is waited for instead of asking twice, unless a token was
     * handed out since; for a [debt] older than that token it still counts.
     */
    private suspend fun deleteTokenLocked(atMost: Duration = DELETE_BUDGET, debt: Boolean = false): Boolean {
        val p = provider ?: return false
        val now = deps.clock.now()
        val deletion = deletions.value.lastOrNull {
            !it.answer.isCompleted && now - it.askedAt < DELETION_LOST && (!it.tokenSince || debt && it.coversDebt)
        } ?: askDeletion(p)
        val done = withTimeoutOrNull(atMost) { deletion.answer.await() } ?: return false
        taken(deletion)
        if (done) record = record.copy(tokenDeletionOwed = false)
        return done
    }

    /** Asks the provider, in the scope of the controller: whoever waits may stop waiting, the platform does not stop deleting. */
    private fun askDeletion(p: PushProvider): Deletion {
        val deletion = Deletion(deps.clock.now())
        deletions.update { it + deletion }
        deps.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val done = try {
                when (val r = p.deleteToken()) {
                    is StapelResult.Ok -> true
                    is StapelResult.Err -> false.also { log("token delete failed ${r.error.code.value}") }
                }
            } catch (e: Exception) {
                // A time limit of the provider's own is a failure too; the end of the scope is the end.
                if (e is CancellationException) currentCoroutineContext().ensureActive()
                deps.logger.warn(PUSH_LOG_TAG, e) { "push token delete failed" }
                false
            }
            deletion.answer.complete(done)
            ops.withLock { if (taken(deletion) && done) landedLocked(deletion) }
        }.invokeOnCompletion { deletion.answer.complete(false) }
        return deletion
    }

    /** Whether [deletion] was still out for the controller; it is not any more. */
    private fun taken(deletion: Deletion): Boolean {
        val out = deletion in deletions.value
        deletions.update { it - deletion }
        return out
    }

    /** [deletion] is done after everybody stopped waiting: a token handed out meanwhile may be dead, and is replaced once. */
    private suspend fun landedLocked(deletion: Deletion) {
        syncLocked()
        if (deletion.coversDebt && record.tokenDeletionOwed && !endedElsewhere) owedPaidLocked()
        if (deletion.tokenSince) {
            log("a late token deletion landed")
            reportRotationLocked()
        }
    }

    /** What is owed from now on is also the deletion of a token handed out after a deletion that is still out. */
    private fun newDebt() {
        for (deletion in deletions.value) if (deletion.tokenSince) deletion.coversDebt = false
    }

    // --- events and taps -------------------------------------------------------------------------

    private suspend fun onEvent(event: PushEvent) {
        when (event) {
            is PushEvent.Received -> {
                log("received ${event.message.type} fg=${event.foreground}")
                mutableEvents.emit(event)
            }
            is PushEvent.Opened -> {
                mutableEvents.emit(event)
                opens.send(event)
            }
        }
    }

    override fun attach(opener: PushLinkOpener): AutoCloseable {
        this.opener.value = opener
        return AutoCloseable { this.opener.compareAndSet(opener, null) }
    }

    private suspend fun routeOpens() {
        for (event in opens) {
            val target = opener.filterNotNull().first()
            route(event, target)
        }
    }

    private suspend fun route(event: PushEvent.Opened, target: PushLinkOpener) {
        val message = event.message
        val link = options.routing.linkKeys.firstNotNullOfOrNull { key -> message.data[key]?.takeIf { it.isNotBlank() } }
        val outcome = when {
            link != null && target.open(link) -> "opened"
            link != null -> {
                options.routing.fallbackUri?.let { target.open(it) }
                "refused"
            }
            else -> {
                options.routing.fallbackUri?.let { target.open(it) }
                "none"
            }
        }
        log("opened ${message.type} link=$outcome")
        for (listener in deps.openListeners) {
            try {
                listener.onOpened(message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deps.logger.warn(PUSH_LOG_TAG, e) { "push open listener failed" }
            }
        }
    }

    // --- helpers ------------------------------------------------------------------------------

    private fun currentAccount(): String? = (deps.sessions.state.value as? SessionState.Authenticated)?.accountId

    private fun currentGeneration(): Long? = when (val session = deps.sessions.state.value) {
        is SessionState.Authenticated -> session.generation
        is SessionState.Anonymous -> session.generation
        else -> null
    }

    private fun publishEnabled() {
        mutableState.update { it.copy(enabled = wanted(currentAccount())) }
    }

    /**
     * Writes [record] as a read-merge-write ([mergeRecord]): what another process sharing the store wrote since
     * this one last read it is kept, so a stale copy never overwrites another tab's opt-out.
     */
    private suspend fun save(finish: (merged: PushRecord, theirs: PushRecord) -> PushRecord = { merged, _ -> merged }) {
        try {
            val mine = record
            val since = base
            val merged = deps.store.update { theirs -> finish(mergeRecord(since, mine, theirs), theirs) }
            record = merged
            base = merged
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deps.logger.warn(PUSH_LOG_TAG, e) { "push store write failed" }
        }
    }

    /** [PushStore.rememberTurnedOff]: off before the record that says so is written, on after it, so a death between errs to off. */
    private suspend fun rememberTurnedOffLocked(off: Boolean) {
        try {
            deps.store.rememberTurnedOff(off)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deps.logger.warn(PUSH_LOG_TAG, e) { "push choice not remembered" }
        }
    }

    /**
     * Takes in what another process sharing the store (a browser tab: one `localStorage` record per origin)
     * wrote since this one last read it, merged with this process's unsaved changes ([mergeRecord]).
     *
     * The session is read from explicit evidence, never from a missing registration: every process writes
     * [PushRecord.sessionAccount] when its session signs in ([joinLocked]) and clears it when that session
     * ends. A process whose account the record no longer names (another tab signed out, or signed in as
     * another account; a browser's tabs share the session cookies) is stale and stops, until its own session
     * state moves on, [resume], or the record names its account again: its next request could go out under the
     * cookies of the account signed in now, which the session manager never sees. An opt-out, a take-back, a
     * refusal, a new token and a sign-in of the same account leave the evidence as it is.
     */
    private suspend fun syncLocked() {
        val stored = try {
            deps.store.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deps.logger.warn(PUSH_LOG_TAG, e) { "push store read failed" }
            return
        }
        val first = !read
        read = true
        if (stored == base) return
        val account = joined
        // The evidence names this process's account again (a sign-out and sign-in of it elsewhere): the shared
        // cookies are that account's, so a stop for the session ending elsewhere is lifted. Its own sign-out is not.
        if (endedElsewhere && account != null && stored.sessionAccount == account && account == currentAccount()) {
            log("session evidence names this account again")
            drain = null
        }
        val ended = account != null && account == currentAccount() && stored.sessionAccount != account
        record = mergeRecord(base, record, stored)
        base = stored
        if (ended && !drained) {
            log("session ended in another process")
            drainLocked(currentGeneration(), DrainCause.EndedElsewhere)
            if (state.value.registration != Registration.Blocked) setRegistration(Registration.Off)
        }
        if (first) migrateInstallationOptOutLocked()
        publishEnabled()
    }

    /** What the OS said to one question; null = nothing. [number] orders the questions. */
    private class Reading(val number: Long, val permission: PushPermission?)

    /** Older than every answer of the OS: it changes nothing, and what the OS said last stands. */
    private fun notAsked(current: PushPermission) = Reading(0, current)

    private suspend fun nextReading(): Long = readings.withLock { ++asked }

    /** Asks the OS. Slow when it is silent, so never needed under [ops] by a caller that can ask before it. */
    private suspend fun read(p: PushProvider): Reading {
        val number = nextReading()
        return Reading(number, p.knownPermission())
    }

    /**
     * Applies [read] to the state and returns the permission to act on, null = not known. A reading a newer
     * one has overtaken (it was slow, or its reader waited for [ops]) changes nothing: the newer one is returned.
     */
    private suspend fun settle(read: Reading): PushPermission? = readings.withLock {
        val reading = if (read.permission == null && heard.number > read.number) heard else read
        if (reading.number < applied) return@withLock state.value.permission.takeIf { state.value.permissionKnown }
        applied = reading.number
        val permission = reading.permission
        // The last answer stays, marked as not known now.
        mutableState.update { it.copy(permission = permission ?: it.permission, permissionKnown = permission != null) }
        permission
    }

    private fun setRegistration(registration: Registration) {
        val before = mutableState.value.registration
        mutableState.update { it.copy(registration = registration) }
        if (before != registration) log("state ${registration.name.lowercase()}")
    }

    private fun log(text: String) {
        deps.logger.info(PUSH_LOG_TAG) { "stapel.push $text" }
    }
}

/** Why no report may start: the cause of a drain of [DefaultPushController]. */
private enum class DrainCause {
    /** This process's farewell (an explicit sign-out). */
    Farewell,

    /** This process saw its session end. */
    SessionEnd,

    /** The record's session evidence names another account or none (see `syncLocked`): this process is stale. */
    EndedElsewhere,
}

private class Drain(val generation: Long?, val cause: DrainCause)

/** A token deletion the provider was asked for. */
private class Deletion(val askedAt: Instant) {
    /** Whether it was done. */
    val answer = CompletableDeferred<Boolean>()

    /** A token was handed out while it was out: which of the two came first is not known. */
    @Volatile
    var tokenSince = false

    /** When it is done, nothing is owed any more. */
    @Volatile
    var coversDebt = true
}

private const val APP_VERSION_MAX = 64
private const val TIME_ZONE_MAX = 64
private const val LOCALE_MAX = 35

/** Zone names a platform answers when it cannot map the OS zone (the server refuses them too). */
private val PLACEHOLDER_ZONES = setOf("Etc/Unknown", "Factory", "Unknown")

/**
 * [id] trimmed, or null for what a platform answers when it does not know (`Etc/Unknown`, `Factory`,
 * `Unknown`, a blank) and for what cannot be a zone name (longer than 64, whitespace inside), so the
 * server keeps the zone it had instead of storing a wrong one. Real zones pass, `UTC` and `Etc/GMT-3` too.
 */
internal fun reportableTimeZone(id: String): String? {
    val zone = id.trim()
    if (zone.isEmpty() || zone.length > TIME_ZONE_MAX || zone.any { it.isWhitespace() }) return null
    return zone.takeUnless { it in PLACEHOLDER_ZONES }
}

/** Statuses worth walking the backoff for: no answer (0 or none), timeouts, rate limits, the server's own faults. */
private fun transient(error: StapelError): Boolean {
    val status = error.status ?: return true
    return status == 0 || status == 408 || status == 425 || status == 429 || status >= 500
}

/** [tag] when it is a usable BCP 47 language tag; null for the undetermined `und` and blanks. */
internal fun reportableLocale(tag: String): String? {
    val locale = tag.trim().replace('_', '-')
    if (locale.isEmpty() || locale.length > LOCALE_MAX || locale.equals("und", ignoreCase = true) || locale.startsWith("und-")) return null
    if (!locale.all { it.isLetterOrDigit() || it == '-' }) return null
    return locale
}

private fun ProviderAvailability.marker(): String = when (this) {
    ProviderAvailability.Ready -> "ready"
    is ProviderAvailability.Unconfigured -> "unconfigured ($reason)"
    is ProviderAvailability.Unsupported -> "unsupported ($reason)"
}

/**
 * The record to keep when this process changed [mine] from [base] while the store moved on to [theirs] (another
 * process wrote it). Per field: the account sets ([PushRecord.optedOut], [PushRecord.offered]) are [theirs] plus
 * what this process added minus what it removed (an opt-out is removed only by an `enable()` of this process, so
 * another process's opt-out is never dropped); a single value ([PushRecord.enabled],
 * [PushRecord.installationOptedOut], each refused value, and the registration as one fingerprint and account
 * pair) is this process's when it changed it, else [theirs].
 */
internal fun mergeRecord(base: PushRecord, mine: PushRecord, theirs: PushRecord): PushRecord {
    fun <T> one(pick: (PushRecord) -> T): T = if (pick(mine) != pick(base)) pick(mine) else pick(theirs)
    fun many(pick: (PushRecord) -> Set<String>): Set<String> =
        pick(theirs) + (pick(mine) - pick(base)) - (pick(base) - pick(mine))
    val registration = one { it.registeredFingerprint to it.registeredAccount }
    return PushRecord(
        enabled = one { it.enabled },
        optedOut = many { it.optedOut },
        offered = many { it.offered },
        registeredFingerprint = registration.first,
        registeredAccount = registration.second,
        installationOptedOut = one { it.installationOptedOut },
        refusedTimeZone = one { it.refusedTimeZone },
        refusedLocale = one { it.refusedLocale },
        sessionAccount = one { it.sessionAccount },
        tokenDeletionOwed = one { it.tokenDeletionOwed },
    )
}
