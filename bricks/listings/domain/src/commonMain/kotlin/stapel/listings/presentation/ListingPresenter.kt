package stapel.listings.presentation

import kotlinx.coroutines.flow.collectLatest
import stapel.listings.StapelListings
import stapel.listings.error.ListingsError
import stapel.listings.error.ListingsErrorReason
import stapel.listings.favourite.FavouriteOutcome
import stapel.listings.model.Listing
import stapel.listings.model.ListingAbsence
import stapel.listings.model.listingId
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.state.Resource

/**
 * State of [ListingPresenter].
 *
 * @property address the listing's id as the address spells it.
 * @property listing the listing, held or just read.
 * @property loading true until the first read settled.
 * @property refreshing a listing on screen is being read again.
 * @property absence why there is no listing here; null while there is one, or while that is not known.
 * @property error why the listing could not be read, or read again; a [listing] on screen stays.
 * @property favourite whether the reader saved it.
 * @property favouriteError why the last change of [favourite] was undone, until dismissed.
 */
public data class ListingState(
    val address: String,
    val listing: Listing? = null,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val absence: ListingAbsence? = null,
    val error: ListingsError? = null,
    val favourite: Boolean = false,
    val favouriteError: ListingsError? = null,
)

/** Intents of [ListingPresenter]. */
public sealed interface ListingIntent {
    /** Reads the listing again. */
    public data object Refresh : ListingIntent

    /** Saves the listing, or takes it out of the saved ones. */
    public data object ToggleFavourite : ListingIntent

    /** The reader has seen [ListingState.favouriteError]. */
    public data object DismissFavouriteError : ListingIntent
}

/** Effects of the presenters that change what is saved. */
public sealed interface FavouriteEffect {
    /** Nobody is signed in: the app opens its sign-in. */
    public data object SignInRequired : FavouriteEffect
}

/**
 * One listing by its address.
 *
 * @param address the id as the address spells it; anything that is not an id has no listing, and nothing is asked.
 */
public class ListingPresenter(
    private val listings: StapelListings,
    context: PresenterContext,
    address: String,
) : Presenter<ListingState, ListingIntent, FavouriteEffect>(ListingState(address), context) {
    private val id: Int? = listingId(address)

    init {
        if (id == null) {
            reduce { copy(loading = false, absence = ListingAbsence.Unknown) }
        } else {
            launch { listings.favourites.marks.collect { reduce { copy(favourite = it[id] ?: listing?.favourite ?: false) } } }
            observe(id)
        }
    }

    override suspend fun handle(intent: ListingIntent) {
        when (intent) {
            ListingIntent.Refresh -> refresh()
            ListingIntent.ToggleFavourite -> toggle()
            ListingIntent.DismissFavouriteError -> reduce { copy(favouriteError = null) }
        }
    }

    private suspend fun refresh() {
        if (id == null) return
        if (state.value.listing == null) {
            reduce { copy(loading = true, absence = null, error = null) }
            observe(id)
        } else {
            listings.listings.refresh(id)
        }
    }

    private fun toggle() {
        val listing = state.value.listing ?: return
        reduce { copy(favouriteError = null) }
        launch {
            when (val outcome = listings.favourites.toggle(listing.id, listing.favourite)) {
                is FavouriteOutcome.Settled -> Unit
                FavouriteOutcome.SignInRequired -> emit(FavouriteEffect.SignInRequired)
                is FavouriteOutcome.Failed -> reduce { copy(favouriteError = outcome.error) }
            }
        }
    }

    private fun observe(id: Int) {
        launch(OBSERVE) {
            listings.listings.listing(id).collectLatest { r ->
                when (r) {
                    // The reader changed, or nothing was read yet: what is on screen belongs to somebody else.
                    is Resource.Loading -> reduce { copy(listing = null, loading = true, refreshing = false, absence = null, error = null) }
                    is Resource.Ready -> show(id, r)
                    is Resource.Failed -> fail(id, ListingsError.of(r.error))
                }
            }
        }
    }

    private fun show(id: Int, r: Resource.Ready<Listing>) = reduce {
        copy(
            listing = r.data,
            loading = false,
            refreshing = r.freshness.refreshing,
            absence = null,
            error = r.freshness.refreshError?.let { ListingsError.of(it) },
            favourite = listings.favourites.marks.value[id] ?: r.data.favourite ?: false,
        )
    }

    /** A listing the server does not give is taken off the screen, and the reason is asked for once. */
    private suspend fun fail(id: Int, failure: ListingsError) {
        if (failure.reason != ListingsErrorReason.NotFound) {
            reduce { copy(loading = false, refreshing = false, error = failure) }
            return
        }
        reduce { copy(listing = null, loading = true, refreshing = false, error = null) }
        val absence = listings.listings.absence(id)
        reduce { copy(loading = false, absence = absence) }
    }

    private companion object {
        const val OBSERVE = "observe"
    }
}
