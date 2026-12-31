@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import stapel.runtime.Connectivity
import stapel.runtime.NetworkStatus
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.StapelLogger
import stapel.runtime.info
import stapel.runtime.warn
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.TokenVaultConfig
import stapel.session.vault.VaultRead
import stapel.session.vault.platformTokenVault
import stapel.wire.sameAccount
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Where the sign-outs the server has not heard of are kept until it has (rule 19 of [SessionManager]): [OWED_SIGN_OUT_SLOTS] vaults
 * of one record each, as well protected as the session's own [TokenVault] and none of them that vault. A record holds the
 * refresh token of a session that has ended here; only [TokenRefresher.revoke] is ever given it. [platformOwedSignOutVaults] is
 * the platform's.
 */
public fun interface OwedSignOutVaults {
    /** The vault of slot [index], from 0 until [OWED_SIGN_OUT_SLOTS]: the same record for the same index, also in the next process. */
    public fun slot(index: Int): TokenVault
}

/** How many sign-outs are kept for a later start; when there are more, the oldest is repeated in this run only. */
public const val OWED_SIGN_OUT_SLOTS: Int = 4

/**
 * The slots in the platform's own secure storage ([platformTokenVault], what it protects from is said there), named after
 * [config]'s namespace and not shared with app extensions. Null in a browser, which keeps no token. `sessionModule()` uses it
 * where the session's vault is the platform's too.
 */
public fun platformOwedSignOutVaults(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    config: TokenVaultConfig = TokenVaultConfig(),
): OwedSignOutVaults? = if (inBrowser) null else {
    OwedSignOutVaults { index -> platformTokenVault(platform, dispatchers, TokenVaultConfig("${config.namespace}.owed-$index")) }
}

/**
 * A sign-out the server has not heard of. Not a session and not a pair: the refresh token goes to [TokenRefresher.revoke] and to
 * a slot, and nowhere else. Nothing else of the session is kept but whose it was. What the queue notes about it is guarded by
 * [OwedSignOuts].
 */
internal class OwedSignOut private constructor(
    private val token: String,
    val accountId: String?,
    private val at: Instant,
    val until: Instant,
    /** The session it ended; 0: a record found at a start. */
    val generation: Long,
    /** Its slot dates it after the present clock: to be written again as it is here. */
    val redated: Boolean = false,
) : Comparable<OwedSignOut> {
    /** False while the sign-out is still going on here. */
    var released = false

    /** Whether a slot holds it: then it outlives its tries, and the process. */
    var stored = false

    /** Not asked again before the next occasion ([OwedSignOuts.takeUp]). */
    var parked = false

    /** Whether the server was asked in this process and gave no answer. */
    var asked = false

    /** Asked at once, without the pause before a first try. */
    var soon = false
    var tries = 0
    var notBefore: Instant? = null

    /** Changes when a question begins and when it ends. */
    var turn = 0

    /** When it ends, whatever the network: at [until] once the server was asked, and [LAST_DEBT] after the sign-out if it never was. */
    val end: Instant get() = if (asked) until else at + LAST_DEBT

    /** The one use of the token. */
    suspend fun tell(revoke: suspend (TokenPair) -> RevokeOutcome): RevokeOutcome = revoke(record().tokens)

    fun isSameAs(other: OwedSignOut): Boolean = token == other.token

    /** What a slot stores. The access token is none: it has no signature and says whose the session was. */
    fun record(): StoredSession {
        val claims = buildJsonObject {
            accountId?.let { put(ACCOUNT_ID_CLAIM, JsonPrimitive(it)) }
            put("iat", JsonPrimitive(at.epochSeconds))
        }
        val body = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(claims.toString().encodeToByteArray())
        return StoredSession(TokenPair("$OWED.$body.", token, until), SessionKind.Authenticated)
    }

    override fun compareTo(other: OwedSignOut): Int = at.compareTo(other.at)

    /** Never the token, nor whose it is. */
    override fun toString(): String = "OwedSignOut(***)"

    companion object {
        private const val OWED = "owed"

        fun of(pair: TokenPair, accountId: String?, generation: Long, now: Instant): OwedSignOut {
            val longest = now + LONGEST_DEBT
            // An expiry already past is this clock's word against a session that was live: the server is asked.
            val expiry = jwtExpiry(pair.refreshToken)?.takeIf { it > now } ?: longest
            return OwedSignOut(pair.refreshToken, accountId, now, minOf(expiry, longest), generation)
        }

        /** Null when [record] is no owed sign-out. By the clock of [now] it is kept no longer than any other, whatever clock dated it. */
        fun from(record: StoredSession, now: Instant): OwedSignOut? {
            val tokens = record.tokens
            if (tokens.accessToken.substringBefore('.') != OWED) return null
            val dated = jwtIssuedAt(tokens.accessToken) ?: return null
            val at = minOf(dated, now)
            val until = minOf(tokens.accessExpiresAt ?: return null, at + LONGEST_DEBT)
            return OwedSignOut(tokens.refreshToken, jwtAccountId(tokens.accessToken), at, until, generation = 0, redated = dated > now)
        }
    }
}

