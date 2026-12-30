@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.search

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.search.error.SearchErrorReason
import stapel.search.facet.FoundSection
import stapel.search.facet.steps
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
    fun enteringACategoryReadsWhatItCanBeNarrowedBy() = runTest {
        val f = Fixture(this)
        val rows = listOf("1/12/67" to 3, "1/11" to 1).map { (path, count) -> JsonObject(mapOf("category" to JsonPrimitive(path), "count" to JsonPrimitive(count))) }
        f.onQuery { answer(count = 4, meta = meta().copy(categories = rows)) }
        val d = open(f)
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "s"))
        d.presenter.dispatch(FilterDraftIntent.Enter("1"))
        advanceTimeBy(pause)
        assertEquals("1" to null, f.queries.single().let { it.param("category") to it.param("facets") })
        val state = d.presenter.state.value
        assertEquals(mapOf("size" to listOf("s")), state.draft.filters)
        assertEquals(listOf(FoundSection("1/12", 3), FoundSection("1/11", 1)), state.facets.steps(state.draft).below)
        d.presenter.dispatch(FilterDraftIntent.Enter(null))
        d.presenter.dispatch(FilterDraftIntent.Confirm)
        runCurrent()
        assertEquals(emptyList(), d.applied, "all of them without the filter is the search it was opened over")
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

    private fun sizes(count: Int) = answer(count = count, facets = mapOf("size" to mapOf("s" to 1)), labels = mapOf("size" to labels("Size")))

    @Test
    fun aDraftOpenedWithoutFiltersReadsItsOwn() = runTest {
        val f = Fixture(this)
        f.onQuery { sizes(6) }
        val d = open(f)
        d.presenter.dispatch(FilterDraftIntent.Open(base.copy(category = "9"), null))
        runCurrent()
        assertEquals("9" to null, f.queries.single().let { it.param("category") to it.param("facets") })
        val state = d.presenter.state.value
        assertEquals(listOf("price", "size"), state.items.map { it.slug }, "none of the filters of the search before")
        assertEquals(listOf(false, false), listOf(state.describing, state.counting))
        assertEquals(HitCount.Exact(6), state.count)
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "s"))
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "s"))
        advanceTimeBy(pause)
        assertEquals(HitCount.Exact(6), d.presenter.state.value.count)
        assertEquals(1, f.queries.size)
    }

    @Test
    fun filtersThatCouldNotBeReadAreAskedForAgainAndTheDraftWorksWithoutThem() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.QUERY) { refusal("error.503.search_backend_unavailable", 503) }
        val d = open(f)
        val picked = base.copy(filters = mapOf("size" to listOf("s")))
        d.presenter.dispatch(FilterDraftIntent.Open(picked, null))
        runCurrent()
        assertEquals(SearchErrorReason.Unavailable, d.presenter.state.value.error?.reason)
        assertEquals(false, d.presenter.state.value.describing)
        assertEquals(listOf("size"), d.presenter.state.value.items.map { it.slug }, "what is picked can be taken off")
        f.onQuery { sizes(6) }
        d.presenter.dispatch(FilterDraftIntent.Retry)
        runCurrent()
        assertEquals(null, d.presenter.state.value.error)
        assertEquals(HitCount.Exact(6), d.presenter.state.value.count)
        d.presenter.dispatch(FilterDraftIntent.Toggle("size", "s"))
        d.presenter.dispatch(FilterDraftIntent.Confirm)
        runCurrent()
        assertEquals(listOf(base), d.applied)
    }

    @Test
    fun onlyWhatIsNotTypedIsHandedToTheRangeFields() = runTest {
        val f = Fixture(this)
        f.onQuery { answer(count = 1) }
        val p = open(f).presenter
        val opened = p.state.value.edition
        p.dispatch(FilterDraftIntent.Narrow("price", SearchRange("1", null)))
        p.dispatch(FilterDraftIntent.Narrow("price", SearchRange()))
        runCurrent()
        assertEquals(opened, p.state.value.edition)
        p.dispatch(FilterDraftIntent.Clear)
        runCurrent()
        assertEquals(opened + 1, p.state.value.edition)
        p.dispatch(FilterDraftIntent.Cancel)
        p.dispatch(FilterDraftIntent.Open(base, facets, HitCount.Exact(9)))
        runCurrent()
        assertEquals(opened + 2, p.state.value.edition)
    }
}
