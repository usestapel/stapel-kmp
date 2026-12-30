package stapel.search

import stapel.search.facet.ActiveFilter
import stapel.search.facet.FilterItem
import stapel.search.facet.active
import stapel.search.facet.FoundSection
import stapel.search.facet.SectionSteps
import stapel.search.facet.choose
import stapel.search.facet.enter
import stapel.search.facet.found
import stapel.search.facet.narrow
import stapel.search.facet.panel
import stapel.search.facet.remove
import stapel.search.facet.steps
import stapel.search.facet.toggle
import stapel.search.model.FacetGroup
import stapel.search.model.RangeAxis
import stapel.search.model.SearchArea
import stapel.search.model.SearchFacets
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchText
import stapel.search.model.SectionCount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

private fun words(text: String) = SearchText(text, isKey = false)

class FiltersTest {
    private val make = FacetGroup("make_ref_select", "make", words("Make"), mapOf("a" to 5, "b" to 0, "c" to 9), mapOf("a" to words("Acme")), order = 2)
    private val model = FacetGroup("model", label = words("Model"), dependsOn = "make_ref_select", gated = true, order = 3)
    private val trim = FacetGroup("trim", label = words("Trim"), counts = mapOf("x" to 1), dependsOn = "model", order = 4)
    private val price = RangeAxis("price", words("Price"), 1.0, 9.0, core = true, order = 1)
    private val facets = SearchFacets(listOf(make, model, trim), listOf(price))

    private fun SearchFacets.options(query: SearchQuery, slug: String) = assertIs<FilterItem.Choice>(panel(query).single { it.slug == slug }).options

    @Test
    fun nothingIsPickedForThePersonEvenALoneValue() {
        val options = facets.panel(SearchQuery()).filterIsInstance<FilterItem.Choice>().flatMap { it.options }
        assertTrue(options.isNotEmpty())
        assertEquals(emptyList(), options.filter { it.selected })
        assertEquals(1, facets.options(SearchQuery(), "trim").size)
    }

    @Test
    fun theServersOrderHoldsAcrossValuesAndRanges() {
        assertEquals(listOf("price", "make_ref_select", "model", "trim"), facets.panel(SearchQuery()).map { it.slug })
        val unplaced = SearchFacets(
            listOf(FacetGroup("size", label = words("Size"), counts = mapOf("s" to 1))),
            listOf(RangeAxis("weight", words("Weight")), price.copy(order = null)),
        )
        assertEquals(listOf("price", "size", "weight"), unplaced.panel(SearchQuery()).map { it.slug })
    }

    @Test
    fun namedValuesComeFirstThenTheCommonest() {
        val group = FacetGroup("g", label = words("G"), counts = mapOf("p" to 1, "q" to 8, "named" to 2), captions = mapOf("named" to words("Named")))
        assertEquals(listOf("named", "q", "p"), SearchFacets(listOf(group)).options(SearchQuery(), "g").map { it.value })
    }

    @Test
    fun aValueNobodyHasStaysOnlyWhilePicked() {
        assertEquals(listOf("a", "c"), facets.options(SearchQuery(), "make_ref_select").map { it.value })
        val picked = SearchQuery(filters = mapOf("make" to listOf("b", "gone")))
        assertEquals(listOf("b", "gone"), facets.options(picked, "make_ref_select").filter { it.selected }.map { it.value })
    }

    @Test
    fun aDependentFilterWaitsForItsParent() {
        val waiting = assertIs<FilterItem.Choice>(facets.panel(SearchQuery()).single { it.slug == "model" })
        assertEquals(words("Make"), waiting.waitsFor)
        val linked = assertIs<FilterItem.Choice>(facets.panel(SearchQuery(filters = mapOf("model" to listOf("m")))).single { it.slug == "model" })
        assertEquals(null, linked.waitsFor)
        assertEquals(listOf("m"), linked.options.map { it.value })
    }

