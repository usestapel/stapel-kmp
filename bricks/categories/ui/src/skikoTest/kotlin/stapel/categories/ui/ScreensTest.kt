package stapel.categories.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import stapel.categories.error.CategoriesError
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.CategoryShelf
import stapel.categories.presentation.CategoryIntent
import stapel.categories.presentation.CategoryState
import stapel.categories.presentation.ShelfIntent
import stapel.categories.presentation.ShelfState
import stapel.i18n.CoreUiBundle
import stapel.i18n.CoreUiStrings
import stapel.i18n.I18nBundle
import stapel.i18n.StapelStrings
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.ServerRefusal
import stapel.result.TransportFailure
import stapel.result.text.ErrorTextResolver
import stapel.runtime.Analytics
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelErrorText
import stapel.ui.StapelInput
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.material3.StapelMaterialTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The default screens under both skins and locales: what they draw, emit and record. */
@OptIn(ExperimentalTestApi::class)
class ScreensTest {
    private class Recorder : Analytics {
        val tracked = mutableListOf<Pair<String, Map<String, String>>>()
        override fun track(event: String, props: Map<String, String>) {
            tracked += event to props
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    private val recorder = Recorder()
    private var material by mutableStateOf(false)
    private var locale by mutableStateOf("en")
    private var fontScale by mutableStateOf(1f)

    /** Names an app gives the catalogue's translation keys. */
    private val appBundle = I18nBundle("shop", mapOf("en" to { mapOf("shop.garden" to "Garden") }, "ru" to { mapOf("shop.garden" to "Сад") }))

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        key(material, locale) {
            val strings = remember { StapelStrings { initialLocale = locale; register(CoreUiBundle); register(CategoriesUiBundle); register(appBundle) } }
            val layout = stapelLayout(StapelDefaultTokens, 360.dp, input = StapelInput.Touch, platformTouchFloor = 48.dp)
            CompositionLocalProvider(
                LocalStapelErrorText provides ErrorTextResolver(categoriesErrorCatalogs()),
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalStapelAnalytics provides recorder,
            ) {
                val body: @Composable () -> Unit = { Box(Modifier.size(360.dp, 720.dp)) { content() } }
                if (material) StapelMaterialTheme(mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
                else StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
            }
        }
    }

    private fun ComposeUiTest.eachVariant(block: (String) -> Unit) {
        for (m in listOf(false, true)) for (l in listOf("en", "ru")) for (scale in listOf(1f, 2f)) {
            material = m
            locale = l
            fontScale = scale
            waitForIdle()
            block("material=$m $l x$scale")
        }
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    private fun category(id: Int, name: String, parent: Category? = null, children: Int = 0, expandBy: String? = null, nameIsKey: Boolean = false) =
        Category(
            id = id, name = name, nameIsKey = nameIsKey, slug = "c$id", parentId = parent?.id,
            ancestorIds = parent?.let { it.ancestorIds + it.id }.orEmpty(), childCount = children, expandBy = expandBy,
        )

    private val garden = category(1, "shop.garden", children = 2, nameIsKey = true)
    private val tools = category(11, "Tools", garden, expandBy = "condition")
    private val values = listOf("new", "used").map { CategoryEntry.Value(it, it, mapOf("condition" to it)) }

    @Test
    fun theCatalogueTranslatesKeysAndATileOpensItsCategoryOnce() = runComposeUiTest {
        val opened = mutableListOf<Category>()
        show { CatalogScreen(ShelfState(CategoryShelf.Roots, listOf(garden, category(2, "Books")), loading = false), {}, { opened += it }) }
        eachVariant { variant ->
            assertTrue(exists(CategoriesTestTags.entry("c1")) && shows("Books"), variant)
            assertTrue(shows(if (locale == "ru") "Сад" else "Garden"), "$variant: the app names a key")
        }
        tap(CategoriesTestTags.entry("c1"))
        assertEquals(listOf(garden), opened)
        assertEquals(listOf("categories.category.opened" to mapOf("slug" to "c1", "from" to "tile")), recorder.tracked.toList())
    }

    @Test
    fun aFailedCatalogueOffersARetry() = runComposeUiTest {
        val intents = mutableListOf<ShelfIntent>()
        show { CatalogScreen(ShelfState(CategoryShelf.Roots, loading = false, error = CategoriesError.of(TransportFailure.Offline("test"))), { intents += it }, {}) }
        eachVariant { assertTrue(exists(CategoriesTestTags.ERROR), it) }
        onNode(hasText(StapelStrings { initialLocale = locale; register(CoreUiBundle) }.t(CoreUiStrings.Retry))).performClick()
        waitForIdle()
        assertEquals(listOf<ShelfIntent>(ShelfIntent.Refresh), intents)
        assertEquals(listOf("categories.load.retried" to mapOf("screen" to "catalog")), recorder.tracked.toList())
    }

    @Test
    fun aFeedHasItsPathItsValuesAndTheHostsItemsForThePickedValue() = runComposeUiTest {
        var state by mutableStateOf(CategoryState("c11", tools, listOf(garden, tools), values, loading = false))
        val opened = mutableListOf<Category>()
        show {
            CategoryScreen(
                state, { intent -> if (intent is CategoryIntent.Select) state = state.copy(selected = intent.value) }, { opened += it }, {},
                feed = { feed -> StapelText("items ${feed.category.path} ${feed.selected?.value}") },
            )
        }
        eachVariant { variant ->
            assertTrue(exists(CategoriesTestTags.FILTER) && exists(CategoriesTestTags.ALL), variant)
            assertTrue(shows("items 1/11 null"), variant)
        }
        fontScale = 1f
        waitForIdle()
        tap(CategoriesTestTags.value("used"))
        assertTrue(shows("items 1/11 used"))
        tap(CategoriesTestTags.ALL)
        assertTrue(shows("items 1/11 null"))
        tap(CategoriesTestTags.entry("c1"))
        assertEquals(listOf(garden), opened)
        assertEquals(
            listOf(
                "categories.value.selected" to mapOf("value" to "used"),
                "categories.value.selected" to mapOf("value" to "all"),
                "categories.category.opened" to mapOf("slug" to "c1", "from" to "path"),
            ),
            recorder.tracked.toList(),
        )
    }

    @Test
    fun aRootIsTilesAndDrawsNoFeed() = runComposeUiTest {
        show {
            CategoryScreen(CategoryState("c1", garden, listOf(garden), listOf(CategoryEntry.Row(tools)), loading = false), {}, {}, {}, feed = { StapelText("items") })
        }
        eachVariant { variant ->
            assertTrue(exists(CategoriesTestTags.entry("c11")), variant)
            assertTrue(!shows("items") && !exists(CategoriesTestTags.FILTER), variant)
        }
    }

    @Test
    fun anUnknownAddressLeadsBackToTheCatalogue() = runComposeUiTest {
        var returned = 0
        val refusal = ServerRefusal(ErrorEnvelope(ErrorCode("error.404.categories_slug_not_found"), 404, ErrorParams(emptyMap())))
        show { CategoryScreen(CategoryState("nowhere", loading = false, error = CategoriesError.of(refusal)), {}, {}, { returned++ }, feed = null) }
        locale = "ru"
        waitForIdle()
        onNode(hasText("Вернуться в каталог")).performClick()
        waitForIdle()
        assertEquals(1, returned)
        assertEquals(listOf("categories.catalog.returned"), recorder.tracked.map { it.first })
    }

    @Test
    fun theTilesOfARowAreEquallyTall() = runComposeUiTest {
        val rows = listOf(category(1, "Books"), category(2, "Tools and materials for repair, building and the garden"), category(3, "Tea"))
        show { CategoryTileGrid(rows.map { CategoryEntry.Row(it) }, {}) }
        eachVariant { variant ->
            val tiles = rows.map { onNodeWithTag(CategoriesTestTags.entry(it.slug)).getUnclippedBoundsInRoot() }
            for (row in tiles.groupBy { it.top }.values) assertEquals(1, row.map { it.bottom }.toSet().size, "$variant: $tiles")
            assertTrue(tiles[0].top == tiles[1].top, "$variant: the long name stands beside a short one")
        }
    }
}
