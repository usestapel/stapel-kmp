package stapel.cache.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.cache.ManagedStapelCache
import stapel.cache.WipeTarget
import stapel.session.Erasure
import stapel.session.LogoutHook
import stapel.session.SessionEnd
import stapel.session.SessionManager
import stapel.session.SessionStartHook
import stapel.session.SessionState
import stapel.wire.sameAccount
import kotlin.time.Duration.Companion.seconds

/**
 * Binds the cache's partitions to the session (one binding per app, created in the composition root):
 *
 * - `Initializing`, `Undetermined`: nothing happens, so user-scoped reads wait in `Loading` (the session-ready gate);
 * - a session (signed in or guest): the account's partition opens — at cold start from the stored
 *   tokens, before any request, so the last known values paint first;
 * - a sign-in over a live session of another account: that session ends first, as below under [SessionEnd.AccountChanged];
 * - before a sign-in or an account change is published ([SessionStartHook]) whatever is open closes and reads wait, so the
 *   first thing the new account reads or writes is in its own partition;
 * - session end (logout, expiry, revocation, any cause): the account's partition is wiped from a
 *   [LogoutHook], which the session runs before it publishes "signed out" — no opt-out. Under
 *   [SessionEnd.AccountChanged] (another account took over, nobody signed out here) and when a bearer session
 *   expired, or in a browser lost its storage ([SessionManager.keepsUnsent]), what the account has not sent yet, its
 *   `local` entries, is set aside without an age limit and is back when that account signs in again, or deleted when the person gives it up
 *   ([LogoutHook.onUnsentDiscarded]);
 * - first settled state: partitions of other accounts are wiped. With a session of an account, what the others had not
 *   sent yet is set aside first, as under [SessionEnd.AccountChanged]: the account may have changed while the app was
 *   closed. Without one, all of it goes: a sign-out may have been cut off. Unless the start itself ended the session as
 *   [SessionEnd.Expired] and [SessionManager.keepsUnsent] says so, or lost the stored sign-in ([SessionEnd.StorageLost]):
 *   then it is set aside too. Under
 *   [Erasure.Unknown] nothing goes until a later
 *   state says who is signed in, or that nobody is;
 * - an account whose partition does not open (its last wipe is still unfinished) waits a moment and is tried once more;
 *   if it still does not open, the account works without a stored cache until the session changes again or the app
 *   restarts, and what it writes, its `local` entries included, lives in memory only; the cache reports it as
 *   `CacheEvent.StorageFailed`.
 *
 * @param cache the app's cache.
 * @param session the app's session.
 * The account is [SessionState.Authenticated.accountId] / [SessionState.Anonymous.accountId] as the
 * session publishes it (read from the stored tokens, so the partition opens before any request); a
 * session whose token names no account gets no account partition.
 *
 * @param scope application scope the binding collects in.
 */
public class CacheSessionBinding(
    private val cache: ManagedStapelCache,
    private val session: SessionManager,
    private val scope: CoroutineScope,
) : AutoCloseable {
    private val lock = Mutex()
    private var current: String? = null
    private var settledOnce = false

    /** A session is about to be named; its own state opens the partition, not a "signed out" still on its way here. */
    private var expecting = false

    /** Sessions up to this generation are over: their state may get here after their end, and opens nothing. */
    private var over = 0L
    private val hook: AutoCloseable = session.registerLogoutHook(object : LogoutHook {
        override suspend fun onSessionEnd(cause: SessionEnd) = endSession(cause)

        override suspend fun onUnsentDiscarded(accountId: String) = discard(accountId)
    })
    private val start: AutoCloseable = session.registerStartHook(SessionStartHook { expect(it) })
    private val job: Job = scope.launch { session.state.collect { follow(it) } }

    private suspend fun follow(state: SessionState) = lock.withLock {
        if (state.generation().let { it != null && it <= over }) return@withLock
        val account = when (state) {
            SessionState.Initializing, SessionState.Undetermined -> return@withLock
            is SessionState.Authenticated -> state.accountId
            is SessionState.Anonymous -> state.accountId
            is SessionState.Unauthenticated -> if (expecting) return@withLock else null
        }
        expecting = false
        current = account
        if (!attempt { cache.setAccount(account) }) reopenLater(account)
        // Nobody is known to have signed out: what the account holds waits for it.
        val unknown = (state as? SessionState.Unauthenticated)?.erasure == Erasure.Unknown
        if (!settledOnce && !unknown) {
            settledOnce = true
            // The session of the last run ended at this start, and nobody chose it: unsent entries wait for their account.
            val cause = (state as? SessionState.Unauthenticated)?.cause
            val refused = cause == SessionEnd.StorageLost || cause == SessionEnd.Expired && session.keepsUnsent(SessionEnd.Expired)
            val target = when {
                account != null -> WipeTarget.AllAccountsExcept(account, keepLocal = true)
                refused -> WipeTarget.AllAccountsExcept(NOBODY, keepLocal = true)
                else -> WipeTarget.AllAccounts
            }
            attempt { cache.wipe(target) }
        }
    }

    private suspend fun expect(account: String?) {
        // Read before waiting for the lock: the session that is still published is the one that is replaced.
        val replaced = session.state.value.generation()
        lock.withLock {
            expecting = true
            replaced?.let { over = maxOf(over, it) }
            // Its data is wiped also when its session ends before its state got here.
            current = account
            cache.expectAccount()
        }
    }

    /**
     * One more try for a partition that did not open. Reads and `local` writes wait until then: a write taken without a
     * partition would be lost when it opens. A second failure costs the stored cache, not the session.
     */
    private fun reopenLater(account: String?) {
        scope.launch {
            delay(REOPEN_AFTER)
            lock.withLock {
                if (current == account && !attempt { cache.setAccount(account) }) {
                    if (account == null) cache.setAccount(null) else cache.setAccountUnstored(account)
                }
            }
        }
    }

    /** Whether [step] went through; the cache itself reports a failure and tries what a wipe left again. */
    private suspend fun attempt(step: suspend () -> Unit): Boolean = try {
        step()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private suspend fun endSession(cause: SessionEnd) {
        // Its state is published until the hooks are done, and may not have got here yet. Read before waiting for the lock.
        val ending = session.state.value
        val keeps = session.keepsUnsent(cause)
        var locked = false
        try {
            // The session cancels a hook that takes too long; one still waiting here would never get to the wipe.
            withContext(NonCancellable) {
                lock.lock()
                locked = true
            }
            expecting = false
            ending.generation()?.let { over = maxOf(over, it) }
            val ended = current ?: ending.accountId() ?: return
            current = null
            cache.wipe(WipeTarget.Account(ended, keepLocal = keeps))
            cache.setAccount(null)
        } finally {
            if (locked) lock.unlock()
        }
    }

    /** The person gave up what was set aside for [account]. Not its open partition: it is back, and all of it is its own. */
    private suspend fun discard(account: String) {
        // As in [endSession]: cut off by the session's budget it still deletes.
        withContext(NonCancellable) {
            lock.withLock { if (!sameAccount(current, account)) cache.wipe(WipeTarget.Account(account)) }
        }
    }

    /** Stops following the session (the cache keeps its current partition). */
    override fun close() {
        job.cancel()
        hook.close()
        start.close()
    }

    private companion object {
        /** No account has this id: every partition is another one's. */
        const val NOBODY = "stapel:nobody"

        /** Longer than a store waits for the calls that keep a partition from being deleted. */
        val REOPEN_AFTER = 3.seconds
    }
}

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