    @Test
    fun aFilterTheAnswerDoesNotKnowKeepsAControlThatTakesItOff() {
        val query = SearchQuery(filters = mapOf("odd" to listOf("1")), ranges = mapOf("depth" to SearchRange("1", null)))
        val panel = facets.panel(query)
        assertTrue(panel.any { it is FilterItem.Choice && it.slug == "odd" })
        assertTrue(panel.any { it is FilterItem.Between && it.slug == "depth" })
    }

    @Test
    fun aFeatureNobodyNamedIsNotOffered() {
        val nameless = SearchFacets(listOf(FacetGroup("raw_slug", counts = mapOf("1" to 3))))
        assertEquals(emptyList(), nameless.panel(SearchQuery()))
        assertEquals(1, nameless.panel(SearchQuery(filters = mapOf("raw_slug" to listOf("1")))).size)
    }

    @Test
    fun aCountedNumberHasOneControl() {
        val year = FacetGroup("year", label = words("Year"), counts = mapOf("2020" to 1))
        val both = SearchFacets(listOf(year), listOf(RangeAxis("year", words("Year"))))
        assertEquals(1, both.panel(SearchQuery()).size)
        assertEquals(2, both.panel(SearchQuery(ranges = mapOf("year" to SearchRange("2010")))).size)
    }

    @Test
    fun aShortNameFromAnAddressMeansItsFeature() {
        val query = SearchQuery(filters = mapOf("make" to listOf("a")))
        assertTrue(facets.options(query, "make_ref_select").single { it.value == "a" }.selected)
        assertEquals(mapOf("make_ref_select" to listOf("a", "c")), facets.toggle(query, "make_ref_select", "c").filters)
        assertEquals(emptyMap(), facets.toggle(query, "make_ref_select", "a").filters)
        val clash = SearchFacets(listOf(FacetGroup("size_int", "size"), FacetGroup("size_select", "size"), FacetGroup("w", "size_int")))
        assertEquals("size", clash.slugOf("size"))
        assertEquals("size_int", clash.slugOf("size_int"))
    }

    @Test
    fun changingAParentDropsWhatHungOnItAtAnyDepth() {
        val query = SearchQuery(filters = mapOf("make" to listOf("a"), "model" to listOf("m"), "trim" to listOf("x"), "colour" to listOf("red")))
        assertEquals(mapOf("make_ref_select" to listOf("a", "c"), "colour" to listOf("red")), facets.toggle(query, "make", "c").filters.toSortedOrder())
        assertEquals(setOf("model", "trim", "colour", "make_ref_select"), facets.choose(query, "make", listOf("a")).filters.keys)
    }

    private fun Map<String, List<String>>.toSortedOrder() = entries.sortedByDescending { it.key }.associate { it.key to it.value }

    @Test
    fun everyNarrowingIsListedAndTakenOffAlone() {
        val query = SearchQuery(
            text = "t", category = "3/7",
            filters = mapOf("make" to listOf("a", "c")),
            ranges = mapOf("price" to SearchRange("1", "5")),
            area = SearchArea.Around(1.0, 2.0),
        )
        val active = facets.active(query)
        assertEquals(5, active.size)
        assertEquals(ActiveFilter.Category("3/7"), active.first())
        assertEquals(words("Acme"), active.filterIsInstance<ActiveFilter.Value>().first().label)
        assertEquals(words("Price"), active.filterIsInstance<ActiveFilter.Between>().single().label)
        assertEquals(listOf("c"), facets.remove(query, active[2]).filters["make_ref_select"])
        assertEquals(SearchQuery(text = "t"), active.fold(query) { left, filter -> facets.remove(left, filter) })
        assertEquals(mapOf("price" to SearchRange("2", "7")), facets.narrow(query, "price", SearchRange("7", "2")).ranges)
    }

    private fun sections(vararg rows: Pair<String, Int>, complete: Boolean = true, within: String? = null) =
        facets.copy(sections = rows.map { SectionCount(it.first, it.second) }, sectionsComplete = complete, within = within)

