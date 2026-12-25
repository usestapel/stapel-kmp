package stapel.listings.favourite

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import stapel.cache.BoundEntry
import stapel.listings.api.ListingsApi
import stapel.listings.api.model.ListingDetail
import stapel.listings.error.ListingsError
import stapel.listings.error.ListingsErrorReason
import stapel.listings.internal.Reader
import stapel.listings.internal.account
import stapel.listings.internal.reader
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.session.SessionState
import stapel.wire.CallAccount
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds

/** How saving or unsaving a listing ended. */
public sealed interface FavouriteOutcome {
    /** The server holds what the reader wanted last; or the reader is another one by now, and there is nothing to tell them. */
    public data class Settled(
        /** Whether the listing is saved. */
        val saved: Boolean,
    ) : FavouriteOutcome

    /** Nobody is signed in: nothing was changed, the reader has to sign in first. */
    public data object SignInRequired : FavouriteOutcome

    /** It could not be done, and what is shown went back to what the server last said. */
    public data class Failed(
        /** Why. */
        val error: ListingsError,
    ) : FavouriteOutcome
}

/**
 * Which listings the reader saved: one state for every card and page of the app, so they always agree.
 *
 * A change shows at once and is undone when the server refuses it. The writes of one listing go out one after
 * another and the last wish wins: a slow answer to an earlier tap never overrules a later one, and an answer to a
 * read that started before a write is not believed. Writes run in the app's scope, so leaving a screen does not
 * lose them. A write is sent as the account that asked for it or not at all. When the session changes, everything
 * known about the previous reader is forgotten.
 */
