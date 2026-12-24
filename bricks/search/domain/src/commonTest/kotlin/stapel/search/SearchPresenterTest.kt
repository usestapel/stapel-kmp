@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.search

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.mvi.paging.AppendStatus
import stapel.result.state.Resource
import stapel.search.api.model.CategoryResolved
import stapel.search.error.SearchError
import stapel.search.error.SearchErrorReason
import stapel.search.facet.ActiveFilter
import stapel.search.model.HitCount
import stapel.search.model.SearchArea
import stapel.search.model.SearchCategory
import stapel.search.model.SearchCursor
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchSuggestions
import stapel.search.model.SuggestedCategory
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchPresenter
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class SearchPresenterTest {
    private fun SearchPresenter.ids() = state.value.results.items.map { it.id }

    @Test
    fun aSearchIsReadPageByPageToItsEnd() = runTest {
        val f = Fixture(this)
        f.onQuery { if (it.param("anchor") == "p2") answer("c", "b", count = 3) else answer("a", "b", next = "p2", count = 3) }
        val p = SearchPresenter(f.search, f.context, SearchQuery(text = "lamp"))
        runCurrent()
        assertEquals(listOf("a", "b"), p.ids())
        assertEquals(HitCount.Exact(3), p.state.value.count)
        assertEquals("relevance", p.state.value.sort)
        p.dispatch(SearchIntent.LoadMore)
        p.dispatch(SearchIntent.LoadMore)
        runCurrent()
        assertEquals(listOf("a", "b", "c"), p.ids())
        assertEquals(AppendStatus.EndReached, p.state.value.results.append)
        p.dispatch(SearchIntent.LoadMore)
        runCurrent()
        assertEquals(2, f.queries.size)
        assertEquals("next", f.queries[1].param("direction"))
        assertEquals("lamp", f.queries[1].param("q"))
    }

    @Test
    fun aSlowAnswerToAnEarlierSearchNeverReplacesALaterOne() = runTest {
        val f = Fixture(this)
        f.onQuery { answer(it.param("q")!!, count = it.param("q")!!.length) }
        val slow = f.transport.hold { it.param("q") == "slow" }
        val p = SearchPresenter(f.search, f.context, SearchQuery(text = "slow"))
        runCurrent()
        p.dispatch(SearchIntent.Open(SearchQuery(text = "later")))
        runCurrent()
        assertEquals(listOf("later"), p.ids())
        slow.complete(Unit)
        runCurrent()
        assertEquals(listOf("later"), p.ids())
        assertEquals(HitCount.Exact(5), p.state.value.count)
        assertEquals("later", p.state.value.answered?.text)
    }

    @Test
    fun aLateNextPageOfAnEarlierSearchIsDropped() = runTest {
        val f = Fixture(this)
        f.onQuery { if (it.param("anchor") != null) answer("old-2") else answer(it.param("q")!!, next = "p2") }
        val slow = f.transport.hold { it.param("anchor") != null }
        val p = SearchPresenter(f.search, f.context, SearchQuery(text = "old"))
        runCurrent()
        p.dispatch(SearchIntent.LoadMore)
        runCurrent()
        p.dispatch(SearchIntent.Open(SearchQuery(text = "new")))
        runCurrent()
        slow.complete(Unit)
        runCurrent()
        assertEquals(listOf("new"), p.ids())
        assertEquals(AppendStatus.Idle, p.state.value.results.append)
    }

    @Test
    fun aFailedNextPageKeepsTheRowsAndIsAskedAgain() = runTest {
        val f = Fixture(this)
        var broken = true
        f.fake.on(Ops.QUERY) {
            if (it.param("anchor") == null) FakeAnswer.Value(answer("a", next = "p2")) else if (broken) refusal("error.503.search_backend_unavailable", 503) else FakeAnswer.Value(answer("b"))
        }
        val p = SearchPresenter(f.search, f.context, SearchQuery())
        runCurrent()
        p.dispatch(SearchIntent.LoadMore)
        runCurrent()
        assertEquals(listOf("a"), p.ids())
        val failed = assertIs<AppendStatus.Failed>(p.state.value.results.append)
        assertEquals(SearchErrorReason.Unavailable, assertIs<SearchError>(failed.error).reason)
        broken = false
        p.dispatch(SearchIntent.Retry)
        runCurrent()
        assertEquals(listOf("a", "b"), p.ids())
    }

    @Test
    fun aFailedRefreshKeepsTheRowsAndAFailedNewSearchDoesNot() = runTest {
        val f = Fixture(this)
        f.onQuery { answer("a") }
        val p = SearchPresenter(f.search, f.context, SearchQuery())
        runCurrent()
        f.fake.on(Ops.QUERY) { refusal("error.503.search_backend_unavailable", 503) }
        p.dispatch(SearchIntent.Refresh)
        runCurrent()
        assertEquals(listOf("a"), p.ids())
        assertNotNull(assertIs<Resource.Ready<*>>(p.state.value.results.content).freshness.refreshError)
        p.dispatch(SearchIntent.Open(SearchQuery(text = "other")))
        runCurrent()
        assertIs<Resource.Failed>(p.state.value.results.content)
        f.onQuery { answer("b") }
        p.dispatch(SearchIntent.Retry)
        runCurrent()
        assertEquals(listOf("b"), p.ids())
        assertEquals("other", p.state.value.answered?.text)
    }

    @Test
    fun theRowsOfThePreviousSearchStayMarkedWhileTheNextIsRead() = runTest {
        val f = Fixture(this)
        f.onQuery { answer(it.param("q")!!) }
        val slow = f.transport.hold { it.param("q") == "two" }
        val p = SearchPresenter(f.search, f.context, SearchQuery(text = "one"))
        runCurrent()
        p.dispatch(SearchIntent.Open(SearchQuery(text = "two")))
        runCurrent()
        assertEquals(listOf("one"), p.ids())
        assertTrue(p.state.value.outdated)
        assertTrue(assertIs<Resource.Ready<*>>(p.state.value.results.content).freshness.refreshing)
        slow.complete(Unit)
        runCurrent()
        assertEquals(listOf("two"), p.ids())
        assertEquals(false, p.state.value.outdated)
    }

    @Test
    fun anEmptyAnswerIsEmptyAndAnUnknownCountIsNotZero() = runTest {
        val f = Fixture(this)
        f.onQuery { answer(count = null) }
        val p = SearchPresenter(f.search, f.context, SearchQuery())
        assertEquals(false, p.state.value.results.isEmpty)
        runCurrent()
        assertTrue(p.state.value.results.isEmpty)
        assertEquals(HitCount.Unknown, p.state.value.count)
        f.onQuery { answer("a", count = 1000, atLeast = true) }
        p.dispatch(SearchIntent.Refresh)
        runCurrent()
        assertEquals(HitCount.AtLeast(1000), p.state.value.count)
    }

    @Test
    fun typingIsSearchedForOnceItPauses() = runTest {
        val f = Fixture(this)
        f.onQuery { answer("a") }
        f.fake.on(Ops.SUGGEST) { FakeAnswer.Value(suggestions("lamp shade")) }
        val p = SearchPresenter(f.search, f.context, SearchQuery())
        runCurrent()
        for (text in listOf("l", "la", "lam", "lamp ")) {
            p.dispatch(SearchIntent.Type(text))
            advanceTimeBy(100.milliseconds)
        }
        assertEquals(1, f.queries.size)
        advanceTimeBy(60.milliseconds)
        assertEquals(listOf("lamp shade"), p.state.value.suggestions.terms)
        advanceTimeBy(300.milliseconds)
        assertEquals(listOf(null, "lamp"), f.queries.map { it.param("q") })
        assertEquals("lamp ", p.state.value.input)
        assertEquals(1, f.fake.calls.count { it.first == Ops.SUGGEST })
        p.dispatch(SearchIntent.Type("la"))
        runCurrent()
        assertEquals(SearchSuggestions(), p.state.value.suggestions)
    }

    @Test
    fun submittingSearchesAtOnceAndOnlyOnce() = runTest {
        val f = Fixture(this)
        f.onQuery { answer("a") }
        f.fake.on(Ops.SUGGEST) { FakeAnswer.Value(suggestions("x")) }
        val p = SearchPresenter(f.search, f.context, SearchQuery())
        p.dispatch(SearchIntent.Type("lamp"))
        p.dispatch(SearchIntent.Submit())
        runCurrent()
        assertEquals("lamp", f.queries.last().param("q"))
        val sent = f.queries.size
        advanceTimeBy(1000.milliseconds)
        assertEquals(sent, f.queries.size)
        assertTrue(p.state.value.suggestions.isEmpty)
    }

    @Test
    fun onlyWhatIsNotTypedIsHandedToTheField() = runTest {
        val f = Fixture(this)
        f.onQuery { answer("a") }
        f.fake.on(Ops.SUGGEST) { FakeAnswer.Value(suggestions("lamp shade")) }
        val p = SearchPresenter(f.search, f.context, SearchQuery())
        p.dispatch(SearchIntent.Type("lamp"))
        advanceTimeBy(1000.milliseconds)
        assertEquals(0, p.state.value.inputEdition)
        assertEquals(listOf("lamp shade"), p.state.value.suggestions.terms)
        p.dispatch(SearchIntent.HideSuggestions)
        runCurrent()
        assertTrue(p.state.value.suggestions.isEmpty)
        p.dispatch(SearchIntent.Submit("lamp shade"))
        runCurrent()
        assertEquals("lamp shade" to 1, p.state.value.input to p.state.value.inputEdition)
        p.dispatch(SearchIntent.Open(SearchQuery(text = "chair")))
        runCurrent()
        assertEquals("chair" to 2, p.state.value.input to p.state.value.inputEdition)
    }

    @Test
    fun aSuggestedCategoryIsFollowedWithTheSearchItWasCountedFor() = runTest {
        val f = Fixture(this)
        f.onQuery { answer("a") }
        val before = SearchQuery(
            type = "article", text = "lam", category = "9", filters = mapOf("a" to listOf("1")), ranges = mapOf("price" to SearchRange("1", "2")),
            sort = "newest", area = SearchArea.Around(1.0, 2.0), owner = "seller", language = "en",
        )
        val p = SearchPresenter(f.search, f.context, before)
        p.dispatch(SearchIntent.Enter(SuggestedCategory(7, "Lamps", listOf("Home", "Lamps"), "3/7", text = "", count = 4)))
        runCurrent()
        assertEquals(SearchQuery(type = "article", category = "3/7", language = "en"), p.state.value.query)
        assertEquals("", p.state.value.input)
        assertEquals(setOf("type", "category", "lang", "limit"), f.queries.last().query.filter { it.second != null }.map { it.first }.toSet())
    }

    @Test
    fun aStalePositionStartsTheSearchOver() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.QUERY) { if (it.param("anchor") != null) refusal("error.400.search_bad_cursor") else FakeAnswer.Value(answer("a")) }
        val p = SearchPresenter(f.search, f.context, SearchQuery(cursor = SearchCursor("gone")))
        runCurrent()
        assertEquals(listOf("a"), p.ids())
        assertEquals(listOf("gone", null), f.queries.map { it.param("anchor") })
    }

    @Test
    fun theSearchOnScreenIsNotReadAgain() = runTest {
        val f = Fixture(this)
        f.onQuery { answer("a") }
        val p = SearchPresenter(f.search, f.context)
        runCurrent()
        assertEquals(0, f.queries.size)
        p.dispatch(SearchIntent.Open(SearchQuery(text = "x")))
        p.dispatch(SearchIntent.Open(SearchQuery(text = "x")))
        runCurrent()
        assertEquals(1, f.queries.size)
    }

    @Test
    fun aNarrowingComesOffAndTheSortIsSent() = runTest {
        val f = Fixture(this)
        f.onQuery { answer("a", facets = mapOf("size" to mapOf("s" to 1)), labels = mapOf("size" to labels("Size", mapOf("s" to "Small")))) }
        val p = SearchPresenter(f.search, f.context, SearchQuery(filters = mapOf("size" to listOf("s", "m"))))
        runCurrent()
        val chip = assertIs<ActiveFilter.Value>(p.state.value.active.first())
        assertEquals("Small", chip.label.text)
        p.dispatch(SearchIntent.Remove(chip))
        p.dispatch(SearchIntent.Sort("newest"))
        runCurrent()
        assertEquals(listOf("m"), f.queries.last().query.filter { it.first == "f.size" }.map { it.second })
        assertEquals("newest", f.queries.last().param("sort"))
        p.dispatch(SearchIntent.ClearFilters)
        runCurrent()
        assertEquals(SearchQuery(sort = "newest"), p.state.value.query)
    }

    @Test
    fun whatIsTypedIsPartOfTheComposedSearchAtOnce() = runTest {
        val f = Fixture(this)
        f.onQuery { answer("a") }
        val p = SearchPresenter(f.search, f.context, SearchQuery(text = "lamp", category = "3"))
        runCurrent()
        assertEquals(p.state.value.query, p.state.value.composed)
        p.dispatch(SearchIntent.Type("bench "))
        runCurrent()
        assertEquals("lamp", p.state.value.query?.text)
        assertEquals(SearchQuery(text = "bench", category = "3"), p.state.value.composed)
    }

    @Test
    fun aPositionLostWhilePagingStartsTheSearchOver() = runTest {
        val f = Fixture(this)
        var stamp = "old"
        f.fake.on(Ops.QUERY) {
            when (it.param("anchor")) {
                null, "middle" -> FakeAnswer.Value(answer("$stamp-1", next = "$stamp-p2"))
                "new-p2" -> FakeAnswer.Value(answer("new-2"))
                else -> refusal("error.400.search_bad_cursor")
            }
        }
        val p = SearchPresenter(f.search, f.context, SearchQuery(text = "x", cursor = SearchCursor("middle")))
        runCurrent()
        stamp = "new"
        p.dispatch(SearchIntent.LoadMore)
        runCurrent()
        assertEquals(listOf("new-1"), p.ids(), "the rows of the lost answer are gone")
        assertEquals(AppendStatus.Idle, p.state.value.results.append)
        assertEquals(SearchQuery(text = "x"), p.state.value.query)
        p.dispatch(SearchIntent.LoadMore)
        runCurrent()
        assertEquals(listOf("new-1", "new-2"), p.ids())
    }

    @Test
    fun aListWhosePositionsAreAlwaysLostIsNotReadInACircle() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.QUERY) { if (it.param("anchor") == null) FakeAnswer.Value(answer("a", next = "p2")) else refusal("error.400.search_bad_cursor") }
        val p = SearchPresenter(f.search, f.context, SearchQuery())
        runCurrent()
        // The end of a short list is always in sight, so its next page is asked for at once.
        repeat(5) {
            p.dispatch(SearchIntent.LoadMore)
            runCurrent()
        }
        assertEquals(listOf(null, "p2", null, "p2"), f.queries.map { it.param("anchor") })
        assertIs<AppendStatus.Failed>(p.state.value.results.append)
        p.dispatch(SearchIntent.Retry)
        runCurrent()
        assertEquals(listOf("p2", null), f.queries.drop(4).map { it.param("anchor") }, "a retry reads from the top")
        assertEquals(listOf("a"), p.ids())
    }

    @Test
    fun theCategoryIsNamedByItsOwnAnswerOnlyAndComesOff() = runTest {
        val f = Fixture(this)
        f.onQuery { call -> answer("a").copy(categoryResolved = call.param("category")?.let { CategoryResolved("3/7", listOf("home", it)) }) }
        val p = SearchPresenter(f.search, f.context, SearchQuery(text = "t", category = "lamps"))
        runCurrent()
        assertEquals(listOf<ActiveFilter>(ActiveFilter.Category("lamps", SearchCategory("3/7", listOf("home", "lamps")))), p.state.value.active)
        val slow = f.transport.hold { it.param("category") == "chairs" }
        p.dispatch(SearchIntent.Open(SearchQuery(text = "t", category = "chairs")))
        runCurrent()
        assertEquals(listOf<ActiveFilter>(ActiveFilter.Category("chairs")), p.state.value.active, "the name of the previous category is not this one's")
        slow.complete(Unit)
        runCurrent()
        p.dispatch(SearchIntent.Remove(p.state.value.active.single()))
        runCurrent()
        assertEquals(SearchQuery(text = "t"), p.state.value.query)
        assertEquals(emptyList(), p.state.value.active)
    }
}
