package stapel.search

import stapel.search.model.SearchArea
import stapel.search.model.SearchCursor
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchSorts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SearchQueryTest {
    private val full = SearchQuery(
        type = "article",
        text = "red & blue = 100% + ёлка",
        category = "home/garden",
        filters = mapOf("brand" to listOf("acme", "a b"), "colour" to listOf("красный")),
        ranges = mapOf("price" to SearchRange("100", "500"), "year" to SearchRange(from = "2010")),
        sort = SearchSorts.DISTANCE,
        area = SearchArea.Around(43.25, -76.0, 10.0),
        owner = "seller-1",
        language = "en",
        cursor = SearchCursor("abc==", backwards = true),
    )

    @Test
    fun aWholeSearchSurvivesItsAddress() {
        assertEquals(full, SearchQuery.parse(full.toQueryString()))
        assertEquals(full, SearchQuery.parse("?" + full.toQueryString()))
        assertEquals(full, SearchQuery.fromParams(full.toParams()))
        val box = SearchQuery(area = SearchArea.Box(50.0, 170.5, 60.0, -170.0))
        assertEquals(box, SearchQuery.parse(box.toQueryString()))
        assertEquals("", SearchQuery().toQueryString())
        assertEquals(SearchQuery(), SearchQuery.parse(""))
    }

    @Test
    fun theAddressIsTheWebsAndIsAscii() {
        val query = SearchQuery(text = "a b", filters = mapOf("b" to listOf("2"), "a" to listOf("1", "x")), ranges = mapOf("price" to SearchRange(to = "9")), area = SearchArea.Around(1.0, 2.5))
        assertEquals("q=a%20b&f.a=1&f.a=x&f.b=2&r.price=..9&lat=1&lon=2.5", query.toQueryString())
        assertEquals("q=%D1%91", SearchQuery(text = "ё").toQueryString())
    }

    @Test
    fun whatCannotBeReadIsLeftOutAndNeverFails() {
        assertEquals(SearchQuery(text = "a"), SearchQuery.parse("q=a&lat=1&radius_km=5&bbox=1,2,x,4&r.price=100&r.=1..2&f.=x&utm=1&facets=off"))
        assertEquals("%zz b%", SearchQuery.parse("q=%zz+b%").text)
        assertNull(SearchQuery.parse("lat=NaN&lon=1").area)
        assertNull(SearchQuery.parse("bbox=1,2,3&lat=1&lon=2").area)
        assertNull(SearchQuery.parse("r.price=..").ranges["price"])
    }

    @Test
    fun reversedEndsAreSwappedWhereverTheyComeFrom() {
        val expected = SearchRange("100", "500")
        assertEquals(expected, SearchQuery.parse("r.price=500..100").ranges["price"])
        assertEquals(expected, SearchQuery().withRange("price", SearchRange("500", "100")).ranges["price"])
        assertEquals(expected, SearchRange.typed("5 00", "100"))
        assertEquals("r.price=100..500", SearchQuery(ranges = mapOf("price" to SearchRange("500", "100"))).toQueryString())
        assertEquals(SearchRange("1.5", null), SearchRange.typed("1,5", "many"))
    }

    @Test
    fun everyChangeStartsTheAnswerOver() {
        val changed = listOf(
            full.withText("x"), full.withCategory(null), full.withValues("brand", listOf("other")), full.withRange("price", null),
            full.withSort(SearchSorts.NEWEST), full.withArea(null), full.withoutFilters(), full.fromTheStart(),
        )
        assertEquals(List(changed.size) { null }, changed.map { it.cursor })
    }

    @Test
    fun theOrderByDistanceGoesWithThePoint() {
        assertNull(full.withArea(null).sort)
        assertNull(full.withArea(SearchArea.Box(1.0, 1.0, 2.0, 2.0)).sort)
        assertEquals(SearchSorts.DISTANCE, full.withArea(SearchArea.Around(1.0, 1.0)).sort)
        assertEquals(SearchSorts.NEWEST, full.withSort(SearchSorts.NEWEST).withArea(null).sort)
    }

    @Test
    fun clearingTheFiltersKeepsTheRest() {
        val cleared = full.withoutFilters()
        assertEquals(full.copy(filters = emptyMap(), ranges = emptyMap(), cursor = null), cleared)
        assertEquals(5, full.filterCount)
        assertEquals(0, cleared.filterCount)
        assertEquals(SearchQuery.MAX_TEXT, SearchQuery().withText("x".repeat(500)).text.length)
    }

    @Test
    fun aRangeIsReadWhileItIsTyped() {
        assertEquals(listOf("1", "1", "1.5"), listOf("1", "1,", "1,5").map { SearchRange.typed(it, "").from })
        assertEquals(SearchRange(), SearchRange.typed("-", "."))
    }

    @Test
    fun aCommaMeansWhatTheLanguageOfTheFieldSays() {
        fun read(decimalComma: Boolean, vararg texts: String) = texts.map { SearchRange.typed(it, "", decimalComma).from }
        assertEquals(listOf("12500", "12.50", "0.5", "1.5"), read(false, "12,500", "12,50", "0,500", "1,5"))
        assertEquals(listOf("12.5", "12.50", "12", "12.345"), read(true, "12,500", "12,50", "12,000", "12,345"))
        for (comma in listOf(false, true)) {
            assertEquals(listOf("1500000", "1500000", "1500.25", "1500.25"), read(comma, "1,500,000", "1.500.000", "1,500.25", "1.500,25"))
            assertEquals(listOf("12.5", "12500", "-7"), read(comma, "12.5", "12 500", "-7"))
            assertEquals(listOf(null, null, null), read(comma, "1,50,000", "1,500.000.000", "0,500,000"), "no number at all")
        }
    }

    @Test
    fun anEmptyValueIsNotWritten() {
        val empty = SearchQuery(
            type = "", category = "", owner = "", sort = "", language = "", filters = mapOf("a" to listOf("")), ranges = mapOf("price" to SearchRange("", "")),
            cursor = SearchCursor(""),
        )
        assertEquals("", empty.toQueryString())
        val some = SearchQuery(text = "..", category = "3", owner = "")
        assertEquals("q=..&category=3", some.toQueryString())
        assertEquals(some.copy(owner = null), SearchQuery.parse(some.toQueryString()))
    }

    @Test
    fun aTextIsNotCutInsideACharacter() {
        val text = "x".repeat(SearchQuery.MAX_TEXT - 1) + "\uD83D\uDCA1 lamp"
        val cut = "x".repeat(SearchQuery.MAX_TEXT - 1)
        assertEquals(cut, SearchQuery().withText(text).text)
        assertEquals(cut, SearchQuery.parse("q=$text").text)
        assertEquals(cut, SearchQuery.parse(SearchQuery().withText(text).toQueryString()).text)
    }

    @Test
    fun anAddressOrderedByDistanceNeedsItsPoint() {
        assertNull(SearchQuery.parse("sort=distance").sort)
        assertNull(SearchQuery.parse("sort=distance&bbox=1,1,2,2").sort)
        assertEquals(SearchSorts.DISTANCE, SearchQuery.parse("sort=distance&lat=1&lon=2").sort)
    }
}
