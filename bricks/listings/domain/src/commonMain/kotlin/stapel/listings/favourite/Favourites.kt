package stapel.listings.favourite

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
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
import stapel.listings.internal.Successor
import stapel.listings.internal.account
import stapel.listings.internal.after
import stapel.listings.internal.known
import stapel.listings.internal.reader
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.Remediation
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.session.SessionConfig
import stapel.session.SessionState
import stapel.wire.CallAccount
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How saving or unsaving a listing ended. */
public sealed interface FavouriteOutcome {
    /** The server answered: it holds this for the reader who asked. */
    public data class Settled(
        /** Whether the listing is saved. */
        val saved: Boolean,
    ) : FavouriteOutcome

    /** Nobody is signed in: nothing was changed, the reader has to sign in first. */
    public data object SignInRequired : FavouriteOutcome

    /**
     * It could not be done, and what is shown went back to what the server last said. With the code [Favourites.ACCOUNT_CHANGED]
     * another account took over before the write was sent, so it was sent for neither; with [Favourites.SESSION_UNDETERMINED]
     * the app did not know who is signed in when it was pressed, or did not learn it in time, and it was saved for nobody.
     */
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
 * lose them. A write is sent as the account that asked for it or not at all: when the session ends first, it goes out
 * once the same account has signed in again, and is dropped with a word to the reader when anybody else follows. A
 * press made before the app knows who is signed in belongs to no account: once it is known, or is not known in time, the
 * press is dropped with a word of its own. When the session changes, everything known about the previous reader is forgotten.
 */
public class Favourites internal constructor(
    private val api: ListingsApi,
    private val sessions: StateFlow<SessionState>,
    private val scope: CoroutineScope,
    private val row: suspend (id: Int) -> BoundEntry<ListingDetail>,
) {
    /** What a reader wants: [saved] or not, asked for at [at] on [ticks]. */
    private class Wish(val saved: Boolean, val at: Long)

    /** What is known about one listing for the reader of [session]. */
    private class Entry(val session: SessionState) {
        /** What the server last said; null when it never did. */
        var held: Boolean? = null

        /** The reader's wish the server has not confirmed. */
        var wish: Wish? = null

        /** When the reader's last wish was asked for, on [ticks]; it stays when the wish is done with. */
        var wishedAt = 0L

        /** A write got no answer: the server may or may not have [held]. */
        var doubtful = false

        /** When [held] was last changed by a write, on [ticks]. */
        var writtenAt = 0L

        /** Completed when the running writes end; null when none run. */
        var writing: CompletableDeferred<FavouriteOutcome>? = null
    }

    private val lock = Mutex()

    /** The session [entries] belong to. */
    private var session: SessionState = sessions.value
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
    public suspend fun toggle(id: Int, shown: Boolean?): FavouriteOutcome {
        // For the same person signed in again before the press is taken in: what they saw is forgotten by then.
        val seen = marks.value[id] ?: shown.takeIf { rowsTrusted.value } ?: false
        return change(id, again = !seen) { !(it ?: shown.takeIf { rowsTrusted.value } ?: false) }
    }

    /** Saves ([saved]) or unsaves the listing [id] and returns when the server has settled it. */
    public suspend fun set(id: Int, saved: Boolean): FavouriteOutcome = change(id, again = saved) { saved }

    /** Takes a press in: what [next] makes of what is known, or [again] when the reader has signed in again since. */
    private suspend fun change(id: Int, again: Boolean, next: (Boolean?) -> Boolean): FavouriteOutcome {
        val asker = sessions.first { it.reader() != Reader.Unsettled }
        if (asker.reader() == Reader.Nobody) return FavouriteOutcome.SignInRequired
        return lock.withLock {
            follow()
            if (session.reader() == asker.reader()) ask(id, ++ticks, next) else askAfter(asker, id, ++ticks, again)
        }.await()
    }

    /** Records the wish made at [at], unless a later one is there, and has it sent. Under [lock]. */
    private fun ask(id: Int, at: Long, next: (Boolean?) -> Boolean): Deferred<FavouriteOutcome> {
        val entry = entries.getOrPut(id) { Entry(session) }
        if (at >= entry.wishedAt) {
            entry.wish = Wish(next(entry.wish?.saved ?: entry.held), at)
            entry.wishedAt = at
            publish()
        } else if (entry.writing == null) {
            return CompletableDeferred(FavouriteOutcome.Settled(entry.held == true))
        }
        return entry.writing ?: CompletableDeferred<FavouriteOutcome>().also { done ->
            entry.writing = done
            scope.launch { write(id, entry, done) }
        }
    }

    /** What becomes of a wish [asker] made and nobody sent, now that the session is another one. Under [lock]. */
    private fun askAfter(asker: SessionState, id: Int, at: Long, saved: Boolean): Deferred<FavouriteOutcome> = when (session.after(asker)) {
        Successor.Same -> ask(id, at) { saved }
        Successor.Nobody -> CompletableDeferred(FavouriteOutcome.SignInRequired)
        // Nobody was known behind the press: the account did not change, it was not known yet.
        Successor.Another -> CompletableDeferred(if (asker.known) failed(AccountChanged) else failed(SessionUndetermined))
    }

    /** Sends wishes until the server holds the last one, or refuses it. */
    private suspend fun write(id: Int, entry: Entry, done: CompletableDeferred<FavouriteOutcome>) {
        // The row held now, before anything is asked: by the answer the cache may be open for another account. An account
        // that is not known yet has no row to wait for.
        val held = scope.async(start = CoroutineStart.UNDISPATCHED) { row(id) }
        var outcome: FavouriteOutcome? = null
        var last: Wish? = null
        while (outcome == null) {
            var by: CallAccount? = null
            val wish = lock.withLock {
                next(id, entry).also {
                    if (it == null) outcome = if (entries[id] === entry) FavouriteOutcome.Settled(entry.held == true) else FavouriteOutcome.SignInRequired
                    by = session.account()
                }
            } ?: break
            last = wish
            // Another account may sign in from here on: the call stays the writer's. While nobody is known it is bound to a
            // session without a name, so it never goes out as whoever is found to be signed in meanwhile.
            val answer = withContext(by ?: CallAccount(null)) { if (wish.saved) api.listingsFavorite(id) else api.listingsUnfavorite(id) }
            outcome = lock.withLock {
                // Pressed off and on again meanwhile: this answer is the answer to the latest press that asks for the same.
                entry.wish?.takeIf { it.saved == wish.saved }?.let { last = it }
                settle(id, entry, wish, answer.saved { it.favorited })
            }
        }
        var end = outcome ?: FavouriteOutcome.Settled(entry.held == true)
        if (end == FavouriteOutcome.SignInRequired) end = askWhoFollows(id, entry, last)
        done.complete(end)
        if (end is FavouriteOutcome.Settled && lock.withLock { mine(id, entry) }) {
            if (end.saved) mutableSaves.tryEmit(id)
            if (held.isCompleted) held.await().update { it.copy(isFavorited = end.saved) }
        }
        held.cancel()
    }

    /**
     * What becomes of a wish that found no session of its reader. Writes are refused from the moment a session ends, but
     * who follows is said only after its hooks have run, so that is waited for: somebody who has just signed in is not
     * asked to again. When it is still not known by then who is there, that is what the reader is told.
     */
    private suspend fun askWhoFollows(id: Int, entry: Entry, last: Wish?): FavouriteOutcome {
        withTimeoutOrNull(SUCCESSION) { sessions.first { it.known && it.reader() != entry.session.reader() } }
            ?: return if (sessions.value.known) FavouriteOutcome.SignInRequired else failed(SessionUndetermined)
        return lock.withLock {
            follow()
            val wish = entry.wish ?: last
            when {
                wish == null -> null
                // The reader asked again after this wish and that was done with: an older wish is not sent in its place.
                wish.at < entry.wishedAt -> CompletableDeferred(FavouriteOutcome.Settled(entry.held == true))
                else -> askAfter(entry.session, id, wish.at, wish.saved)
            }
        }?.await() ?: FavouriteOutcome.SignInRequired
    }

    /** Whether [entry] is still the present reader's. Under [lock]. */
    private fun mine(id: Int, entry: Entry): Boolean {
        follow()
        return entries[id] === entry
    }

    /** The wish to send, or null when there is none for this reader; an entry with nothing left to send is then at rest. */
    private fun next(id: Int, entry: Entry): Wish? {
        if (!mine(id, entry)) return null
        val wish = entry.wish
        if (wish != null && (wish.saved != entry.held || entry.doubtful)) return wish
        rest(entry)
        return null
    }

    /**
     * Takes the server's answer to [wish] in; null when a later wish is still to be sent. The answer to a reader who is
     * gone is told as it is and changes nothing here; a wish of theirs that was not carried out asks for a sign-in.
     */
    private fun settle(id: Int, entry: Entry, wish: Wish, answer: StapelResult<Boolean, ListingsError>): FavouriteOutcome? {
        val overtaken = entry.wish?.saved != wish.saved
        if (!mine(id, entry)) return if (overtaken) FavouriteOutcome.SignInRequired else answer.outcome()
        entry.writtenAt = ++ticks
        when (answer) {
            is StapelResult.Ok -> {
                entry.held = answer.value
                entry.doubtful = false
            }
            is StapelResult.Err -> entry.doubtful = answer.error.reason == ListingsErrorReason.Network
        }
        if (overtaken) return null
        rest(entry)
        return answer.outcome()
    }

    private fun StapelResult<Boolean, ListingsError>.outcome(): FavouriteOutcome = when (this) {
        is StapelResult.Ok -> FavouriteOutcome.Settled(value)
        is StapelResult.Err -> if (error.reason == ListingsErrorReason.SignInRequired) FavouriteOutcome.SignInRequired else FavouriteOutcome.Failed(error)
    }

    private fun failed(why: StapelError): FavouriteOutcome = FavouriteOutcome.Failed(ListingsError.of(why))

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
            val entry = entries.getOrPut(id) { Entry(session) }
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
        val before = session.reader()
        session = sessions.value
        if (session.reader() == before) return
        if (before != Reader.Unsettled) mutableRowsTrusted.value = false
        entries = HashMap()
        forgottenAt = ++ticks
        publish()
    }

