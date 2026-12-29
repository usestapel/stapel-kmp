package stapel.listings.presentation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import stapel.listings.StapelListings
import stapel.listings.error.ListingsError
import stapel.listings.internal.known
import stapel.listings.internal.member
import stapel.listings.model.ListingStatus
import stapel.listings.seller.MyCounters
import stapel.listings.seller.MyListing
import stapel.listings.seller.MyListingsTab
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.paging.PagingMachine
import stapel.mvi.paging.PagingState
import stapel.result.StapelResult
import stapel.wire.CallAccount
import kotlin.coroutines.EmptyCoroutineContext

/**
 * State of [MyListingsPresenter].
 *
 * @property signInRequired only a member has listings: nobody is signed in, or a guest is.
 * @property tab the tab on screen.
 * @property counters how many listings each tab holds; null until read.
 * @property countersFailed the numbers could not be read; the tabs work without them.
 * @property rows the listings of [tab].
 * @property busy the listings something is being done to.
 * @property errors why the last thing done to a listing failed, until dismissed.
 * @property deleting the listing whose deletion waits for the seller's word.
 */
public data class MyListingsState(
    val signInRequired: Boolean = false,
    val tab: MyListingsTab = MyListingsTab.Active,
    val counters: MyCounters? = null,
    val countersFailed: Boolean = false,
    val rows: PagingState<MyListing> = PagingState(),
    val busy: Set<Int> = emptySet(),
    val errors: Map<Int, ListingsError> = emptyMap(),
    val deleting: MyListing? = null,
) {
    /** The number to show on [tab]: never below the rows on screen; null while unknown. */
    public fun count(tab: MyListingsTab): Int? = counters?.of(tab)?.let { if (tab == this.tab) maxOf(it, rows.items.size) else it }

    /** The removed listings have a tab only when there are some, or when it is the one on screen. */
    val removedShown: Boolean get() = tab == MyListingsTab.Removed || (counters?.removed ?: 0) > 0
}

/** Intents of [MyListingsPresenter]. */
public sealed interface MyListingsIntent {
    /**
     * Shows another tab.
     *
     * @property tab the tab.
     */
    public data class Select(val tab: MyListingsTab) : MyListingsIntent

    /** Reads the tab and the numbers again, keeping the rows meanwhile. */
    public data object Refresh : MyListingsIntent

    /** Appends the next page. */
    public data object LoadMore : MyListingsIntent

    /** Reads again what failed. */
    public data object Retry : MyListingsIntent

    /**
     * Moves a listing: takes it off the board, puts it back, marks it sold, archives it.
     *
     * @property id the listing.
     * @property to where to.
     */
    public data class Move(val id: Int, val to: ListingStatus) : MyListingsIntent

    /**
     * Asks the seller whether to delete a listing.
     *
     * @property listing the listing.
     */
    public data class AskDelete(val listing: MyListing) : MyListingsIntent

    /** The seller said yes: deletes [MyListingsState.deleting]. */
    public data object ConfirmDelete : MyListingsIntent

    /** The seller said no. */
    public data object CancelDelete : MyListingsIntent

    /**
     * The seller has seen the error of a listing.
     *
     * @property id the listing.
     */
    public data class DismissError(val id: Int) : MyListingsIntent
}

/**
 * The seller's own listings, tab by tab, and what may be done to each. Nothing is shown as done before the server
 * said so: after a move the tab and the numbers are read again. A move or a deletion asked for twice is done once.
 */
public class MyListingsPresenter(
    private val listings: StapelListings,
    context: PresenterContext,
) : Presenter<MyListingsState, MyListingsIntent, Nothing>(MyListingsState(), context) {
    private val scope: CoroutineScope = context.scope
    private var maker: CallAccount? = null
    private var pages = pages(MyListingsTab.Active)

    private fun pages(tab: MyListingsTab) =
        PagingMachine(scope, listings.clock, { row: MyListing -> row.id }) { cursor -> asMaker { listings.seller.mine(tab, cursor) } }

    init {
        launch(READER) {
            listings.sessions.filter { it.known }.map { it.member() }.distinctUntilChanged().collectLatest { member ->
                reduce { MyListingsState(tab = tab, signInRequired = member == null) }
                if (member != null) {
                    maker = CallAccount(member.id)
                    val tab = state.value.tab
                    launch(ROWS) { show(tab) }
                } else {
                    maker = null
                    launch(ROWS) {}
                }
            }
        }
    }

    override suspend fun handle(intent: MyListingsIntent) {
        when (intent) {
            is MyListingsIntent.Select -> if (intent.tab != state.value.tab && !state.value.signInRequired) {
                reduce { copy(tab = intent.tab, rows = PagingState()) }
                launch(ROWS) { show(intent.tab) }
            }
            MyListingsIntent.Refresh -> {
                pages.refresh()
                count()
            }
            MyListingsIntent.LoadMore -> pages.loadMore()
            MyListingsIntent.Retry -> {
                pages.retry()
                if (state.value.countersFailed) count()
            }
            // Only what the row on screen offers: the server's moves for it, of those the app offers.
            is MyListingsIntent.Move -> if (row(intent.id)?.moves?.contains(intent.to) == true) act(intent.id) { listings.seller.move(intent.id, intent.to) }
            is MyListingsIntent.AskDelete -> row(intent.listing.id)?.takeIf { it.deletable }?.let { row -> reduce { copy(deleting = row) } }
            MyListingsIntent.CancelDelete -> reduce { copy(deleting = null) }
            MyListingsIntent.ConfirmDelete -> state.value.deleting?.let { row ->
                reduce { copy(deleting = null) }
                act(row.id) { listings.seller.delete(row.id) }
            }
            is MyListingsIntent.DismissError -> reduce { copy(errors = errors - intent.id) }
        }
    }

    private fun row(id: Int): MyListing? = state.value.rows.items.firstOrNull { it.id == id }

    /** Follows the pages of [tab] until another tab, or another reader, takes over. */
    private suspend fun show(tab: MyListingsTab): Unit = coroutineScope {
        val machine = pages(tab).also { pages = it }
        machine.start()
        count()
        machine.state.collect { rows -> reduce { if (this.tab == tab) copy(rows = rows) else this } }
    }

    private fun count() {
        launch(COUNT) {
            when (val answer = asMaker { listings.seller.counters() }) {
                is StapelResult.Ok -> reduce { copy(counters = answer.value, countersFailed = false) }
                is StapelResult.Err -> reduce { copy(countersFailed = true) }
            }
        }
    }

    /** One thing at a time per listing; a second press while the first is on its way does nothing. */
    private fun act(id: Int, action: suspend () -> StapelResult<*, ListingsError>) {
        if (id in state.value.busy) return
        reduce { copy(busy = busy + id, errors = errors - id) }
        launch {
            when (val answer = asMaker { action() }) {
                is StapelResult.Ok -> {
                    reduce { copy(busy = busy - id) }
                    pages.refresh()
                    count()
                }
                is StapelResult.Err -> reduce { copy(busy = busy - id, errors = errors + (id to answer.error)) }
            }
        }
    }

    private suspend fun <T> asMaker(block: suspend () -> T): T = withContext(maker ?: EmptyCoroutineContext) { block() }

    private companion object {
        const val READER = "reader"
        const val ROWS = "rows"
        const val COUNT = "count"
    }
}
