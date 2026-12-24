package stapel.listings.presentation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import stapel.listings.StapelListings
import stapel.listings.error.ListingsError
import stapel.listings.favourite.FavouriteOutcome
import stapel.listings.internal.Reader
import stapel.listings.internal.reader
import stapel.listings.model.ListingCard
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.paging.AppendStatus
import stapel.mvi.paging.PagingMachine
import stapel.mvi.paging.PagingState
import stapel.result.state.Resource
import stapel.result.state.map

/**
 * State of [FavouritesPresenter].
 *
 * @property rows the saved listings. One taken out leaves at once, and comes back when the server refuses it.
 * @property signInRequired nobody is signed in, so there is nothing to read.
 * @property favouriteError why the last removal was undone, until dismissed.
 */
public data class FavouritesState(
    val rows: PagingState<ListingCard> = PagingState(),
    val signInRequired: Boolean = false,
    val favouriteError: ListingsError? = null,
) {
    /** True when the reader has saved nothing: every page was read and nothing is left on them. */
    val empty: Boolean get() = rows.isEmpty && rows.append == AppendStatus.EndReached
}

/** Intents of [FavouritesPresenter]. */
public sealed interface FavouritesIntent {
    /** Reads the list again from its beginning, keeping the rows meanwhile. */
    public data object Refresh : FavouritesIntent

    /** Appends the next page. */
    public data object LoadMore : FavouritesIntent

    /** Reads again what failed: the first page, the refresh or the next page. */
    public data object Retry : FavouritesIntent

    /** Takes a listing out. */
    public data class Remove(
        /** The listing. */
        val id: Int,
    ) : FavouritesIntent

    /** The reader has seen [FavouritesState.favouriteError]. */
    public data object DismissFavouriteError : FavouritesIntent
}

/** The listings the reader saved. A listing saved anywhere else in the app appears here. */
public class FavouritesPresenter(
    private val listings: StapelListings,
    context: PresenterContext,
) : Presenter<FavouritesState, FavouritesIntent, FavouriteEffect>(FavouritesState(), context) {
    private val scope: CoroutineScope = context.scope
    private var pages = pages()

    private fun pages() = PagingMachine(scope, listings.clock, { card: ListingCard -> card.id }) { listings.listings.saved(it) }

    init {
        launch {
            listings.sessions.map { it.reader() }.distinctUntilChanged().collectLatest { reader ->
                reduce { FavouritesState(signInRequired = reader == Reader.Nobody) }
                if (reader is Reader.Someone) follow(pages().also { pages = it })
            }
        }
    }

    private suspend fun follow(machine: PagingMachine<ListingCard, ListingsError>): Unit = coroutineScope {
        machine.start()
        // A listing saved elsewhere is not on the pages read so far; one taken out and saved again is.
        launch { listings.favourites.saves.collect { id -> if (machine.state.value.items.none { it.id == id }) machine.refresh() } }
        combine(machine.state, listings.favourites.marks, ::Pair).collect { (read, marks) ->
            val left = read.copy(content = read.content.map { rows -> rows.filter { marks[it.id] != false } })
            reduce { copy(rows = left) }
            // Every row on the pages read so far was taken out: the next page takes their place.
            if (read.content is Resource.Ready && left.items.isEmpty()) machine.loadMore()
        }
    }

    override suspend fun handle(intent: FavouritesIntent) {
        when (intent) {
            FavouritesIntent.Refresh -> pages.refresh()
            FavouritesIntent.LoadMore -> pages.loadMore()
            FavouritesIntent.Retry -> pages.retry()
            is FavouritesIntent.Remove -> remove(intent.id)
            FavouritesIntent.DismissFavouriteError -> reduce { copy(favouriteError = null) }
        }
    }

    private fun remove(id: Int) {
        reduce { copy(favouriteError = null) }
        launch {
            when (val outcome = listings.favourites.set(id, saved = false)) {
                is FavouriteOutcome.Settled -> Unit
                FavouriteOutcome.SignInRequired -> emit(FavouriteEffect.SignInRequired)
                is FavouriteOutcome.Failed -> reduce { copy(favouriteError = outcome.error) }
            }
        }
    }
}
