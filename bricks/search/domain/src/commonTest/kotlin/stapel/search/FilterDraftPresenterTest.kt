@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.search

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.search.model.FacetGroup
import stapel.search.model.HitCount
import stapel.search.model.SearchFacets
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchText
import stapel.search.presentation.FilterDraftEffect
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftPresenter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

class FilterDraftPresenterTest {
    private val pause = 260.milliseconds
    private val base = SearchQuery(text = "lamp", sort = "newest")
    private val facets = SearchFacets(
        listOf(
            FacetGroup("make", label = SearchText("Make", false), counts = mapOf("a" to 4, "b" to 2)),
            FacetGroup("model", label = SearchText("Model", false), dependsOn = "make", gated = true),
            FacetGroup("size", label = SearchText("Size", false), counts = mapOf("s" to 1, "m" to 3)),
        ),
    )

    private class Draft(val presenter: FilterDraftPresenter, val applied: MutableList<SearchQuery>)

    private fun TestScope.open(f: Fixture): Draft {
        val p = FilterDraftPresenter(f.search, f.context)
        val applied = mutableListOf<SearchQuery>()
        backgroundScope.launch { p.effects.collect { applied += (it as FilterDraftEffect.Applied).query } }
        p.dispatch(FilterDraftIntent.Open(base, facets, HitCount.Exact(9)))
        runCurrent()
        return Draft(p, applied)
    }

    @Test
    fun changesReachTheSearchOnlyWhenConfirmed() = runTest {
        val f = Fixture(this)
        f.onQuery { answer(count = 1) }
        val d = open(f)
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "s"))
        d.presenter.dispatch(FilterDraftIntent.Narrow("price", SearchRange("9", "1")))
        advanceTimeBy(pause)
        assertEquals(emptyList(), d.applied)
        assertEquals(base, d.presenter.state.value.applied)
        d.presenter.dispatch(FilterDraftIntent.Confirm)
        runCurrent()
        assertEquals(listOf(base.copy(filters = mapOf("size" to listOf("s")), ranges = mapOf("price" to SearchRange("1", "9")))), d.applied)
        assertEquals(false, d.presenter.state.value.isOpen)
    }

    @Test
    fun cancellingLeavesNoTraceAndAnotherDraftStartsClean() = runTest {
        val f = Fixture(this)
        f.onQuery { answer(count = 1) }
        val d = open(f)
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "s"))
        d.presenter.dispatch(FilterDraftIntent.Cancel)
        advanceTimeBy(pause)
        assertEquals(0, f.queries.size)
        d.presenter.dispatch(FilterDraftIntent.Open(base, facets, HitCount.Exact(9)))
        runCurrent()
        assertEquals(base, d.presenter.state.value.draft)
        d.presenter.dispatch(FilterDraftIntent.Confirm)
        runCurrent()
        assertEquals(emptyList(), d.applied)
    }

    @Test
    fun theCountIsReadOnceTheChangesPause() = runTest {
        val f = Fixture(this)
        f.onQuery { answer("x", count = 7) }
        val d = open(f)
        for (value in listOf("s", "m")) {
            d.presenter.dispatch(FilterDraftIntent.Toggle("size", value))
            advanceTimeBy(100.milliseconds)
        }
        assertEquals(HitCount.Exact(9), d.presenter.state.value.count)
        assertEquals(true, d.presenter.state.value.counting)
        advanceTimeBy(pause)
        assertEquals(HitCount.Exact(7), d.presenter.state.value.count)
        assertEquals(false, d.presenter.state.value.counting)
        val sent = f.queries.single()
        assertEquals(listOf("off", "1", "lamp", null), listOf("facets", "limit", "q", "sort").map { sent.param(it) })
        assertEquals(listOf("s", "m"), sent.query.filter { it.first == "f.size" }.map { it.second })
    }

    @Test
    fun aSlowCountOfAnEarlierDraftIsNeverShown() = runTest {
        val f = Fixture(this)
        f.onQuery { call -> answer(count = call.query.count { it.first == "f.size" }) }
        val slow = f.transport.hold { call -> call.query.count { it.first == "f.size" } == 1 }
        val d = open(f)
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "s"))
        advanceTimeBy(pause)
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "m"))
        advanceTimeBy(pause)
        assertEquals(HitCount.Exact(2), d.presenter.state.value.count)
        slow.complete(Unit)
        runCurrent()
        assertEquals(HitCount.Exact(2), d.presenter.state.value.count)
    }

    @Test
    fun goingBackToTheSearchOnScreenNeedsNoRequest() = runTest {
        val f = Fixture(this)
        f.onQuery { answer(count = 1) }
        val d = open(f)
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "s"))
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "s"))
        advanceTimeBy(pause)
        assertEquals(0, f.queries.size)
        assertEquals(HitCount.Exact(9), d.presenter.state.value.count)
        assertEquals(false, d.presenter.state.value.counting)
    }

    @Test
    fun pickingAParentReadsWhatHangsOnIt() = runTest {
        val f = Fixture(this)
        f.onQuery { answer(count = 4, facets = mapOf("model" to mapOf("m1" to 4)), labels = mapOf("model" to labels("Model", dependsOn = "make"))) }
        val d = open(f)
        d.presenter.dispatch(FilterDraftIntent.Toggle("make", "a"))
        advanceTimeBy(pause)
        assertEquals(null, f.queries.single().param("facets"))
        assertEquals(mapOf("m1" to 4), d.presenter.state.value.facets.groups.single { it.slug == "model" }.counts)
        assertEquals(HitCount.Exact(4), d.presenter.state.value.count)
    }

    @Test
    fun aFailedCountIsUnknownAndTheDraftCanStillBeConfirmed() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.QUERY) { refusal("error.503.search_backend_unavailable", 503) }
        val d = open(f)
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "s"))
        advanceTimeBy(pause)
        assertEquals(HitCount.Unknown, d.presenter.state.value.count)
        d.presenter.dispatch(FilterDraftIntent.Confirm)
        runCurrent()
        assertEquals(1, d.applied.size)
    }

    @Test
    fun clearingKeepsTheTextAndTheOrder() = runTest {
        val f = Fixture(this)
        f.onQuery { answer(count = 1) }
        val d = open(f)
        d.presenter.dispatch(FilterDraftIntent.Choose("size", listOf("s", "m")))
        d.presenter.dispatch(FilterDraftIntent.Clear)
        runCurrent()
        assertEquals(base, d.presenter.state.value.draft)
    }
}
