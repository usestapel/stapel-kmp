package stapel.categories.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.categories.StapelCategories
import stapel.categories.api.CategoriesApiClient
import stapel.categories.api.model.Category as CategoryDto
import stapel.categories.api.model.CategoryVirtualChild
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.NavIcons
import stapel.navigation.NavPolicy
import stapel.navigation.PathCodec
import stapel.navigation.Route
import stapel.navigation.StapelNavigator
import stapel.navigation.Surface
import stapel.navigation.WidthClass
import stapel.navigation.compose.StapelNavHost
import stapel.navigation.compose.navContribution
import stapel.navigation.compose.rememberStapelNavigator
import stapel.navigation.resolveNav
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock

@Serializable
private data object ItemRoute : Route

/** What a category page does for its host's feed, in a real navigation host. */
@OptIn(ExperimentalTestApi::class)
class FeedAddressTest {
    private fun row(id: Int, parent: Int?, children: List<Int> = emptyList(), expandBy: String = "") = CategoryDto(
        id = id, name = "Category $id", slug = "c$id", catalogIcon = "", carouselIcon = null, carouselEnabled = false, active = true,
        childrenAs = null, childrenAxisLabel = "", childrenAxisTag = "", childrenExpandBy = expandBy, childrenPks = children,
        childrenCount = children.size, features = emptyList(), translatable = false, tnParent = parent, tnPriority = 0,
        tnAncestorsPks = parent?.toString().orEmpty(), tnChildrenPks = children.joinToString(","), revision = 1, deleted = false,
    )

