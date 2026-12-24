package stapel.listings.presentation

import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import stapel.listings.StapelListings
import stapel.listings.error.ListingsError
import stapel.listings.favourite.FavouriteOutcome
import stapel.listings.internal.Reader
import stapel.listings.internal.reader
import stapel.listings.model.ListingCard
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext

/**
 * State of [HeartsPresenter].
 *
 * @property marks what is known about saved listings, by id.
 * @property favouriteError why the last change was undone, until dismissed.
 * @property rowsTrusted whether a card's own word counts where [marks] is silent; not once the reader has changed, for
 *   the card may have been read for the previous one ([stapel.listings.favourite.Favourites.rowsTrusted]).
 */
public data class HeartsState(
    val marks: Map<Int, Boolean> = emptyMap(),
    val favouriteError: ListingsError? = null,
    val rowsTrusted: Boolean = true,
) {
    /** Whether [card] is drawn as saved. */
    public fun saved(card: ListingCard): Boolean = marks[card.id] ?: card.favourite.takeIf { rowsTrusted } ?: false
}

/** Intents of [HeartsPresenter]. */
public sealed interface HeartsIntent {
    /** Saves [card], or takes it out of the saved ones. */
    public data class Toggle(
        /** The listing. */
        val card: ListingCard,
    ) : HeartsIntent

    /** Asks which of [cards] are saved, where neither the card nor the app knows; asked again when the reader changes. */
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
) : Presenter<HeartsState, HeartsIntent, FavouriteEffect>(HeartsState(listings.favourites.marks.value, rowsTrusted = listings.favourites.rowsTrusted.value), context) {
    private var cards: List<ListingCard> = emptyList()

    init {
        launch {
            combine(listings.favourites.marks, listings.favourites.rowsTrusted, ::Pair).collect { (marks, trusted) ->
                reduce { copy(marks = marks, rowsTrusted = trusted) }
            }
        }
        // What was known is forgotten with the reader: the cards on screen are asked about again for the next one.
        launch { listings.sessions.map { it.reader() }.filter { it != Reader.Unsettled }.distinctUntilChanged().drop(1).collect { recall() } }
    }

    override suspend fun handle(intent: HeartsIntent) {
        when (intent) {
            is HeartsIntent.Toggle -> toggle(intent.card)
            // A heart that stays empty because this failed is still a working heart, so nothing is said.
            is HeartsIntent.Recall -> {
                cards = intent.cards
                recall()
            }
            HeartsIntent.DismissFavouriteError -> reduce { copy(favouriteError = null) }
        }
    }

    private fun recall() {
        val asked = cards
        launch { listings.favourites.recall(asked.associate { it.id to it.favourite }) }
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
