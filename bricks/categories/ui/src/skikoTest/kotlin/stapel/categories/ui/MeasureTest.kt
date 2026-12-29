package stapel.categories.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import stapel.app.di.BrickContext
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.categories.StapelCategories
import stapel.categories.api.CategoriesApiClient
import stapel.categories.api.model.Category as CategoryDto
import stapel.categories.ui.di.CategoriesBrick
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.navigation.NavAuthState
import stapel.navigation.NavPolicy
import stapel.navigation.Route
import stapel.navigation.WidthClass
import stapel.navigation.compose.StapelNavHost
import stapel.navigation.compose.rememberStapelNavigator
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.PaneMeasure
import stapel.ui.STAPEL_PAGE_CONTENT_TAG
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock

private val WINDOW = 1600.dp

/** What the brick was told about its own pages: how wide they grow in a window wider than any measure, their tiles and what is under them. */
@OptIn(ExperimentalTestApi::class)
class MeasureTest {
    /** The width does not wait for an answer. */
    private val offline = FakeApiTransport().apply {
        on("categories_api_v1_categories_roots_list") { FakeAnswer.Failure(TransportFailure.Offline("test")) }
        on("categories_api_v1_categories_by_slug_retrieve") { FakeAnswer.Failure(TransportFailure.Offline("test")) }
    }

    private fun categories(transport: FakeApiTransport) = StapelCategories(
        CategoriesApiClient(transport), StapelCache(StapelCacheConfig(json = WireJson, scope = CoroutineScope(Dispatchers.Default), clock = Clock.System)),
    )

    /** The page at [route] as an app that installs [brick] shows it. */
    private fun ComposeUiTest.open(brick: CategoriesBrick, route: Route? = null, subtree: PaneMeasure? = null, transport: FakeApiTransport = offline) {
        val koin = koinApplication { modules(module { single { categories(transport) } }) }.koin
        val store = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        val signedOut = MutableStateFlow<NavAuthState>(NavAuthState.Anonymous)
        setContent {
            val strings = remember { StapelStrings { initialLocale = "en"; register(CoreUiBundle); register(CategoriesUiBundle) } }
            val scope = rememberCoroutineScope()
            val contributions = remember { listOf(brick.navigation(BrickContext(koin, scope))) }
            CompositionLocalProvider(LocalViewModelStoreOwner provides store) {
                StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = stapelLayout(StapelDefaultTokens, WINDOW, platformTouchFloor = 48.dp)) {
                    val navigator = rememberStapelNavigator(contributions, NavPolicy(home = CategoriesNavIds.Catalog, signIn = null), { signedOut })
                    remember { route?.let { navigator.navigate(it) } }
                    CompositionLocalProvider(LocalCategoriesMeasure provides subtree) {
                        Box(Modifier.fillMaxSize()) {
                            StapelNavHost(
                                navigator, contributions,
                                unavailable = { _, _ -> BasicText("unavailable") }, waiting = { BasicText("waiting") },
                                width = WidthClass.Phone, windowWidth = WINDOW,
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun ComposeUiTest.width(page: String): Dp {
        awaitUntil { onAllNodes(hasTestTag(page)).fetchSemanticsNodes().size == 1 && onAllNodes(hasTestTag(STAPEL_PAGE_CONTENT_TAG)).fetchSemanticsNodes().size == 1 }
        return onNodeWithTag(STAPEL_PAGE_CONTENT_TAG).getUnclippedBoundsInRoot().width
    }

    @Test
    fun theCatalogueIsAsWideAsAText() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        open(CategoriesBrick())
        assertEquals(720.dp, width(CategoriesTestTags.CATALOG))
    }

    @Test
    fun aCategoryIsAsWideAsAText() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        open(CategoriesBrick(), CategoryRoute("c1"))
        assertEquals(720.dp, width(CategoriesTestTags.CATEGORY))
    }

    @Test
    fun anAppMayGiveTheCatalogueTheWholeWindow() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        open(CategoriesBrick(measure = PaneMeasure.Full))
        assertEquals(WINDOW, width(CategoriesTestTags.CATALOG))
    }

    @Test
    fun anAppMayGiveACategoryTheWholeWindow() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        open(CategoriesBrick(measure = PaneMeasure.Full), CategoryRoute("c1"))
        assertEquals(WINDOW, width(CategoriesTestTags.CATEGORY))
    }

    @Test
    fun aSubtreeMayHoldTheCatalogueNarrowerThanTheBrickWasTold() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        open(CategoriesBrick(measure = PaneMeasure.Wide), subtree = PaneMeasure.Reading)
        assertEquals(720.dp, width(CategoriesTestTags.CATALOG))
    }

    @Test
    fun aSubtreeMayHoldACategoryNarrowerThanTheBrickWasTold() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        open(CategoriesBrick(measure = PaneMeasure.Full), CategoryRoute("c1"), subtree = PaneMeasure.Reading)
        assertEquals(720.dp, width(CategoriesTestTags.CATEGORY))
    }

    private fun row(id: Int, parent: Int? = null, children: List<Int> = emptyList()) = CategoryDto(
        id = id, name = "Category $id", slug = "c$id", catalogIcon = "", carouselIcon = null, carouselEnabled = false, active = true,
        childrenAs = null, childrenAxisLabel = "", childrenAxisTag = "", childrenExpandBy = "", childrenPks = children,
        childrenCount = children.size, features = emptyList(), translatable = false, tnParent = parent, tnPriority = 0,
        tnAncestorsPks = parent?.toString().orEmpty(), tnChildrenPks = children.joinToString(","), revision = 1, deleted = false,
    )

    private val online = FakeApiTransport().apply {
        on("categories_api_v1_categories_roots_list") { FakeAnswer.Value(listOf(row(1, children = listOf(10)), row(2))) }
        on("categories_api_v1_categories_by_slug_retrieve") { FakeAnswer.Value(row(1, children = listOf(10))) }
        on("categories_api_v1_categories_children_list") { FakeAnswer.Value(listOf(row(10, parent = 1))) }
    }

    private val told = CategoriesBrick(minTileWidth = 400.dp, belowCatalog = { BasicText("ours") }, belowCategory = { BasicText("ours of ${it.slug}") })

    private suspend fun ComposeUiTest.shown(text: String) = awaitUntil { onAllNodes(hasText(text)).fetchSemanticsNodes().size == 1 }

    @Test
    fun anAppPutsItsOwnUnderTheCatalogueAndSaysHowWideATileIs() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        open(told, transport = online)
        shown("ours")
        // Two tiles of 400 dp do not stand side by side on a page of 720 dp.
        assertEquals(listOf(true, true), listOf("c1", "c2").map { onNodeWithTag(CategoriesTestTags.entry(it)).getUnclippedBoundsInRoot().width > 400.dp })
    }

    @Test
    fun anAppPutsItsOwnUnderTheTilesOfACategory() = runSkikoComposeUiTest(size = Size(1600f, 900f), density = Density(1f)) {
        open(told, CategoryRoute("c1"), transport = online)
        shown("ours of c1")
    }
}
