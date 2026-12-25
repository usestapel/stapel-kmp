package stapel.auth.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import stapel.auth.model.RemovedCredential
import stapel.cache.BoundEntry
import stapel.cache.QuerySpec
import stapel.cache.ReadPolicy
import stapel.cache.StapelCache
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.wire.CacheKey
import stapel.wire.sameAccount
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps the two one-time notices of a sign-in in the account's own cache partition. The entry is `local`: no
 * server answer brings it back, so it is kept when another account takes the browser over, and it goes with the
 * partition when the account's session ends.
 *
 * What the screens read is in memory and changes at once; the store follows as soon as the account's partition is
 * open. [changes] holds what has not reached it yet, per account.
 */
internal class PendingNotices(
    private val cache: StapelCache,
    private val sessions: SessionManager,
    scope: CoroutineScope,
    private val removed: RemovedCredentialsNotice,
    private val released: ContactReleasedNotice,
) {
    /** account → (notice → present), applied over the stored set. */
    private val changes = MutableStateFlow<Map<String, Map<String, Boolean>>>(emptyMap())

    /** Guards [owner], [loaded], [claim] and what the two notices show. */
    private val guard = Mutex()

    /** Whose notices are on screen. Written under [guard]; an acknowledgement reads it from the UI thread. */
    @Volatile
    private var owner: String? = null

    /** The account whose stored set was read into memory. */
    private var loaded: String? = null

    /** The account being signed in, until its session is published: until then the session names the one before. */
    private var claim: String? = null

    /** Bumped when a sign-in is over, so what waited for it is looked at again. */
    private val signedIn = MutableStateFlow(0)

    init {
        removed.onRead = { record(owner, removed.pending.value.map(::key), present = false) }
        released.onRead = { if (released.pending.value) record(owner, listOf(RELEASED), present = false) }
        val account = sessions.state.map { it.account() }.distinctUntilChanged()
        scope.launch {
            combine(account, changes, signedIn) { id, _, _ -> id }.collectLatest { id -> if (id != null) sync(id) }
        }
    }

    /** A sign-in of [account], after [previous]: [publish] makes it the session; what it removed is shown before. */
    suspend fun <T> signingIn(
        account: String,
        previous: String?,
        credentials: Set<RemovedCredential>,
        contactReleased: Boolean,
        publish: suspend () -> T,
    ): T {
        val id = account.lowercase()
        guard.withLock {
            if (previous == null || !sameAccount(previous, account)) reset()
            claim = id
            owner = id
            val keys = credentials.map(::key) + listOfNotNull(RELEASED.takeIf { contactReleased })
            if (keys.isNotEmpty()) {
                record(id, keys, present = true)
                if (credentials.isNotEmpty()) removed.show(removed.pending.value + credentials)
                if (contactReleased) released.show(true)
            }
        }
        return try {
            publish()
        } finally {
            withContext(NonCancellable) { guard.withLock { claim = null } }
            signedIn.update { it + 1 }
        }
    }

    /** The session ended. [keep]: nobody signed out (another account took over), so what is unwritten stays. */
    suspend fun sessionEnded(account: String?, keep: Boolean) {
        guard.withLock {
            if (!keep) (account?.lowercase() ?: owner)?.let { id -> changes.update { it - id } }
            forgetOthers()
        }
    }

    /** Another account took over: takes the previous one's notices off the screen without forgetting them. */
    suspend fun accountSwitched() {
        guard.withLock { forgetOthers() }
    }

    /** The removed password of [account] was replaced: nothing to tell it after a restart. */
    fun passwordSet(account: String?) {
        record(account?.lowercase(), listOf(key(RemovedCredential.Password)), present = false)
    }

    /** Empties the screens unless they show the account of the session. Under [guard]. */
    private fun forgetOthers() {
        if (claim != null) return
        val session = sessions.state.value
        val now = session.account()?.lowercase()
        if (session is SessionState.Unauthenticated || now != null && owner != now) reset()
    }

    /** Under [guard]. */
    private fun reset() {
        owner = null
        loaded = null
        removed.show(emptySet())
        released.show(false)
    }

    private fun record(account: String?, keys: List<String>, present: Boolean) {
        if (account == null || keys.isEmpty()) return
        changes.update { all -> all + (account to all[account].orEmpty() + keys.associateWith { present }) }
    }

    private suspend fun sync(account: String) {
        val id = account.lowercase()
        guard.withLock { forgetOthers() }
        val entry = partitionOf(account)
        val stored = entry.peek()?.data.orEmpty().toSet()
        if (!entry.isOpen) return
        guard.withLock {
            val current = sessions.state.value.account()?.lowercase()
            if (current == id && (claim == null || claim == id) && loaded != id) {
                if (owner != id) reset()
                owner = id
                loaded = id
                // Read again when something was recorded meanwhile: an acknowledgement must not be undone.
                do {
                    val seen = changes.value
                    val now = stored.apply(seen[id])
                    removed.show(RemovedCredential.entries.filterTo(mutableSetOf()) { key(it) in now })
                    released.show(RELEASED in now)
                } while (seen !== changes.value)
            }
        }
        val unwritten = changes.value[id] ?: return
        val next = stored.apply(unwritten)
        if (next != stored && !entry.write(next.sorted())) return
        changes.update { all ->
            val left = all[id].orEmpty().filter { (k, v) -> unwritten[k] != v }
            if (left.isEmpty()) all - id else all + (id to left)
        }
    }

    /** The open partition of [account]; the cache binding follows the session a moment later. */
    private suspend fun partitionOf(account: String): BoundEntry<List<String>> {
        var wait = 10.milliseconds
        while (true) {
            val entry = cache.bind(SPEC)
            if (entry.isOpen && sameAccount(entry.accountId, account)) return entry
            delay(wait)
            wait = (wait * 2).coerceAtMost(1.seconds)
        }
    }

    private fun Set<String>.apply(changes: Map<String, Boolean>?): Set<String> =
        if (changes == null) this else this - changes.filterValues { !it }.keys + changes.filterValues { it }.keys

    private fun key(credential: RemovedCredential): String = "removed.${credential.name}"

    private fun SessionState.account(): String? = when (this) {
        is SessionState.Authenticated -> accountId
        is SessionState.Anonymous -> accountId
        else -> null
    }

    private companion object {
        const val RELEASED = "contact_released"

        val SPEC: QuerySpec<List<String>> = QuerySpec(
            key = CacheKey.of("auth", "pending_notices"),
            serializer = ListSerializer(String.serializer()),
            schemaHash = "auth.pending_notices.1",
            policy = ReadPolicy.Immutable,
            local = true,
        )
    }
}
