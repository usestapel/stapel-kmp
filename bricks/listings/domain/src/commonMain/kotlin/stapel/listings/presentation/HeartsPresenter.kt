package stapel.listings.presentation

import stapel.listings.StapelListings
import stapel.listings.error.ListingsError
import stapel.listings.favourite.FavouriteOutcome
import stapel.listings.model.ListingCard
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext

/**
 * State of [HeartsPresenter].
 *
 * @property marks what is known about saved listings, by id.
 * @property favouriteError why the last change was undone, until dismissed.
 */
public data class HeartsState(
    val marks: Map<Int, Boolean> = emptyMap(),
    val favouriteError: ListingsError? = null,
) {
    /** Whether [card] is drawn as saved. */
    public fun saved(card: ListingCard): Boolean = marks[card.id] ?: card.favourite ?: false
}

/** Intents of [HeartsPresenter]. */
public sealed interface HeartsIntent {
    /** Saves [card], or takes it out of the saved ones. */
    public data class Toggle(
        /** The listing. */
        val card: ListingCard,
    ) : HeartsIntent

    /** Asks which of [cards] are saved, where neither the card nor the app knows. */
    public data class Recall(
        /** The cards on screen. */
        val cards: List<ListingCard>,
    ) : HeartsIntent

    /** The reader has seen [HeartsState.favouriteError]. */
    public data object DismissFavouriteError : HeartsIntent
}

/** The hearts on the cards of a list the host reads itself: a search, a shelf, a seller's page. */
public class HeartsPresenter(
    private val listings: StapelListings,
    context: PresenterContext,
) : Presenter<HeartsState, HeartsIntent, FavouriteEffect>(HeartsState(listings.favourites.marks.value), context) {

    init {
        launch { listings.favourites.marks.collect { reduce { copy(marks = it) } } }
    }

    override suspend fun handle(intent: HeartsIntent) {
        when (intent) {
            is HeartsIntent.Toggle -> toggle(intent.card)
            // A heart that stays empty because this failed is still a working heart, so nothing is said.
            is HeartsIntent.Recall -> launch { listings.favourites.recall(intent.cards.filter { it.favourite == null }.map { it.id }) }
            HeartsIntent.DismissFavouriteError -> reduce { copy(favouriteError = null) }
        }
    }

    private fun toggle(card: ListingCard) {
        reduce { copy(favouriteError = null) }
        launch {
            when (val outcome = listings.favourites.toggle(card.id, card.favourite)) {
                is FavouriteOutcome.Settled -> Unit
                FavouriteOutcome.SignInRequired -> emit(FavouriteEffect.SignInRequired)
                is FavouriteOutcome.Failed -> reduce { copy(favouriteError = outcome.error) }
            }
        }
    }
}