/**
 * Rule 19: the sign-outs the server has not heard of, in memory and, where there are [vaults], in their slots. Memory is what
 * counts: the slots are read once, after the start knows who is signed in, and follow it. So a debt is in one place only, and one job at a
 * time tells the server of it. No credential comes out of here, and none is logged.
 *
 * Another process over the same slots (a desktop app started twice) keeps its debts: a slot is looked at again before it is
 * written or emptied, and what this process did not put or find there stays for the next start. Without a lock between processes a
 * race remains: what the other one writes between that look and the write or deletion is lost to later starts.
 *
 * Lock order: the caller's own, then [io], then [mutex]. [mutex] is never held across a call to a store or the server.
 *
 * @param pause waits before the next try: longer from step to step, or until something says that it may work now.
 * @param say warns, once, that nothing outlives the process.
 */
internal class OwedSignOuts(
    vaults: OwedSignOutVaults?,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val connectivity: Connectivity?,
    private val logger: StapelLogger,
    private val tell: suspend (OwedSignOut) -> RevokeOutcome,
    private val pause: suspend (step: Int) -> Unit,
    private var say: Boolean,
) {
    private class Slot(val vault: TokenVault) {
        /** Whether it was read: until then something from an earlier run may be in it. */
        var known = false
        var debt: OwedSignOut? = null

        /** What is in it is of no use and is to be deleted. */
        var stale = false

        /** What this process put or found there: only that is its own to replace or delete. */
        val own = mutableListOf<OwedSignOut>()
    }

    private enum class Content { Nothing, Own, Foreign }

    /** Whether debts can outlive the process. */
    val lasting: Boolean = vaults != null

    /** Guarded by [io]. */
    private val slots = vaults?.let { from -> List(OWED_SIGN_OUT_SLOTS) { Slot(from.slot(it)) } }.orEmpty()
    private val io = Mutex()

    /** Guards the next four and the notes of every debt. */
    private val mutex = Mutex()
    private val debts = mutableListOf<OwedSignOut>()
    private var worker: Job? = null

    /** Ends debts for their age while nothing else happens. */
    private var ageing: Job? = null

    /** Who signed in before every slot was read: their debts are over, null standing for a sign-in that named nobody. */
    private val back = mutableListOf<String?>()
    private var allKnown = slots.isEmpty()

    /** One question at a time, whoever asks. */
    private val telling = Mutex()

    /**
     * Takes on the sign-out of [pair]; [keep] stores it, [release] lets it be told. It replaces an older one of its [generation], since the
     * server may know that session by the newest token only; with [first] an older call may already have brought a newer one, and
     * that stays.
     */
    suspend fun enter(pair: TokenPair, accountId: String?, generation: Long, first: Boolean): OwedSignOut = mutex.withLock {
        val debt = OwedSignOut.of(pair, accountId, generation, clock.now())
        val before = debts.firstOrNull { it.isSameAs(debt) || first && generation != 0L && it.generation == generation }
        if (before != null) return before
        if (generation != 0L) debts.removeAll { it.generation == generation }
        debts += debt
        watchAge()
        debt
    }

    /** Stores [debt] for the next process, within [PATIENCE]; when that fails, it is told from memory. */
    suspend fun keep(debt: OwedSignOut) {
        if (slots.isEmpty()) {
            if (say) logger.warn(TAG) { MEMORY_ONLY }
            say = false
            return
        }
        withTimeoutOrNull(PATIENCE) {
            io.withLock {
                read()
                if (!mutex.withLock { debt in debts && !debt.stored }) return@withLock
                val open = slots.filter { it.known }
                val best = open.filter { it.debt == null && !it.stale } +
                    open.filter { it.stale || mutex.withLock { it.debt !in debts || it.debt?.stored == false } } +
                    listOfNotNull(open.filter { it.debt != null }.minByOrNull { checkNotNull(it.debt) })
                val slot = best.firstOrNull { slot -> look(slot).let { it == Content.Nothing || it == Content.Own } } ?: return@withLock
                val displaced = slot.debt
                slot.debt = debt
                slot.own += debt
                // Until the write has returned, nobody knows what is in it.
                slot.stale = true
                mutex.withLock { displaced?.stored = false }
                if (attempt("store") { slot.vault.write(debt.record()) }) {
                    slot.stale = false
                    mutex.withLock { debt.stored = true }
                }
            }
        }
        if (!mutex.withLock { debt.stored || debt !in debts }) logger.warn(TAG) { "an owed sign-out is not stored; it is repeated while this process runs" }
        // One it replaced.
        scope.launch { sweep() }
    }

    suspend fun owes(generation: Long): Boolean = mutex.withLock { debts.any { it.generation == generation } }

    /** Nothing is owed for [generation]: the server heard of its sign-out, or it was called off. */
    suspend fun drop(generation: Long) {
        if (mutex.withLock { debts.removeAll { it.generation == generation }.also { stopWatching() } }) scope.launch { sweep() }
    }

    /** The sign-out is done here: the server can be told. */
    suspend fun release(generation: Long) = start { debts.forEach { if (it.generation == generation) it.released = true } }

    /** [release] of one that has no generation. */
    suspend fun release(debt: OwedSignOut) = start { debt.released = true }

    /**
     * [accountId] is signed in from now on: what it owed is over. Where either side names no account, every debt it could be is over
     * too: the server may end the session that is live now by the token of an earlier one, and a live session is never ended for an
     * old sign-out. The price is that such a debt is never told, and the old session lives until it expires. The caller holds the
     * lock its session begins under, so that a sign-out of that session comes after this.
     */
    suspend fun forget(accountId: String?) {
        mutex.withLock { if (!allKnown) back += accountId }
        if (mutex.withLock { debts.removeAll { it.isOf(accountId) }.also { stopWatching() } }) scope.launch { sweep() }
    }

    private fun OwedSignOut.isOf(other: String?) = accountId == null || other == null || sameAccount(accountId, other)

    /** Whatever is still owed gets its tries again, those of an earlier process included. Only once it is known who is signed in. */
    suspend fun takeUp() {
        sweep()
        start {
            for (it in debts) if (it.parked) {
                it.parked = false
                it.tries = 0
                it.soon = true
            }
        }
    }

    /** Asks about each debt once, now, unless the server asked to wait; true when nothing is owed any more. */
    suspend fun settle(atMost: Duration): Boolean {
        withTimeoutOrNull(atMost) {
            io.withLock { read() }
            if (connectivity?.status?.value == NetworkStatus.Offline) return@withTimeoutOrNull
            for ((debt, turn) in mutex.withLock { debts.filter { it.released }.map { it to it.turn } }) {
                if (mutex.withLock { debt.notBefore?.let { it > clock.now() } } != true) ask(debt, turn)
            }
        }
        return mutex.withLock { debts.isEmpty() && allKnown }
    }

    /** Under [mutex]. A look a day at least: the device may sleep, and its clock may be set. */
    private fun watchAge() {
        if (ageing != null) return
        ageing = scope.launch {
            while (true) {
                val left = mutex.withLock {
                    debts.minOfOrNull { it.end }?.let { it - clock.now() } ?: run {
                        ageing = null
                        return@launch
                    }
                }
                delay(left.coerceIn(1.seconds, 1.days))
                sweep()
            }
        }
    }

    /** Under [mutex]: nothing is owed, so nothing ages. */
    private fun stopWatching() {
        if (debts.isNotEmpty()) return
        ageing?.cancel()
        ageing = null
    }

    private suspend fun start(change: () -> Unit) = mutex.withLock {
        change()
        if (worker == null && next() != null) worker = scope.launch { work() }
    }

    private fun next(): OwedSignOut? = debts.firstOrNull { it.released && !it.parked }

    private suspend fun work() {
        while (true) {
            var turn = 0
            var wait: Instant? = null
            var step: Int? = 0
            val next = mutex.withLock {
                next().also {
                    if (it == null) worker = null else {
                        turn = it.turn
                        wait = it.notBefore
                        step = it.tries.takeUnless { _ -> it.soon }
                        it.soon = false
                    }
                }
            } ?: return
            // What the server asked for is not cut short by a network that returns.
            wait?.let { delay((it - clock.now()).coerceIn(Duration.ZERO, LONGEST_WAIT)) }
            step?.let { pause(it) }
            connectivity?.status?.first { it != NetworkStatus.Offline }
            ask(next, turn)
        }
    }

    /** One question about [debt], unless it is over or somebody asked since [turn]. */
    private suspend fun ask(debt: OwedSignOut, turn: Int) = telling.withLock {
        val due = mutex.withLock {
            when {
                debt !in debts || debt.turn != turn -> false
                else -> true.also { debt.turn++ }
            }
        }
        if (due) {
            var answer: RevokeOutcome? = null
            val outcome = try {
                tell(debt).also { answer = it }
            } finally {
                withContext(NonCancellable) { mutex.withLock { note(debt, answer) } }
            }
            logger.info(TAG) { "owed sign-out: ${outcome::class.simpleName}" }
        }
        scope.launch { sweep() }
    }

    /**
     * [outcome] null: the question was cut off, and says nothing. The [OwedSignOut.until] of a debt counts from here on: a clock that is
     * wrong by some weeks does not drop one the server was never asked about.
     */
    private fun note(debt: OwedSignOut, outcome: RevokeOutcome?) {
        debt.turn++
        when (outcome) {
            null -> Unit
            is RevokeOutcome.NoAnswer -> {
                debt.asked = true
                debt.notBefore = outcome.retryAfter?.let { clock.now() + it.coerceAtMost(LONGEST_WAIT) }
                debt.tries++
                when {
                    clock.now() >= debt.until -> debts -= debt
                    debt.tries < REVOKE_TRIES -> Unit
                    debt.stored -> debt.parked = true
                    else -> debts -= debt
                }
            }
            else -> debts -= debt
        }
        stopWatching()
    }

    /** Reads what was not read yet, and deletes from the slots what is owed no longer. */
    private suspend fun sweep() {
        dropOld()
        if (slots.isEmpty()) return
        io.withLock {
            read()
            for (slot in slots) {
                if (!slot.known) continue
                val over = slot.debt?.let { mutex.withLock { it !in debts } } ?: slot.stale
                if (!over) continue
                val there = look(slot) ?: continue
                if (there == Content.Own && !attempt("delete") { slot.vault.clear() }) continue
                slot.debt = null
                slot.stale = false
                slot.own.clear()
            }
        }
    }

    private suspend fun dropOld() {
        val dropped = mutex.withLock { debts.removeAll { clock.now() >= it.end } }
        if (dropped) logger.info(TAG) { "an owed sign-out is given up for its age" }
    }

    /** What is in [slot] at this moment; null when that cannot be said. Under [io]. */
    private suspend fun look(slot: Slot): Content? {
        var read: VaultRead? = null
        if (!attempt("read") { read = slot.vault.read() }) return null
        return when (val found = read) {
            null -> null
            VaultRead.Empty -> Content.Nothing
            is VaultRead.Unreadable -> if (found.lost) Content.Own else null
            is VaultRead.Present -> {
                val debt = OwedSignOut.from(found.session, clock.now())
                if (debt == null || slot.own.any(debt::isSameAs)) Content.Own else Content.Foreign
            }
        }
    }

    /** Under [io]. A slot that cannot be read now is read at the next occasion. */
    private suspend fun read() {
        if (mutex.withLock { allKnown }) return
        for (slot in slots) {
            if (slot.known) continue
            var read: VaultRead? = null
            if (!attempt("read") { read = slot.vault.read() }) continue
            when (val found = read) {
                null -> continue
                VaultRead.Empty -> Unit
                is VaultRead.Unreadable -> if (found.lost) slot.stale = true else continue
                is VaultRead.Present -> {
                    val debt = OwedSignOut.from(found.session, clock.now())
                    debt?.let { slot.own += it }
                    val joined = mutex.withLock { debt?.let(::join) }
                    slot.debt = joined
                    slot.stale = joined == null
                    // Otherwise its time would begin anew with every start.
                    if (joined != null && debt?.redated == true) attempt("date") { slot.vault.write(joined.record()) }
                }
            }
            slot.known = true
        }
        mutex.withLock {
            allKnown = slots.all { it.known }
            if (allKnown) back.clear()
            if (worker == null && next() != null) worker = scope.launch { work() }
        }
    }

    /** What a slot held joins the queue; null when it is over. Under [mutex]. */
    private fun join(found: OwedSignOut): OwedSignOut? {
        // The start that found the same pair in the session's vault, or a slot written twice.
        debts.firstOrNull { it.isSameAs(found) }?.let { same -> return if (same.stored) null else same.also { it.stored = true } }
        if (back.any { found.isOf(it) } || clock.now() >= found.end) return null
        found.released = true
        found.stored = true
        found.soon = true
        debts += found
        watchAge()
        return found
    }

    private suspend fun attempt(what: String, call: suspend () -> Unit): Boolean = try {
        withTimeout(PATIENCE) { call() }
        true
    } catch (e: Throwable) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        // What JavaScript throws is no Exception.
        if (e !is Exception && !inBrowser) throw e
        // Not the exception itself: a host's vault may have put the record into it.
        logger.warn(TAG) { "owed sign-out: could not $what a slot (${e::class.simpleName})" }
        false
    }

    private companion object {
        const val TAG = "stapel.session"
        const val MEMORY_ONLY =
            "a sign-out the server has not heard of is repeated only while this process runs: the TokenVault is the app's own " +
                "and SessionQualifiers.OwedSignOuts is not bound"

        /** Tries in a row; after that a stored debt waits for the next occasion and another one is given up. */
        const val REVOKE_TRIES = 5
        val PATIENCE = 3.seconds
    }
}

/** The longest a server's `Retry-After` is obeyed. */
private val LONGEST_WAIT = 5.minutes

/** The longest a sign-out is owed once the server was asked; one it was not asked about by then is asked about once more. */
private val LONGEST_DEBT = 30.days

/** The longest a sign-out is owed at all, also on a device that is never online. */
private val LAST_DEBT = 60.days