    private fun publish() {
        mutable.value = buildMap { for ((id, e) in this@Favourites.entries) (e.wish?.saved ?: e.held)?.let { put(id, it) } }
    }

    /** Holder of [ACCOUNT_CHANGED] and [SESSION_UNDETERMINED]. */
    public companion object {
        /** The code of a [FavouriteOutcome.Failed] whose reader was followed by another account before the write was sent. */
        public const val ACCOUNT_CHANGED: String = "stapel.listings.account_changed"

        /** The code of a [FavouriteOutcome.Failed] whose reader the app did not know: when it was pressed, or in time to save it. */
        public const val SESSION_UNDETERMINED: String = "stapel.listings.session_undetermined"

        /** The most ids the server answers for in one call. */
        private const val BATCH = 100

        /**
         * How long a refused write waits to hear who the next reader is. Between two accounts the session runs the hooks
         * of the one that ends and then those of the one that starts, each round under a budget of its own; a second is
         * for storing the session. An app's own budget is not known here: this is the default one.
         */
        private val SUCCESSION: Duration = SessionConfig().logoutHookTimeout * 2 + 1.seconds
    }
}

/** Another account took over before the write was sent: nobody was asked, and the reader may press again. */
private data object AccountChanged : StapelError {
    override val code: ErrorCode = ErrorCode(Favourites.ACCOUNT_CHANGED)
    override val status: Int? get() = null
    override val params: ErrorParams = ErrorParams(emptyMap())
    override val remediation: Remediation get() = Remediation.Retry
    override val envelope: ErrorEnvelope? get() = null
}

/** The app did not know who is signed in: it was saved for nobody, and the reader may press again. */
private data object SessionUndetermined : StapelError {
    override val code: ErrorCode = ErrorCode(Favourites.SESSION_UNDETERMINED)
    override val status: Int? get() = null
    override val params: ErrorParams = ErrorParams(emptyMap())
    override val remediation: Remediation get() = Remediation.Retry
    override val envelope: ErrorEnvelope? get() = null
}

/** A refusal that says the listing is saved already is the outcome that was asked for. */
private inline fun <T> StapelResult<T, StapelError>.saved(read: (T) -> Boolean): StapelResult<Boolean, ListingsError> = when (this) {
    is StapelResult.Ok -> StapelResult.Ok(read(value))
    is StapelResult.Err -> if (error.code.value == ALREADY_SAVED) StapelResult.Ok(true) else StapelResult.Err(ListingsError.of(error))
}

/** By its code: the contract does not declare this refusal for the operation, so it arrives untyped. */
private const val ALREADY_SAVED = "error.409.already_favorited"
