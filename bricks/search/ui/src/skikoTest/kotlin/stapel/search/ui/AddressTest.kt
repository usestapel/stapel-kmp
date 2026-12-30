package stapel.search.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.navigation.DestinationId
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.NavIcons
import stapel.navigation.NavOverride
import stapel.navigation.NavOverrides
import stapel.navigation.NavPolicy
import stapel.navigation.PathCodec
import stapel.navigation.Route
import stapel.navigation.StapelNavigator
import stapel.navigation.Surface
import stapel.navigation.WidthClass
import stapel.navigation.compose.ScreenScope
import stapel.navigation.compose.StapelNavHost
import stapel.navigation.compose.navContribution
import stapel.navigation.compose.rememberStapelNavigator
import stapel.search.StapelSearch
import stapel.search.api.SearchApiClient
import stapel.search.api.model.FacetLabels
import stapel.search.api.model.FacetMeta
import stapel.search.api.model.SearchItem
import stapel.search.api.model.SearchResponse
import stapel.search.model.SearchHit
import stapel.search.model.SearchQuery
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchState
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout

private const val QUERY = "search_api_v1_query_retrieve"
private const val SUGGEST = "search_api_v1_suggest_retrieve"

@Serializable
private data object ItemRoute : Route

/** The page and its address follow each other, in a real navigation host. */
@OptIn(ExperimentalTestApi::class)
class AddressTest {
    private val transport = FakeApiTransport().apply {
        on(QUERY) { call -> FakeAnswer.Value(answer(call.query.firstOrNull { it.first == "q" }?.second ?: "everything")) }
        on(SUGGEST) { FakeAnswer.Failure(stapel.result.TransportFailure.Offline("test")) }
    }
    private val search = StapelSearch(SearchApiClient(transport))
    private val store = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }
    private lateinit var navigator: StapelNavigator

    /** The scope of the results page drawn last. */
    private var page: ScreenScope? = null

    /** One row named after the text searched for. */
    private fun answer(text: String) = SearchResponse(
        items = listOf(SearchItem("row-$text", 0.0, false, "", null, card = JsonObject(mapOf("title" to JsonPrimitive("found $text"))))),
        categoryResolved = null, facets = mapOf("size" to mapOf("s" to 1, "m" to 1)),
        facetLabels = mapOf("size" to FacetLabels(label = "Size", labelTranslatable = false, urlKey = "", translatable = false, values = emptyMap(), vocabulary = null, order = null)),
        facetMeta = FacetMeta(false, 1, emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(), "staged", "category", emptyList(), emptyList()),
        nextAnchor = null, prevAnchor = null, hasNext = false, hasPrev = false, count = 1, countIsLowerBound = false, exactTotal = true,
        degraded = emptyList(), backend = "test", language = "en", sort = "relevance", tookMs = 1,
    )

    private val item = navContribution("test:item", "0") {
        destination<ItemRoute>(
            id = "test.item", path = "/item", labelKey = "test.item", icon = NavIcons.Apps, codec = PathCodec.constant(ItemRoute),
            menuVisibleDefault = false, requiresAuth = false, surface = Surface.Public,
        ) { BasicText("the item") }
    }

    private val back = DirectNavigationEventInput()

    /** The search page of an app that types on a page of its own. */
    private object Boards : SearchScreens by DefaultSearchScreens {
        @Composable
        override fun Results(
            state: SearchState, draft: FilterDraftState, onIntent: (SearchIntent) -> Unit, onDraft: (FilterDraftIntent) -> Unit,
            onOpen: ((SearchHit) -> Unit)?, card: SearchCardSlot,
        ) = SearchBoard(state, draft, onIntent, onDraft, onOpen, card, {})
    }

    private suspend fun ComposeUiTest.host(tab: DestinationId? = null, screens: SearchScreens = DefaultSearchScreens) {
        val results = searchNavContribution("0") { route ->
            page = this
            SearchPage(search, route, onOpen = null)
        }
        val contributions = listOf(results, item)
        val signedOut = MutableStateFlow<NavAuthState>(NavAuthState.Anonymous)
        val auth = NavAuthSource { signedOut }
        // With a tab the window is wide: the tab's page is the list pane, what is opened from it the detail pane.
        val overrides = NavOverrides(tab?.let { mapOf(it to NavOverride(menuVisible = true)) }.orEmpty())
        val width = if (tab == null) 390.dp else 1000.dp
        setContent {
            val strings = remember { StapelStrings { initialLocale = "en"; register(CoreUiBundle); register(SearchUiBundle) } }
            val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
            remember { back.also(dispatcher::addInput) }
            CompositionLocalProvider(LocalViewModelStoreOwner provides store, LocalSearchScreens provides screens) {
                StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = stapelLayout(StapelDefaultTokens, width, platformTouchFloor = 48.dp)) {
                    navigator = rememberStapelNavigator(contributions, NavPolicy(home = tab ?: SearchNavIds.Results, signIn = null), auth, overrides = overrides)
                    Box(Modifier.size(width, 760.dp)) {
                        StapelNavHost(
                            navigator, contributions,
                            unavailable = { _, _ -> BasicText("unavailable") }, waiting = { BasicText("waiting") },
                            width = if (tab == null) WidthClass.Phone else WidthClass.Tablet, windowWidth = width,
                        )
                    }
                }
            }
        }
        if (tab == null || tab == SearchNavIds.Results) shown("everything")
    }

    private suspend fun ComposeUiTest.shown(text: String) =
        awaitUntil { onAllNodes(hasTestTag(SearchTestTags.hit("row-$text"))).fetchSemanticsNodes().isNotEmpty() }

    private fun address() = (navigator.state.value.top?.route as? SearchRoute)?.address

    private fun steps() = address()?.split('&')?.toSet()

    private fun queries() = transport.calls.count { it.first == QUERY }

    private suspend fun ComposeUiTest.searchFor(text: String) {
        val field = onNode(hasSetTextAction())
        field.performTextInput(text)
        field.performImeAction()
        shown(text)
    }

    @Test
    fun aSearchOnThePageIsWrittenToItsAddressAndReadOnce() = runComposeUiTest {
        host()
        val depth = navigator.state.value.visible.size
        searchFor("lamp")
        awaitUntil { address() == "q=lamp" }
        awaitIdle()
        assertEquals(depth, navigator.state.value.visible.size, "the same page, not another on top of it")
        assertEquals(2, queries(), "its own address coming back is not searched for again")
    }

    private fun ComposeUiTest.pressBack() {
        runOnIdle {
            back.backStarted(NavigationEvent())
            back.backCompleted()
        }
        waitForIdle()
    }

    @Test
    fun backUndoesWhatWasAppliedOneStepAtATime() = runComposeUiTest {
        host(screens = Boards)
        val depth = navigator.state.value.visible.size
        // Two filters at once are one step.
        onNodeWithTag(SearchTestTags.FILTERS).performClick()
        awaitUntil { onAllNodes(hasTestTag(SearchTestTags.option("size", "s"))).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(SearchTestTags.option("size", "s")).performClick()
        onNodeWithTag(SearchTestTags.option("size", "m")).performClick()
        onNodeWithTag(SearchTestTags.APPLY).performClick()
        awaitUntil { steps() == setOf("f.size=s", "f.size=m") }
        onNodeWithTag(SearchTestTags.SORT).performClick()
        waitForIdle()
        onNode(hasText("Newest first") and hasClickAction()).performClick()
        awaitUntil { steps() == setOf("f.size=s", "f.size=m", "sort=newest") }
        shown("everything")
        // Opening a result and coming back is no step.
        navigator.navigate(ItemRoute)
        awaitUntil { onAllNodes(hasText("the item")).fetchSemanticsNodes().isNotEmpty() }
        pressBack()
        awaitUntil { navigator.state.value.top?.route is SearchRoute }
        shown("everything")
        pressBack()
        awaitUntil { steps() == setOf("f.size=s", "f.size=m") }
        pressBack()
        awaitUntil { address() == "" }
        awaitIdle()
        assertEquals(depth, navigator.state.value.visible.size, "all of it on one page")
        navigator.navigate(ItemRoute)
        navigator.navigate(SearchRoute.of(SearchQuery(text = "lamp")))
        shown("lamp")
        pressBack()
        awaitUntil { navigator.state.value.top?.route == ItemRoute }
    }

    @Test
    fun aNewAddressIsSearchedForAndShownInTheField() = runComposeUiTest {
        host()
        navigator.navigate(SearchRoute.of(SearchQuery(text = "chair")), singleTop = true)
        shown("chair")
        assertEquals(1, onAllNodes(hasSetTextAction() and hasText("chair")).fetchSemanticsNodes().size)
        assertEquals("q=chair", address())
    }

    @Test
    fun filtersOpenedWhileTypingKeepWhatWasTyped() = runComposeUiTest {
        host()
        onNode(hasSetTextAction()).performTextInput("lamp")
        onNodeWithTag(SearchTestTags.FILTERS).performClick()
        awaitUntil { onAllNodes(hasTestTag(SearchTestTags.option("size", "s"))).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(SearchTestTags.option("size", "s")).performClick()
        onNodeWithTag(SearchTestTags.APPLY).performClick()
        awaitUntil { address() == "q=lamp&f.size=s" }
        shown("lamp")
        assertEquals(1, onAllNodes(hasSetTextAction() and hasText("lamp")).fetchSemanticsNodes().size)
    }

    @Test
    fun comingBackFromAnotherScreenKeepsTheSearch() = runComposeUiTest {
        host()
        searchFor("lamp")
        navigator.navigate(ItemRoute)
        awaitUntil { onAllNodes(hasText("the item")).fetchSemanticsNodes().isNotEmpty() }
        awaitIdle()
        assertEquals(ItemRoute, navigator.state.value.top?.route, "the page underneath writes nothing over it")
        navigator.back()
        shown("lamp")
        awaitIdle()
        assertEquals("q=lamp", address())
        assertEquals(2, queries())
    }

    @Test
    fun textSearchedForAfterThePageWasLeftOpensNoSecondPage() = runComposeUiTest {
        host()
        val depth = navigator.state.value.visible.size
        onNode(hasSetTextAction()).performTextInput("lamp")
        awaitIdle()
        navigator.navigate(ItemRoute)
        // The typing pauses while the other screen is on top.
        awaitUntil { queries() == 2 }
        awaitIdle()
        assertEquals(ItemRoute, navigator.state.value.top?.route)
        assertEquals(depth + 1, navigator.state.value.visible.size)
        navigator.back()
        awaitUntil { address() == "q=lamp" }
        shown("lamp")
        assertEquals(2, queries(), "the address the page was left with is not searched for again")
    }

    @Test
    fun aPageLeftAMomentAgoWritesNoAddress() = runComposeUiTest {
        host()
        val left = assertNotNull(page)
        navigator.navigate(ItemRoute)
        // The page is still drawn, and has not heard yet that it is not on top.
        left.rewrite(SearchRoute.of(SearchQuery(text = "lamp")))
        assertEquals(ItemRoute, navigator.state.value.top?.route)
        navigator.back()
        left.rewrite(SearchRoute.of(SearchQuery(text = "lamp")))
        assertEquals("q=lamp", address(), "in front again it writes")
        assertEquals(1, navigator.state.value.visible.size)
    }

    @Test
    fun inTheDetailPaneASearchKeepsItsPage() = runComposeUiTest {
        host(tab = DestinationId("test.item"))
        awaitUntil { onAllNodes(hasText("the item")).fetchSemanticsNodes().isNotEmpty() }
        navigator.navigate(SearchRoute())
        shown("everything")
        val page = navigator.state.value.top?.uid
        searchFor("lamp")
        awaitUntil { address() == "q=lamp" }
        awaitIdle()
        assertEquals(page, navigator.state.value.top?.uid)
        assertEquals(2, queries())
    }

    @Test
    fun besideAnOpenDetailASearchDoesNotTakeItsPlace() = runComposeUiTest {
        host(tab = SearchNavIds.Results)
        navigator.navigate(ItemRoute)
        awaitUntil { onAllNodes(hasText("the item")).fetchSemanticsNodes().isNotEmpty() }
        val open = navigator.state.value.visible.map { it.uid }
        searchFor("lamp")
        awaitIdle()
        assertEquals(open, navigator.state.value.visible.map { it.uid })
        navigator.back()
        awaitUntil { address() == "q=lamp" }
        shown("lamp")
        assertEquals(2, queries())
    }
}
