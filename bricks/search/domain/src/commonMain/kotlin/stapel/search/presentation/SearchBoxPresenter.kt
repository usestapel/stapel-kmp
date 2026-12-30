package stapel.search.presentation

import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.search.StapelSearch
import stapel.search.internal.cutTo
import stapel.search.internal.entering
import stapel.search.internal.offers
import stapel.search.internal.worthOffering
import stapel.search.model.SearchQuery
import stapel.search.model.SearchSuggestions
import stapel.search.model.SuggestedCategory

/**
 * State of [SearchBoxPresenter].
 *
 * @property input what stands in the field.
 * @property inputEdition goes up whenever [input] was set by anything but typing.
 * @property suggestions what to offer for [input].
 */
public data class SearchBoxState(
    val input: String = "",
    val inputEdition: Int = 0,
    val suggestions: SearchSuggestions = SearchSuggestions(),
)

/** Intents of [SearchBoxPresenter]. */
public sealed interface SearchBoxIntent {
    /** The text in the field changed. */
    public data class Type(
        /** The whole text. */
        val text: String,
    ) : SearchBoxIntent

    /** Searches for [text]; null for what is typed. */
    public data class Submit(
        /** The text, null for the field's. */
        val text: String? = null,
    ) : SearchBoxIntent

    /** Goes to a suggested category. */
    public data class Enter(
        /** The suggestion. */
        val category: SuggestedCategory,
    ) : SearchBoxIntent

    /** Stops offering suggestions for what is typed; typing on brings new ones. */
    public data object HideSuggestions : SearchBoxIntent
}

/** Effects of [SearchBoxPresenter]. */
public sealed interface SearchBoxEffect {
    /** Show the results of [query]. */
    public data class Search(
        /** The search. */
        val query: SearchQuery,
    ) : SearchBoxEffect
}

/**
 * A search field on a page without results: it offers suggestions while a person types and hands over the search they
 * decide on. It reads no results itself. The field is empty again afterwards.
 *
 * @param within the search the text is added to: its document type, language, category.
 * @param input what stands in the field at first.
 */
public class SearchBoxPresenter(
    private val search: StapelSearch,
    context: PresenterContext,
    private val within: SearchQuery = SearchQuery(),
    input: String = "",
) : Presenter<SearchBoxState, SearchBoxIntent, SearchBoxEffect>(SearchBoxState(input = input), context) {

    override suspend fun handle(intent: SearchBoxIntent) {
        when (intent) {
            is SearchBoxIntent.Type -> type(intent.text.cutTo(SearchQuery.MAX_TEXT))
            is SearchBoxIntent.Submit -> go(within.withText(intent.text ?: state.value.input))
            is SearchBoxIntent.Enter -> go(within.entering(intent.category))
            SearchBoxIntent.HideSuggestions -> hide()
        }
    }

    private fun type(text: String) {
        if (text == state.value.input) return
        reduce { copy(input = text) }
        launch(SUGGEST) {
            val offers = if (worthOffering(text)) search.offers(text, within) else SearchSuggestions()
            reduce { copy(suggestions = offers) }
        }
    }

    private fun hide() {
        launch(SUGGEST) {}
        reduce { copy(suggestions = SearchSuggestions()) }
    }

    private fun go(query: SearchQuery) {
        launch(SUGGEST) {}
        reduce { SearchBoxState(inputEdition = inputEdition + 1) }
        emit(SearchBoxEffect.Search(query))
    }

    private companion object {
        const val SUGGEST = "suggest"
    }
}