    @Test
    fun aLevelWithOneWayOnIsPassedOver() {
        val one = sections("1/12/67" to 7)
        assertEquals(SectionSteps(emptyList(), listOf(FoundSection("1/12/67", 7))), one.steps(SearchQuery()))
        assertEquals(SectionSteps(listOf("1", "1/12", "1/12/67"), emptyList()), one.steps(SearchQuery(category = "1/12/67")))
        // The two part ways under 1/12, which is therefore the first choice.
        assertEquals(listOf(FoundSection("1/12", 9)), sections("1/12/67" to 7, "1/12/66" to 2).steps(SearchQuery()).below)
        assertTrue(facets.steps(SearchQuery()).isEmpty)
    }

    @Test
    fun aStepCountsWhatLiesUnderItTheFullestFirst() {
        val many = sections("1/12/67" to 7, "2/5" to 8, "1/11" to 4, "1" to 1)
        assertEquals(listOf(FoundSection("1", 12), FoundSection("2", 8)), many.steps(SearchQuery()).below)
        assertEquals(SectionSteps(listOf("1"), listOf(FoundSection("1/12", 7), FoundSection("1/11", 4))), many.steps(SearchQuery(category = "1")))
        assertEquals(listOf("1" to 12, "2/5" to 8, "1/12/67" to 7, "1/11" to 4), many.found(SearchQuery()).map { it.category to it.count }, "a press shows what lies under it too")
    }

    @Test
    fun numbersThatLeaveResultsOutAreNotGiven() {
        assertEquals(listOf(FoundSection("1", null), FoundSection("2", null)), sections("1/12" to 7, "2/5" to 8, complete = false).steps(SearchQuery()).below)
    }

    @Test
    fun noLevelIsPassedOverWhenSomeCategoriesAreNotNamed() {
        val cut = sections("1/12/67" to 30, complete = false)
        assertEquals(listOf(FoundSection("1", null)), cut.steps(SearchQuery()).below)
        assertEquals(listOf(FoundSection("1/12", null)), cut.steps(SearchQuery(category = "1")).below)
    }

    @Test
    fun aCategoryAskedForByItsOwnIdIsKnownByTheAnswer() {
        val answered = sections("8/48/306" to 50, "8/48/305" to 12, within = "8/48")
        val steps = answered.steps(SearchQuery(category = "48"))
        assertEquals(listOf("8", "8/48"), steps.path)
        assertEquals(listOf("8/48/306", "8/48/305"), steps.below.map { it.category })
        assertEquals(listOf("9"), answered.steps(SearchQuery(category = "9")).path, "an answer about another one says nothing")
    }

    @Test
    fun thePriceStaysWhenNoAnswerSaysWhatEveryDocumentHas() {
        val query = SearchQuery(category = "8/48", ranges = mapOf("price" to SearchRange("1", "5"), "year" to SearchRange("2015")))
        assertEquals(SearchQuery(ranges = mapOf("price" to SearchRange("1", "5"))), SearchFacets().enter(query, null))
    }

    @Test
    fun aCategoryAskedForInWordsIsKnownByTheAnswer() {
        val answered = sections("1/12/67" to 7, "1/12/66" to 2, within = "1/12")
        assertEquals(SectionSteps(listOf("1", "1/12"), listOf(FoundSection("1/12/67", 7), FoundSection("1/12/66", 2))), answered.steps(SearchQuery(category = "home-lamps")))
    }

    @Test
    fun aStepDownKeepsTheFiltersAnyOtherLeavesTheOldCategorysBehind() {
        val query = SearchQuery(
            text = "lamp", category = "1/12", area = SearchArea.Around(1.0, 2.0), filters = mapOf("make" to listOf("a")),
            ranges = mapOf("price" to SearchRange("1", "5"), "weight" to SearchRange("2", null)),
        )
        assertEquals(query.copy(category = "1/12/67"), facets.enter(query, "1/12/67"))
        val plain = query.copy(filters = emptyMap(), ranges = mapOf("price" to SearchRange("1", "5")))
        for (other in listOf(null, "1", "2/5", "1/120")) assertEquals(plain.copy(category = other), facets.enter(query, other))
        assertEquals(query.copy(category = "2"), facets.enter(query.copy(category = null), "2"))
    }
}
