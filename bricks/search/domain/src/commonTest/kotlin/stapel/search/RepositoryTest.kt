package stapel.search

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.search.api.model.CategorySuggestion
import stapel.search.api.model.CountScope
import stapel.search.api.model.Match
import stapel.search.error.SearchErrorReason
import stapel.search.model.SearchArea
import stapel.search.model.SearchCursor
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchText
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import stapel.search.api.model.RangeAxis as RangeAxisDto

class RepositoryTest {
    @Test
    fun aSearchIsSentUnderTheServersNames() = runTest {
        val f = Fixture(this)
        f.onQuery { answer() }
        val query = SearchQuery(
            category = "1/2",
            filters = mapOf("size" to listOf("s", "m")),
            ranges = mapOf("price" to SearchRange("9", "1")),
            area = SearchArea.Around(1.0, 2.0, 5.0),
            cursor = SearchCursor("x", backwards = true),
        )
        f.search.results.page(query)
        f.search.results.page(SearchQuery(area = SearchArea.Box(1.0, 2.0, 3.0, 4.0)))
        val sent = f.queries.first().query.filter { it.second != null }.map { it.first to it.second }.toSet()
        // A whole number is written with or without `.0` depending on the target.
        assertEquals(
            setOf(
                "type" to "listing", "category" to "1/2", "f.size" to "s", "f.size" to "m", "r.price" to "1..9", "lat" to 1.0.toString(),
                "lon" to 2.0.toString(), "radius_km" to 5.0.toString(), "limit" to "24", "anchor" to "x", "direction" to "prev",
            ),
            sent,
        )
        assertEquals("1,2,3,4", f.queries.last().param("bbox"))
    }

    @Test
    fun facetsKeepWhatTheServerSaidAboutTheirCaptions() = runTest {
        val f = Fixture(this)
        f.onQuery {
            answer(
                facets = mapOf("colour" to mapOf("red" to 2)),
                labels = mapOf("colour" to labels("Colour", mapOf("red" to "catalog.red"), key = "c", translatable = true, order = 3), "model" to labels("Model", dependsOn = "make", gated = true)),
                meta = meta(ranges = mapOf("year" to RangeAxisDto(min = 1990.0, max = 2020.0, label = "Year", labelTranslatable = false, unit = "", order = 1))),
            )
        }
        val facets = assertIs<StapelResult.Ok<*>>(f.search.results.page(SearchQuery())).let { (it.value as stapel.search.model.SearchAnswer).facets }
        val colour = facets.groups.single { it.slug == "colour" }
        assertEquals(SearchText("Colour", isKey = false), colour.label)
        assertEquals(SearchText("catalog.red", isKey = true), colour.captions["red"])
        assertEquals("c", colour.key)
        assertEquals(true, facets.groups.single { it.slug == "model" }.gated)
        assertEquals(listOf("price" to true, "year" to false), facets.axes.map { it.slug to it.core })
        assertEquals(1990.0 to 2020.0, facets.axes.last().let { it.min to it.max })
        assertNull(facets.axes.last().unit)
    }

    @Test
    fun theCategoriesAccountForTheResultsOnlyWhenTheirNumbersAddUp() = runTest {
        val f = Fixture(this)
        suspend fun complete(total: Int): Boolean {
            f.onQuery { answer(count = total, meta = meta().copy(categories = listOf(row("1/12", 7), row("2/5", 2)))) }
            val facets = assertIs<StapelResult.Ok<stapel.search.model.SearchAnswer>>(f.search.results.page(SearchQuery())).value.facets
            assertEquals(listOf("1/12" to 7, "2/5" to 2), facets.sections.map { it.category to it.count })
            return facets.sectionsComplete
        }
        assertEquals(listOf(true, false), listOf(complete(9), complete(10)))
    }

    private fun row(category: String, count: Int) = JsonObject(mapOf("category" to JsonPrimitive(category), "count" to JsonPrimitive(count)))

    @Test
    fun aCardIsReadLeniently() {
        val hit = SearchHit("1", JsonObject(mapOf("title" to JsonPrimitive(" "), "price" to JsonPrimitive(12.5), "image" to JsonPrimitive("one"), "location" to JsonObject(emptyMap()))))
        assertNull(hit.title)
        assertEquals("12.5", hit.price)
        assertNull(hit.location)
        assertEquals(listOf("one"), hit.images)
        val many = SearchHit("1", JsonObject(mapOf("image" to JsonPrimitive("one"), "images" to JsonArray(listOf(JsonPrimitive("a"), JsonObject(emptyMap()), JsonPrimitive("b"))))))
        assertEquals(listOf("a", "b"), many.images)
    }

    @Test
    fun suggestedCategoriesCarryTheirOwnSearchAndNamelessOnesAreLeftOut() = runTest {
        val f = Fixture(this)
        fun row(id: Int, name: String, query: Map<String, String>) =
            CategorySuggestion(id, "s$id", name, listOf(name), "0/$id", 5, CountScope.Category, query, 1, Match.known.first())
        val rows = listOf(row(1, "Lamps", mapOf("category" to "9/1", "q" to "lamp")), row(2, "Tables", mapOf("category" to "0/2")), row(3, "3", emptyMap()))
        f.fake.on(Ops.SUGGEST) { FakeAnswer.Value(suggestions("lamp").copy(categories = rows)) }
        val offers = assertIs<StapelResult.Ok<stapel.search.model.SearchSuggestions>>(f.search.results.suggest("lam")).value
        assertEquals(listOf("9/1" to "lamp", "0/2" to ""), offers.categories.map { it.category to it.text })
        assertEquals(5, offers.categories.first().count)
        f.fake.on(Ops.SUGGEST) { FakeAnswer.Value(suggestions().copy(categories = rows, degraded = listOf("category_rollup"))) }
        assertNull(assertIs<StapelResult.Ok<stapel.search.model.SearchSuggestions>>(f.search.results.suggest("lam")).value.categories.first().count)
    }

    @Test
    fun refusalsAndFailuresHaveAReason() = runTest {
        val f = Fixture(this)
        suspend fun reasonOf(answer: FakeAnswer): SearchErrorReason {
            f.fake.on(Ops.QUERY) { answer }
            return assertIs<StapelResult.Err<stapel.search.error.SearchError>>(f.search.results.page(SearchQuery())).error.reason
        }
        assertEquals(SearchErrorReason.BadCursor, reasonOf(refusal("error.400.search_bad_cursor")))
        assertEquals(SearchErrorReason.WindowExceeded, reasonOf(refusal("error.400.search_window_exceeded")))
        assertEquals(SearchErrorReason.UnknownCategory, reasonOf(refusal("error.400.search_unknown_category")))
        assertEquals(SearchErrorReason.Refused, reasonOf(refusal("error.400.search_sort_needs_center")))
        assertEquals(SearchErrorReason.Unavailable, reasonOf(refusal("error.503.search_backend_unavailable", 503)))
        assertEquals(SearchErrorReason.Other, reasonOf(FakeAnswer.Failure(TransportFailure.Unexpected("x"))))
    }
}
