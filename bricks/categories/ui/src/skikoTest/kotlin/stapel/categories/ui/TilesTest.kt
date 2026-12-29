package stapel.categories.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.CategoryShelf
import stapel.categories.presentation.CategoryState
import stapel.categories.presentation.ShelfState
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.image.ImageRequest
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelImages
import stapel.ui.PaneMeasure
import stapel.ui.StapelImageState
import stapel.ui.StapelImages
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.material3.StapelMaterialTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val LONG = "Недвижимость"

/** How the tiles share the width, and what a host puts under them. */
@OptIn(ExperimentalTestApi::class)
class TilesTest {
    private fun category(id: Int, name: String, icon: String? = null) =
        Category(id = id, name = name, nameIsKey = false, slug = "c$id", parentId = null, ancestorIds = emptyList(), childCount = 0, icon = icon)

    /** More than a row of a desktop window holds, one name of them long. */
    private val roots = (1..16).map { category(it, if (it == 3) LONG else "Дом") }

    private fun shelf(categories: List<Category> = roots) = ShelfState(CategoryShelf.Roots, categories, loading = false)

    private fun ComposeUiTest.show(width: Int, material: Boolean = false, content: @Composable () -> Unit) = setContent {
        val strings = remember { StapelStrings { initialLocale = "ru"; register(CoreUiBundle); register(CategoriesUiBundle) } }
        val layout = stapelLayout(StapelDefaultTokens, width.dp, platformTouchFloor = 48.dp)
        val body: @Composable () -> Unit = { Box(Modifier.fillMaxSize()) { content() } }
        if (material) StapelMaterialTheme(mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
        else StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
    }

    private fun ComposeUiTest.lines(text: String): Int {
        val results = mutableListOf<TextLayoutResult>()
        onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single().lineCount
    }

    private fun ComposeUiTest.tile(id: Int) = onNodeWithTag(CategoriesTestTags.entry("c$id")).getUnclippedBoundsInRoot()

    private fun ComposeUiTest.columns(count: Int = roots.size): Int = (1..count).map { tile(it).top }.let { tops -> tops.count { it == tops.first() } }

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun aLongWordIsOnOneLine(width: Int, material: Boolean) = runSkikoComposeUiTest(size = Size(width.toFloat(), 1600f), density = Density(1f)) {
        show(width, material) { CatalogScreen(shelf(), {}, {}, measure = PaneMeasure.Full) }
        assertEquals(1, lines(LONG), "in a tile of ${tile(3).width}")
        assertTrue(columns() > 1, "the grid is still a grid")
    }

    @Test
    fun aLongWordIsOnOneLineInADesktopWindow() = aLongWordIsOnOneLine(1280, material = false)

    @Test
    fun aLongWordIsOnOneLineInADesktopWindowWithMaterial() = aLongWordIsOnOneLine(1280, material = true)

    @Test
    fun aLongWordIsOnOneLineOnAPhone() = aLongWordIsOnOneLine(390, material = false)

    @Test
    fun aLongWordIsOnOneLineOnAPhoneWithMaterial() = aLongWordIsOnOneLine(390, material = true)

    /** The columns of the short names alone at 1000 dp, drawn by [grid]. */
    private fun columnsOf(expected: Int, grid: @Composable (List<CategoryEntry>) -> Unit) = runSkikoComposeUiTest(size = Size(1000f, 1600f), density = Density(1f)) {
        show(1000) { grid((1..16).map { CategoryEntry.Row(category(it, "Дом", icon = "/$it.webp")) }) }
        assertEquals(expected, columns())
    }

    @Test
    fun shortNamesKeepTheColumnsOfTheLeastWidth() = columnsOf(9) { CategoryTileGrid(it, {}) }

    @Test
    fun aHostMaySayHowWideATileIsAtLeast() = columnsOf(4) { CategoryTileGrid(it, {}, minTileWidth = 200.dp) }

    @Test
    fun aPictureLargerThanATileDoesNotWidenIt() = columnsOf(9) { entries ->
        val large = object : Painter() {
            override val intrinsicSize = Size(640f, 640f)
            override fun DrawScope.onDraw() = Unit
        }
        val images = object : StapelImages {
            @Composable
            override fun painter(source: String): Painter = large

            @Composable
            override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(large)
        }
        CompositionLocalProvider(LocalStapelImages provides images) { CategoryTileGrid(entries, {}) }
    }

    private fun page(content: @Composable () -> Unit, check: ComposeUiTest.() -> Unit) = runSkikoComposeUiTest(size = Size(390f, 1600f), density = Density(1f)) {
        show(390, content = content)
        check()
    }

    private fun ComposeUiTest.isUnderTheTiles(text: String, last: Int): Boolean =
        onNode(hasText(text), useUnmergedTree = true).getUnclippedBoundsInRoot().top >= tile(last).bottom

    @Test
    fun theHostsContentStandsUnderTheTilesOfTheCatalogue() = page({ CatalogScreen(shelf(), {}, {}, below = { StapelText("ours") }) }) {
        assertTrue(isUnderTheTiles("ours", roots.size))
    }

    @Test
    fun aCatalogueWithoutTilesDrawsNothingOfTheHosts() = page({ CatalogScreen(shelf(emptyList()), {}, {}, below = { StapelText("ours") }) }) {
        assertTrue(!shows("ours"))
    }

    private val root = category(1, "Сад").copy(childCount = 1)

    @Test
    fun theHostsContentStandsUnderTheTilesOfACategoryAndKnowsIt() = page({
        val state = CategoryState("c1", root, listOf(root), listOf(CategoryEntry.Row(category(2, "Дом"))), loading = false)
        CategoryScreen(state, {}, {}, {}, feed = null, below = { StapelText("ours of ${it.slug}") })
    }) {
        assertTrue(isUnderTheTiles("ours of c1", 2))
    }

    @Test
    fun aFeedHasNothingOfTheHostsUnderIt() = page({
        val leaf = category(3, "Дом").copy(parentId = 1, ancestorIds = listOf(1))
        CategoryScreen(CategoryState("c3", leaf, listOf(root, leaf), loading = false), {}, {}, {}, feed = { StapelText("items") }, below = { StapelText("ours") })
    }) {
        assertTrue(shows("items") && !shows("ours"))
    }

    @Test
    fun whatTheBrickWasToldReachesTheDefaultScreens() = page({
        val pages = BrickPages(minTileWidth = 300.dp, belowCatalog = { StapelText("ours") }, belowCategory = { StapelText("ours of ${it.slug}") })
        CompositionLocalProvider(LocalBrickPages provides pages) { DefaultCategoriesScreens.Catalog(shelf(), {}, {}) }
    }) {
        assertTrue(isUnderTheTiles("ours", roots.size))
        assertEquals(1, columns())
    }
}
