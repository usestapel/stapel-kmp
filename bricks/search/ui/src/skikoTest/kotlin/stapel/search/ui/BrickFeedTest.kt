package stapel.search.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import stapel.app.di.BrickContext
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.search.StapelSearch
import stapel.search.api.SearchApiClient
import stapel.search.api.model.FacetMeta
import stapel.search.api.model.SearchItem
import stapel.search.api.model.SearchResponse
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchState
import stapel.search.ui.di.SearchBrick
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertTrue

/** What an app gives its search brick once holds on every page of the app. */
@OptIn(ExperimentalTestApi::class)
class BrickFeedTest {
    private val transport = FakeApiTransport().apply { on("search_api_v1_query_retrieve") { FakeAnswer.Value(answer()) } }

    private fun answer() = SearchResponse(
        items = listOf(
            SearchItem("1", 0.0, false, "", null, card = JsonObject(mapOf("title" to JsonPrimitive("a row"), "images" to JsonArray(listOf(JsonPrimitive("product/1")))))),
        ),
        categoryResolved = null, facets = emptyMap(), facetLabels = emptyMap(),
        facetMeta = FacetMeta(false, 1, emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(), "staged", "category", emptyList(), emptyList()),
        nextAnchor = null, prevAnchor = null, hasNext = false, hasPrev = false, count = 1, countIsLowerBound = false, exactTotal = true,
        degraded = emptyList(), backend = "test", language = "en", sort = "relevance", tookMs = 1,
    )

    /** The factory of another brick, installed after this one: it stands in front. */
    private class Other(private val next: PresenterFactory) : PresenterFactory {
        override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = next.create(type, context, args)
    }

    private object Nobody : PresenterFactory {
        override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = error("nobody creates ${type.simpleName}")
    }

    /** A page of the app that is not the brick's. */
    private suspend fun ComposeUiTest.page(brick: SearchBrick, card: SearchCardSlot? = null) {
        val koin = koinApplication { modules(module { single { StapelSearch(SearchApiClient(transport)) } }) }.koin
        val store = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        setContent {
            val strings = remember { StapelStrings { initialLocale = "en"; register(CoreUiBundle); register(SearchUiBundle) } }
            val scope = rememberCoroutineScope()
            val factory = remember { Other(brick.presenters(BrickContext(koin, scope), Nobody)) }
            CompositionLocalProvider(LocalViewModelStoreOwner provides store, LocalPresenterFactory provides factory) {
                StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = stapelLayout(StapelDefaultTokens, 390.dp, platformTouchFloor = 48.dp)) {
                    Box(Modifier.size(390.dp, 760.dp)) { SearchFeed(SearchQuery(category = "3/7"), onOpen = null, card = card) }
                }
            }
        }
    }

    private suspend fun ComposeUiTest.shown(text: String) =
        awaitUntil { onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun aFeedAnywhereDrawsTheBricksCard() = runComposeUiTest {
        page(SearchBrick(card = { hit, _ -> BasicText("our card of ${hit.title}") }))
        shown("our card of a row")
    }

    @Test
    fun aFeedMayDrawAnotherCard() = runComposeUiTest {
        page(SearchBrick(card = { _, _ -> BasicText("ours") }), card = { hit, _ -> BasicText("small ${hit.title}") })
        shown("small a row")
    }

    @Test
    fun thePicturesAndTheScreensAreTheBricksToo() = runComposeUiTest {
        val asked = mutableListOf<String>()
        val screens = object : SearchScreens by DefaultSearchScreens {
            @androidx.compose.runtime.Composable
            override fun Feed(
                state: SearchState, draft: FilterDraftState, onIntent: (SearchIntent) -> Unit, onDraft: (FilterDraftIntent) -> Unit,
                onOpen: ((SearchHit) -> Unit)?, card: SearchCardSlot,
            ) {
                BasicText("our feed")
                state.results.items.forEach { card.Card(it, null) }
            }
        }
        page(SearchBrick(images = { asked += it; null }, screens = screens))
        shown("our feed")
        shown("a row")
        assertTrue("product/1" in asked)
    }
}