    private val transport = FakeApiTransport().apply {
        on("categories_api_v1_categories_by_slug_retrieve") { FakeAnswer.Value(row(10, parent = 1, expandBy = "condition")) }
        on("categories_api_v1_categories_retrieve") { FakeAnswer.Value(row(1, parent = null, children = listOf(10))) }
        on("categories_api_v1_categories_children_list") {
            FakeAnswer.Value(listOf(CategoryVirtualChild(name = "Used", value = "used", virtual = true, filter = mapOf("condition" to "used"))))
        }
    }
    private val categories = StapelCategories(
        CategoriesApiClient(transport), StapelCache(StapelCacheConfig(json = WireJson, scope = CoroutineScope(Dispatchers.Default), clock = Clock.System)),
    )
    private val store = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }
    private lateinit var navigator: StapelNavigator

    /** What the host was asked for last. */
    private var feed: CategoryFeed? = null

    private val item = navContribution("test:item", "0") {
        destination<ItemRoute>(
            id = "test.item", path = "/item", labelKey = "test.item", icon = NavIcons.Apps, codec = PathCodec.constant(ItemRoute),
            menuVisibleDefault = false, requiresAuth = false, surface = Surface.Public,
        ) { BasicText("the item") }
    }

    private suspend fun ComposeUiTest.host(route: CategoryRoute, wide: Boolean = false) {
        val slot = CategoryFeedSlot { asked ->
            feed = asked
            BasicText("feed ${asked.params.joinToString("&") { "${it.first}=${it.second}" }}")
        }
        val pages = categoriesNavContribution("0", catalog = { BasicText("catalogue") }, category = { CategoryPage(categories, it, slot) })
        val contributions = listOf(pages, item)
        val signedOut = MutableStateFlow<NavAuthState>(NavAuthState.Anonymous)
        val width = if (wide) 1000.dp else 390.dp
        setContent {
            val strings = remember { StapelStrings { initialLocale = "en"; register(CoreUiBundle); register(CategoriesUiBundle) } }
            CompositionLocalProvider(LocalViewModelStoreOwner provides store) {
                StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = stapelLayout(StapelDefaultTokens, width, platformTouchFloor = 48.dp)) {
                    navigator = rememberStapelNavigator(contributions, NavPolicy(home = CategoriesNavIds.Catalog, signIn = null), { signedOut })
                    Box(Modifier.size(width, 760.dp)) {
                        StapelNavHost(
                            navigator, contributions,
                            unavailable = { _, _ -> BasicText("unavailable") }, waiting = { BasicText("waiting") },
                            width = if (wide) WidthClass.Tablet else WidthClass.Phone, windowWidth = width,
                        )
                    }
                }
            }
        }
        shown("catalogue")
        navigator.navigate(route)
        awaitUntil { feed != null }
    }

    private suspend fun ComposeUiTest.shown(text: String) = awaitUntil { onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun route() = navigator.state.value.top?.route

    @Test
    fun theAddressCarriesTheParametersOfTheFeed() {
        val nav = resolveNav(listOf(categoriesNavContribution("0", {}, {}).manifest))
        val route = CategoryRoute("c10", mapOf("f.size" to listOf("s", "m")))
        assertEquals(mapOf("f.size" to listOf("s", "m")), nav.addressOf(route)?.query)
        assertEquals(mapOf("slug" to "c10"), nav.addressOf(route)?.path)
    }

    @Test
    fun whatTheFeedKeepsIsWrittenToTheAddressOfTheSamePage() = runComposeUiTest {
        host(CategoryRoute("c10", mapOf("sort" to listOf("newest"))))
        shown("feed sort=newest")
        val open = navigator.state.value.visible.map { it.uid }
        assertNotNull(feed).onParams(listOf("f.size" to "s", "f.size" to "m"))
        assertNotNull(feed).onParams(listOf("f.size" to "s", "f.size" to "m", "sort" to "newest"))
        shown("feed f.size=s&f.size=m&sort=newest")
        assertEquals(CategoryRoute("c10", mapOf("f.size" to listOf("s", "m"), "sort" to listOf("newest"))), route())
        assertEquals(open, navigator.state.value.visible.map { it.uid }, "the same page, not another on top of it")
    }

    @Test
    fun inTheDetailPaneTheFeedKeepsItsPage() = runComposeUiTest {
        host(CategoryRoute("c10"), wide = true)
        val open = navigator.state.value.visible.map { it.uid }
        assertNotNull(feed).onParams(listOf("f.size" to "s"))
        shown("feed f.size=s")
        assertEquals(open, navigator.state.value.visible.map { it.uid })
    }

    @Test
    fun inTheDetailPaneAnItemOpensOverThePageAndBackReturnsToIt() = runComposeUiTest {
        host(CategoryRoute("c10"), wide = true)
        val page = navigator.state.value.visible.map { it.uid }
        assertNotNull(feed).open(ItemRoute)
        assertNotNull(feed).open(ItemRoute)
        shown("the item")
        assertEquals(page, navigator.state.value.visible.map { it.uid }.dropLast(1), "one item, over the page and not in its place")
        navigator.back()
        shown("feed ")
        assertEquals(CategoryRoute("c10"), route())
    }

    @Test
    fun underAnotherScreenNothingIsWrittenAndAnItemIsOpenedByThePage() = runComposeUiTest {
        host(CategoryRoute("c10"))
        val page = assertNotNull(feed)
        page.open(ItemRoute)
        // The page is still on screen for a moment.
        page.onParams(listOf("f.size" to "s"))
        assertEquals(ItemRoute, route(), "nothing is written over the item")
        shown("the item")
        navigator.back()
        shown("feed ")
        assertEquals(CategoryRoute("c10"), route())
    }

    @Test
    fun aPickedValueReachesTheFeedWhichMayTakeItOff() = runComposeUiTest {
        host(CategoryRoute("c10"))
        assertEquals("1/10", feed?.category?.path)
        awaitUntil { onAllNodes(androidx.compose.ui.test.hasTestTag(CategoriesTestTags.value("used"))).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(CategoriesTestTags.value("used")).performClick()
        awaitUntil { feed?.selected?.filter == mapOf("condition" to "used") }
        assertNotNull(feed).unselect()
        awaitUntil { feed?.selected == null }
        assertNull(feed?.selected)
    }
}
