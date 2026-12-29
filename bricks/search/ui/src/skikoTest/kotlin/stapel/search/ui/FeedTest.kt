package stapel.search.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.search.StapelSearch
import stapel.search.api.SearchApiClient
import stapel.search.api.model.FacetMeta
import stapel.search.api.model.SearchItem
import stapel.search.api.model.SearchResponse
import stapel.search.model.SearchQuery
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals

private const val QUERY = "search_api_v1_query_retrieve"

/** A feed whose search is held by the page around it. */
@OptIn(ExperimentalTestApi::class)
class FeedTest {
    private val transport = FakeApiTransport().apply { on(QUERY) { FakeAnswer.Value(answer()) } }
    private val search = StapelSearch(SearchApiClient(transport))

    private fun answer() = SearchResponse(
        items = listOf(SearchItem("row", 0.0, false, "", null, card = JsonObject(mapOf("title" to JsonPrimitive("a row"))))),
        categoryResolved = null, facets = emptyMap(), facetLabels = emptyMap(),
        facetMeta = FacetMeta(false, 1, emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(), "staged", "category", emptyList(), emptyList()),
        nextAnchor = null, prevAnchor = null, hasNext = false, hasPrev = false, count = 1, countIsLowerBound = false, exactTotal = true,
        degraded = emptyList(), backend = "test", language = "en", sort = "relevance", tookMs = 1,
    )

    /** What the page's address says about the feed. */
    private var address by mutableStateOf("")
    private var written = 0
    private var store by mutableStateOf(ViewModelStore())

    private fun ComposeUiTest.themed(content: @Composable () -> Unit) = setContent {
        val strings = remember { StapelStrings { initialLocale = "en"; register(CoreUiBundle); register(SearchUiBundle) } }
        val owner = remember(store) { object : ViewModelStoreOwner { override val viewModelStore = store } }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = stapelLayout(StapelDefaultTokens, 390.dp, platformTouchFloor = 48.dp)) {
                Box(Modifier.size(390.dp, 760.dp)) { content() }
            }
        }
    }

    private fun ComposeUiTest.page() = themed {
        SearchFeed(
            search, SearchQuery.parse(address).withCategory("3/7"), onOpen = null,
            onQueryChange = {
                written++
                address = it.withCategory(null).toQueryString()
            },
        )
    }

    /** The addresses of the searches sent, without what does not come from the person. */
    private fun sent() = transport.calls.filter { it.first == QUERY }.map { (_, call) ->
        call.query.filter { it.second != null }.filter { it.first == "category" || it.first == "sort" || it.first.startsWith("f.") }.map { "${it.first}=${it.second}" }
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun whatIsChosenInTheFeedReachesThePagesAddressAndIsReadOnce() = runComposeUiTest {
        address = "f.size=s"
        page()
        awaitUntil { exists(SearchTestTags.applied("size", "s")) && exists(SearchTestTags.hit("row")) }
        assertEquals(0, written, "an address that is followed is not written again")
        onNodeWithTag(SearchTestTags.SORT).performClick()
        awaitIdle()
        onNode(hasClickAction() and hasText("Newest first")).performClick()
        awaitUntil { address == "f.size=s&sort=newest" }
        onNode(hasContentDescription("Remove filter s")).performClick()
        awaitUntil { address == "sort=newest" }
        awaitIdle()
        assertEquals(
            listOf(setOf("category=3/7", "f.size=s"), setOf("category=3/7", "f.size=s", "sort=newest"), setOf("category=3/7", "sort=newest")),
            sent().map { it.toSet() },
        )
    }

    @Test
    fun anotherAddressIsShownAndAReloadBringsTheFiltersBack() = runComposeUiTest {
        page()
        awaitUntil { exists(SearchTestTags.hit("row")) }
        address = "f.size=m"
        awaitUntil { exists(SearchTestTags.applied("size", "m")) }
        store = ViewModelStore()
        awaitUntil { sent().size == 3 }
        awaitUntil { exists(SearchTestTags.applied("size", "m")) }
        assertEquals(setOf("category=3/7", "f.size=m"), sent().last().toSet())
        assertEquals("f.size=m", address)
    }
}
