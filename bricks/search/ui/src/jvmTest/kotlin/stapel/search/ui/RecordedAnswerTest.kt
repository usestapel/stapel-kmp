package stapel.search.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.search.StapelSearch
import stapel.search.api.SearchApiClient
import stapel.search.api.model.SearchResponse
import stapel.search.model.HitCount
import stapel.search.model.SearchAnswer
import stapel.search.model.SearchBadge
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.presentation.FilterDraftState
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.ThemeMode
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The default card and filters over an answer as a backend sends it (`src/jvmTest/resources/recorded`). */
@OptIn(ExperimentalTestApi::class)
class RecordedAnswerTest {
    private val answer: SearchAnswer = runBlocking {
        val recorded = Json.decodeFromString<SearchResponse>(File("src/jvmTest/resources/recorded/query.json").readText())
        val transport = FakeApiTransport().apply { on("search_api_v1_query_retrieve") { FakeAnswer.Value(recorded) } }
        (StapelSearch(SearchApiClient(transport)).results.page(SearchQuery(category = "lamps")) as stapel.result.StapelResult.Ok).value
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.show(locale: String, content: @androidx.compose.runtime.Composable () -> Unit) = setContent {
        val strings = remember { StapelStrings { initialLocale = locale; register(CoreUiBundle); register(SearchUiBundle) } }
        StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings) { Column { content() } }
    }

    @Test
    fun aHitHasWhatACardNeeds() {
        val hit = answer.hits.first()
        assertEquals("Riverton, Old Town", hit.location)
        assertEquals(Instant.parse("2026-05-14T09:30:00.123456Z"), hit.publishedAt)
        assertEquals("Works, sold with its box.", hit.description)
        assertEquals(listOf(SearchBadge("condition", "Condition", "select", "Used")), hit.badges)
        assertEquals(listOf(SearchBadge("size", "Size", "select", "28 inch")), hit.titleFeatures)
        assertEquals(Triple("seller-1", true, 2.4), Triple(hit.ownerId, hit.promoted, hit.distanceKm))
        assertEquals(2, hit.images.size)
    }

    @Test
    fun theDefaultCardWritesThePlaceAndThePrice() = runComposeUiTest {
        show("en") { SearchCard(answer.hits.first(), null) }
        assertTrue(shows("Riverton, Old Town"))
        assertTrue(shows("17\u202F200\u00A0₽"))
        assertTrue(shows("Promoted"))
    }

    @Test
    fun theHintOfAPriceIsMoneyAndAYearIsNot() = runComposeUiTest {
        val query = SearchQuery()
        show("ru") { FilterPanel(FilterDraftState(query, query, answer.facets, HitCount.Exact(2)), {}) }
        assertTrue(shows("от 7\u202F500 до 142\u202F500\u00A0₽"))
        assertTrue(shows("от 1998 до 2024"))
    }

    @Test
    fun aPickedPriceIsWrittenLikeTheOthers() = runComposeUiTest {
        val query = SearchQuery(ranges = mapOf("price" to SearchRange("7500", "20000"), "year" to SearchRange("2015")))
        val state = stapel.search.presentation.SearchState(query, query, facets = answer.facets)
        show("en") { SearchResults(state, FilterDraftState(), {}, {}, null, SearchCardSlot.Default) }
        assertTrue(shows("Price: from 7\u202F500 to 20\u202F000\u00A0₽"), "the range chip")
        assertTrue(shows("Year: from 2015"))
    }
}
