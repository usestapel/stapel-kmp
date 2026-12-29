@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.search

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.search.model.SearchQuery
import stapel.search.model.SearchSuggestions
import stapel.search.model.SuggestedCategory
import stapel.search.presentation.SearchBoxEffect
import stapel.search.presentation.SearchBoxIntent
import stapel.search.presentation.SearchBoxPresenter
import stapel.search.presentation.SearchBoxState
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

class SearchBoxPresenterTest {
    private fun TestScope.effects(p: SearchBoxPresenter) = mutableListOf<SearchBoxEffect>().also { seen -> backgroundScope.launch { p.effects.toList(seen) } }

    @Test
    fun typingOffersSuggestionsAndSearchesForNothing() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.SUGGEST) { FakeAnswer.Value(suggestions("lamp shade")) }
        val p = SearchBoxPresenter(f.search, f.context)
        p.dispatch(SearchBoxIntent.Type("la"))
        advanceTimeBy(1000.milliseconds)
        assertEquals(0, f.fake.calls.size, "two letters match nearly everything")
        p.dispatch(SearchBoxIntent.Type("lam"))
        p.dispatch(SearchBoxIntent.Type("lamp"))
        advanceTimeBy(1000.milliseconds)
        assertEquals(listOf("lamp shade"), p.state.value.suggestions.terms)
        assertEquals(listOf(Ops.SUGGEST), f.fake.calls.map { it.first })
        p.dispatch(SearchBoxIntent.HideSuggestions)
        runCurrent()
        assertEquals(SearchBoxState(input = "lamp"), p.state.value)
    }

    @Test
    fun aSubmitHandsTheSearchOverAndEmptiesTheField() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.SUGGEST) { FakeAnswer.Value(suggestions("late")) }
        val p = SearchBoxPresenter(f.search, f.context, SearchQuery(category = "3/7", language = "en"))
        val seen = effects(p)
        p.dispatch(SearchBoxIntent.Type(" lamp "))
        p.dispatch(SearchBoxIntent.Submit())
        advanceTimeBy(1000.milliseconds)
        assertEquals(SearchBoxState(inputEdition = 1), p.state.value, "no offers for what was already searched for")
        p.dispatch(SearchBoxIntent.Submit("lamp shade"))
        p.dispatch(SearchBoxIntent.Enter(SuggestedCategory(9, "Lamps", listOf("Garden", "Lamps"), "2/9", "", 21)))
        runCurrent()
        assertEquals(
            listOf(
                SearchQuery(text = "lamp", category = "3/7", language = "en"), SearchQuery(text = "lamp shade", category = "3/7", language = "en"),
                SearchQuery(category = "2/9", language = "en"),
            ),
            seen.map { (it as SearchBoxEffect.Search).query },
        )
    }

    @Test
    fun suggestionsThatCannotBeReadAreNotOffered() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.SUGGEST) { refusal("error.500.internal", 500) }
        val p = SearchBoxPresenter(f.search, f.context)
        p.dispatch(SearchBoxIntent.Type("lamp"))
        advanceTimeBy(1000.milliseconds)
        assertEquals(SearchSuggestions(), p.state.value.suggestions)
    }
}