public class Favourites internal constructor(
    private val api: ListingsApi,
    private val sessions: StateFlow<SessionState>,
    private val scope: CoroutineScope,
    private val row: suspend (id: Int) -> BoundEntry<ListingDetail>,
) {
    /** What is known about one listing. */
    private class Entry {
        /** What the server last said; null when it never did. */
        var held: Boolean? = null

        /** The reader's wish the server has not confirmed. */
        var wish: Boolean? = null

        /** A write got no answer: the server may or may not have [held]. */
        var doubtful = false

        /** When [held] was last changed by a write, on [ticks]. */
        var writtenAt = 0L

        /** Completed when the running writes end; null when none run. */
        var writing: CompletableDeferred<FavouriteOutcome>? = null
    }

    private val lock = Mutex()
    private var reader: Reader = sessions.value.reader()

    /** Whose writes go out now, for [reader]. */
    private var account: CallAccount? = sessions.value.account()
    private var entries = HashMap<Int, Entry>()
    private var ticks = 0L
    private val mutable = MutableStateFlow<Map<Int, Boolean>>(emptyMap())

    /**
     * What is known, by listing id: the reader's latest wish, else the server's word. A listing that is absent
     * is as its own row says (`favourite` of a card or a page), if this reader read it: see [rowsTrusted].
     */
    public val marks: StateFlow<Map<Int, Boolean>> = mutable.asStateFlow()

    private val mutableRowsTrusted = MutableStateFlow(true)

    /**
     * Whether what a host's rows say about being saved can be believed. False from the first change of the reader on:
     * a list the host still holds may have been read for the previous one, and nothing on a row tells.
     */
    public val rowsTrusted: StateFlow<Boolean> = mutableRowsTrusted.asStateFlow()

    private val mutableSaves = MutableSharedFlow<Int>(extraBufferCapacity = 64)

    /** The listings saved through this app, as the server confirms each. */
    internal val saves: SharedFlow<Int> = mutableSaves.asSharedFlow()

    init {
        scope.launch { sessions.map { it.reader() }.distinctUntilChanged().collect { lock.withLock { follow() } } }
    }

    /**
     * Turns the mark of the listing [id] over and returns when the server has settled it. Two quick taps are two
     * changes, whatever the screen had time to draw.
     *
     * @param shown what the listing's own row says, for a listing [marks] does not know; it counts while [rowsTrusted].
     */
    public suspend fun toggle(id: Int, shown: Boolean?): FavouriteOutcome = change(id) { !(it ?: shown.takeIf { rowsTrusted.value } ?: false) }

    /** Saves ([saved]) or unsaves the listing [id] and returns when the server has settled it. */
    public suspend fun set(id: Int, saved: Boolean): FavouriteOutcome = change(id) { saved }

    private suspend fun change(id: Int, next: (Boolean?) -> Boolean): FavouriteOutcome {
        val now = settledReader()
        if (now == Reader.Nobody) return FavouriteOutcome.SignInRequired
        return lock.withLock {
            follow()
            val entry = entries.getOrPut(id) { Entry() }
            entry.wish = next(entry.wish ?: entry.held)
            publish()
            entry.writing ?: CompletableDeferred<FavouriteOutcome>().also { done ->
                entry.writing = done
                scope.launch { write(id, entry, done) }
            }
        }.await()
    }

    /** Sends wishes until the server holds the last one, or refuses it. */
    private suspend fun write(id: Int, entry: Entry, done: CompletableDeferred<FavouriteOutcome>) {
        // The row held now, before anything is asked: by the answer the cache may be open for another account. An account
        // that is not known yet has no row to wait for.
        val held = scope.async(start = CoroutineStart.UNDISPATCHED) { row(id) }
        var outcome: FavouriteOutcome? = null
        var writer: Reader = Reader.Unsettled
        while (outcome == null) {
            var by: CallAccount? = null
            val wish = lock.withLock {
                next(id, entry).also {
                    if (it == null) outcome = FavouriteOutcome.Settled(entry.held == true)
                    by = account
                    writer = reader
                }
            } ?: break
            // Another account may sign in from here on: the call stays the writer's.
            val answer = withContext(by ?: EmptyCoroutineContext) { if (wish) api.listingsFavorite(id) else api.listingsUnfavorite(id) }
            outcome = lock.withLock { settle(id, entry, wish, answer.saved { it.favorited }) }
        }
        var end = outcome ?: FavouriteOutcome.Settled(entry.held == true)
        // Writes are refused from the moment a session ends, but who follows is said only after its hooks have run. When
        // that is another account, somebody has just signed in and is not asked to again.
        if (end == FavouriteOutcome.SignInRequired && withTimeoutOrNull(SUCCESSION) { readerOtherThan(writer) } is Reader.Someone) {
            end = FavouriteOutcome.Settled(false)
        }
        done.complete(end)
        if (end is FavouriteOutcome.Settled && lock.withLock { mine(id, entry) }) {
            if (end.saved) mutableSaves.tryEmit(id)
            if (held.isCompleted) held.await().update { it.copy(isFavorited = end.saved) }
        }
        held.cancel()
    }

    /** Whether [entry] is still the present reader's. Under [lock]. */
    private fun mine(id: Int, entry: Entry): Boolean {
        follow()
        return entries[id] === entry
    }

    /** The wish to send, or null when nothing is left to send; the entry is then at rest. */
    private fun next(id: Int, entry: Entry): Boolean? {
        val wish = entry.wish.takeIf { mine(id, entry) }
        if (wish != null && (wish != entry.held || entry.doubtful)) return wish
        rest(entry)
        return null
    }

    /** Takes the server's answer to [wish] in; null when a later wish is still to be sent. */
    private fun settle(id: Int, entry: Entry, wish: Boolean, answer: StapelResult<Boolean, ListingsError>): FavouriteOutcome? {
        if (!mine(id, entry)) return FavouriteOutcome.Settled(wish)
        entry.writtenAt = ++ticks
        val overtaken = entry.wish != wish
        return when (answer) {
            is StapelResult.Ok -> {
                entry.held = answer.value
                entry.doubtful = false
                if (overtaken) return null
                rest(entry)
                FavouriteOutcome.Settled(answer.value)
            }
            is StapelResult.Err -> {
                entry.doubtful = answer.error.reason == ListingsErrorReason.Network
                if (overtaken) return null
                rest(entry)
                if (answer.error.reason == ListingsErrorReason.SignInRequired) FavouriteOutcome.SignInRequired else FavouriteOutcome.Failed(answer.error)
            }
        }
    }

    private fun rest(entry: Entry) {
        entry.wish = null
        entry.writing = null
        publish()
    }

    /** Who reads, once the app knows. */
    internal suspend fun settledReader(): Reader = readerOtherThan(Reader.Unsettled)

    /** Who reads, once it is not [previous]. */
    internal suspend fun readerOtherThan(previous: Reader): Reader = sessions.map { it.reader() }.first { it != previous }

    /** The moment a read starts; handed to [learn] with its answer. */
    internal suspend fun readStarts(): Long = lock.withLock {
        follow()
        ++ticks
    }

    /** Takes in what a read that started at [since] says. A listing written since keeps its mark, and a wish stands over any answer. */
    internal suspend fun learn(said: Map<Int, Boolean?>, since: Long): Unit = lock.withLock {
        follow()
        if (since < forgottenAt) return@withLock
        for ((id, saved) in said) {
            if (saved == null) continue
            val entry = entries.getOrPut(id) { Entry() }
            if (entry.writtenAt > since) continue
            entry.held = saved
            entry.doubtful = false
        }
        publish()
    }

    /**
     * Asks the server which of [ids] the reader saved, for rows that do not say it (search hits). Listings
     * already known are not asked about; without a session nothing is asked.
     */
    public suspend fun recall(ids: List<Int>): StapelResult<Unit, ListingsError> = recall(ids.associateWith { null })

    /** [recall] for rows with what each says itself; those that can be believed ([rowsTrusted]) are not asked about. */
    internal suspend fun recall(rows: Map<Int, Boolean?>): StapelResult<Unit, ListingsError> {
        if (settledReader() == Reader.Nobody) return StapelResult.Ok(Unit)
        val asked = lock.withLock {
            follow()
            rows.keys.filter { id -> (rows[id] == null || !rowsTrusted.value) && entries[id].let { it?.held == null && it?.wish == null } }
        }
        for (batch in asked.chunked(BATCH)) {
            val since = readStarts()
            when (val answer = api.getListingsEngagement(batch.map { it.toString() })) {
                is StapelResult.Ok -> learn(answer.value.items.entries.mapNotNull { (id, row) -> id.toIntOrNull()?.let { it to row.isFavorited } }.toMap(), since)
                is StapelResult.Err -> return StapelResult.Err(ListingsError.of(answer.error))
            }
        }
        return StapelResult.Ok(Unit)
    }

    private var forgottenAt = 0L

    /** Forgets the previous reader when the session is another one. Under [lock]. */
    private fun follow() {
        val session = sessions.value
        account = session.account()
        val now = session.reader()
        if (now == reader) return
        if (reader != Reader.Unsettled) mutableRowsTrusted.value = false
        reader = now
        entries = HashMap()
        forgottenAt = ++ticks
        publish()
    }

    private fun publish() {
        mutable.value = buildMap { for ((id, e) in this@Favourites.entries) (e.wish ?: e.held)?.let { put(id, it) } }
    }

    private companion object {
        /** The most ids the server answers for in one call. */
        const val BATCH = 100

        /** How long a refused write waits to hear who the next reader is. */
        val SUCCESSION = 2.seconds
    }
}

/** A refusal that says the listing is saved already is the outcome that was asked for. */
private inline fun <T> StapelResult<T, StapelError>.saved(read: (T) -> Boolean): StapelResult<Boolean, ListingsError> = when (this) {
    is StapelResult.Ok -> StapelResult.Ok(read(value))
    is StapelResult.Err -> if (error.code.value == ALREADY_SAVED) StapelResult.Ok(true) else StapelResult.Err(ListingsError.of(error))
}

/** By its code: the contract does not declare this refusal for the operation, so it arrives untyped. */
private const val ALREADY_SAVED = "error.409.already_favorited"
