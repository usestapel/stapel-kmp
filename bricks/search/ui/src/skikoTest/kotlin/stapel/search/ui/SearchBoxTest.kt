package stapel.search.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.runtime.Analytics
import stapel.search.StapelSearch
import stapel.search.api.SearchApiClient
import stapel.search.api.model.SuggestResponse
import stapel.search.model.SearchQuery
import stapel.search.model.SearchSuggestions
import stapel.search.model.SuggestedCategory
import stapel.search.presentation.SearchBoxIntent
import stapel.search.presentation.SearchBoxState
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelAnalytics
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.material3.StapelMaterialTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The search field of a host's own page. */
@OptIn(ExperimentalTestApi::class)
class SearchBoxTest {
    private var material by mutableStateOf(false)
    private val events = mutableListOf<String>()
    private val recorder = object : Analytics {
        override fun track(event: String, props: Map<String, String>) {
            events += event
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    private fun ComposeUiTest.home(box: @Composable () -> Unit) = setContent {
        key(material) {
            val strings = remember { StapelStrings { initialLocale = "en"; register(CoreUiBundle); register(SearchUiBundle) } }
            val layout = stapelLayout(StapelDefaultTokens, 360.dp, input = StapelInput.Touch, platformTouchFloor = 48.dp)
            val body: @Composable () -> Unit = {
                Box(Modifier.size(360.dp, 720.dp)) {
                    Column {
                        box()
                        Box(Modifier.fillMaxWidth().height(200.dp).testTag("tiles"))
                    }
                }
            }
            CompositionLocalProvider(LocalStapelAnalytics provides recorder) {
                if (material) StapelMaterialTheme(mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
                else StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
            }
        }
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private val offers = SearchSuggestions(
        categories = listOf(SuggestedCategory(7, "Lamps", listOf("Home", "Lamps"), "3/7", "", 214)), terms = listOf("lamp shade", "lamp post"),
    )

    @Test
    fun nothingUnderTheFieldMovesWhateverHappensInIt() = runComposeUiTest {
        var state by mutableStateOf(SearchBoxState())
        home {
            SearchBoxContent(state, { intent ->
                if (intent is SearchBoxIntent.Type) state = state.copy(input = intent.text)
                if (intent is SearchBoxIntent.HideSuggestions) state = state.copy(suggestions = SearchSuggestions())
            })
        }
        for (skin in listOf(false, true)) {
            material = skin
            state = SearchBoxState()
            waitForIdle()
            fun top() = onNodeWithTag("tiles").getUnclippedBoundsInRoot().top
            val before = top()
            onNode(hasSetTextAction()).requestFocus()
            waitForIdle()
            assertEquals(before, top(), "material=$skin focused")
            onNode(hasSetTextAction()).performTextInput("lamp")
            waitForIdle()
            assertEquals("lamp", state.input)
            assertEquals(before, top(), "material=$skin with text")
            state = state.copy(suggestions = offers)
            waitForIdle()
            assertTrue(exists(SearchTestTags.category(7)), "material=$skin")
            assertEquals(before, top(), "material=$skin with suggestions over the page")
        }
    }

    @Test
    fun aCompactFieldIsOneLineAndSearchesFromItsButton() = runComposeUiTest {
        var state by mutableStateOf(SearchBoxState())
        val sent = mutableListOf<SearchBoxIntent>()
        home {
            SearchBoxContent(state, { intent ->
                sent += intent
                if (intent is SearchBoxIntent.Type) state = state.copy(input = intent.text)
            }, compact = true)
        }
        for (skin in listOf(false, true)) {
            material = skin
            state = SearchBoxState()
            waitForIdle()
            fun top() = onNodeWithTag("tiles").getUnclippedBoundsInRoot().top
            assertEquals(44.dp, top(), "material=$skin: one line")
            assertFalse(exists(SearchTestTags.CLEAR), "nothing to empty")
            onNode(hasSetTextAction()).performTextInput("lamp")
            waitForIdle()
            assertEquals(44.dp, top(), "material=$skin with text")
            onNodeWithTag(SearchTestTags.SUBMIT).performClick()
            waitForIdle()
            assertEquals<SearchBoxIntent>(SearchBoxIntent.Submit("lamp"), sent.last())
            onNodeWithTag(SearchTestTags.CLEAR).performClick()
            waitForIdle()
            assertEquals("", state.input, "material=$skin emptied")
        }
        assertEquals(2, events.count { it == "search.box.submitted" }, "$events")
    }

    @Test
    fun aSubmitAndAPickedSuggestionOpenTheirSearchAndEmptyTheField() = runComposeUiTest {
        val transport = FakeApiTransport().apply {
            on("search_api_v1_suggest_retrieve") {
                FakeAnswer.Value(SuggestResponse(categories = emptyList(), terms = listOf("lamp shade"), items = listOf("lamp shade"), language = "en", degraded = emptyList(), backend = "test"))
            }
        }
        val store = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        val opened = mutableListOf<SearchQuery>()
        home {
            CompositionLocalProvider(LocalViewModelStoreOwner provides store) {
                ProvideSearchPresenters(StapelSearch(SearchApiClient(transport))) { SearchBox(Modifier.width(360.dp), SearchQuery(category = "3/7"), onSearch = { opened += it }) }
            }
        }
        val field = onNode(hasSetTextAction())
        field.performTextInput("lamp")
        awaitUntil { exists(SearchTestTags.term(0)) }
        onNodeWithTag(SearchTestTags.term(0)).performClick()
        awaitUntil { opened.size == 1 && !exists(SearchTestTags.SUGGESTIONS) }
        awaitUntil { onAllNodes(hasSetTextAction() and hasText("lamp")).fetchSemanticsNodes().isEmpty() }
        field.performTextInput("chair")
        field.performImeAction()
        awaitUntil { opened.size == 2 }
        field.performTextInput("table")
        onNodeWithTag(SearchTestTags.SUBMIT).performClick()
        awaitUntil { opened.size == 3 }
        assertEquals(listOf("lamp shade", "chair", "table"), opened.map { it.text })
        assertTrue(opened.all { it.category == "3/7" })
        assertEquals(listOf("search.suggestion.taken", "search.box.submitted", "search.box.submitted"), events)
        assertEquals(setOf("search_api_v1_suggest_retrieve"), transport.calls.map { it.first }.toSet(), "the field reads no results")
    }
}
