package stapel.categories.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import stapel.categories.error.CategoriesError
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.CategoryShelf
import stapel.categories.presentation.CategoryState
import stapel.categories.presentation.ShelfState
import stapel.categories.ui.internal.LEAST_CAPTION_SCALE
import stapel.categories.ui.internal.TileFit
import stapel.categories.ui.internal.fitTiles
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.image.ImageRequest
import stapel.result.TransportFailure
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
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val LONG = "Недвижимость"

/** Wider than a third of a phone in any font, narrower than half of it. */
private const val LONGER = "Автопринадлежности"

/** How the tiles share the width, and what a host puts under them. */
@OptIn(ExperimentalTestApi::class)
class TilesTest {
    private fun category(id: Int, name: String, icon: String? = null) =
        Category(id = id, name = name, nameIsKey = false, slug = "c$id", parentId = null, ancestorIds = emptyList(), childCount = 0, icon = icon)

    /** More than a row of a desktop window holds, one name of them long. */
    private val roots = (1..16).map { category(it, if (it == 3) LONG else "Дом") }

    private fun shelf(categories: List<Category> = roots) = ShelfState(CategoryShelf.Roots, categories, loading = false)

    private fun ComposeUiTest.show(width: Int, material: Boolean = false, fontScale: Float = 1f, content: @Composable () -> Unit) = setContent {
        val strings = remember { StapelStrings { initialLocale = "ru"; register(CoreUiBundle); register(CategoriesUiBundle) } }
        val layout = stapelLayout(StapelDefaultTokens, width.dp, platformTouchFloor = 48.dp)
        val density = Density(LocalDensity.current.density, fontScale)
        val body: @Composable () -> Unit = { CompositionLocalProvider(LocalDensity provides density) { Box(Modifier.fillMaxSize()) { content() } } }
        if (material) StapelMaterialTheme(mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
        else StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
    }

    private fun layoutOf(node: SemanticsNode): TextLayoutResult =
        mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()

    private fun ComposeUiTest.lines(text: String): Int = layoutOf(onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode()).lineCount

    /** The sizes the captions of [names] are drawn at, as shares of their style's size. */
    private fun ComposeUiTest.captionSizes(vararg names: String): List<Float> = names.flatMap { name ->
        onAllNodes(hasText(name), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.width / layoutOf(it).size.width }
    }

    private fun ComposeUiTest.tile(id: Int) = onNodeWithTag(CategoriesTestTags.entry("c$id")).getUnclippedBoundsInRoot()

    private fun ComposeUiTest.columns(count: Int = roots.size): Int = (1..count).map { tile(it).top }.let { tops -> tops.count { it == tops.first() } }

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun strip(width: Int, count: Int, fontScale: Float = 1f, check: ComposeUiTest.() -> Unit) =
        runSkikoComposeUiTest(size = Size(width.toFloat(), 800f), density = Density(1f)) {
            show(width, fontScale = fontScale) {
                Column {
                    CategoryStrip(roots.take(count).map { CategoryEntry.Row(it) }, { opened += it.id })
                    StapelText("under", Modifier.height(24.dp))
                    CategoryStripPlaceholder()
                    StapelText("under the place", Modifier.height(24.dp))
                }
            }
            check()
        }

    private val opened = mutableListOf<Int>()

    private fun ComposeUiTest.topOf(text: String) = onNode(hasText(text), useUnmergedTree = true).getUnclippedBoundsInRoot().top

    @Test
    fun aStripOnAPhoneIsTwoRowsThatScrollSideways() = strip(390, 16) {
        assertEquals(tile(1).left, tile(2).left, "filled from the top down")
        assertTrue(tile(2).top >= tile(1).bottom)
        assertEquals(tile(1).top, tile(3).top)
        assertTrue(tile(16).left > 390.dp, "the rest is beside, not below")
        assertEquals(1, lines(LONG), "a long word is on one line in a tile of ${tile(3).width}")
        val seen = 390.dp / tile(1).width
        assertTrue(seen - seen.toInt() in 0.2f..0.9f, "a cut tile at the edge says there are more: $seen are seen")
        assertTrue(topOf("under") < 200.dp, "short: ${topOf("under")}")
        assertEquals((topOf("under the place") - topOf("under")).value, topOf("under").value + 24f, 1f, "the place of a strip is as tall")
        onNodeWithTag(CategoriesTestTags.entry("c16")).performScrollTo().performClick()
        assertEquals(listOf(16), opened)
    }

    @Test
    fun aTileOfAStripIsNeverNarrowerAndIsCutAtTheEdge() {
        for (width in 280..800 step 7) for (least in listOf(92.dp, 101.dp, 132.dp)) {
            val tile = cutTile(width.dp, least)
            val part = width.dp / tile - (width.dp / tile).toInt()
            assertTrue(tile >= least, "$width, $least")
            assertTrue(part in 0.24f..0.86f, "$width, $least: ${width.dp / tile}")
        }
    }

    @Test
    fun aStripThatFitsIsSpreadOverTheWidth() = strip(1024, 16) {
        assertEquals(tile(1).top, tile(2).top, "read along the rows")
        assertTrue(tile(16).right <= 1024.dp)
        assertEquals(2, (1..16).map { tile(it).top }.distinct().size)
    }

    @Test
    fun aStripGrowsWithTheReadersText() = strip(390, 16, fontScale = 1.5f) { assertEquals(1, lines(LONG), "in a tile of ${tile(3).width}") }

    private fun aLongWordIsOnOneLine(width: Int, material: Boolean, word: String = LONG) = runSkikoComposeUiTest(size = Size(width.toFloat(), 1600f), density = Density(1f)) {
        val named = roots.map { if (it.name == LONG) it.copy(name = word) else it }
        show(width, material) { CatalogScreen(shelf(named), {}, {}, measure = PaneMeasure.Full) }
        assertEquals(1, lines(word), "in a tile of ${tile(3).width}")
        assertTrue(columns() > 1, "the grid is still a grid")
    }

    @Test
    fun aLongWordIsOnOneLineInADesktopWindow() = aLongWordIsOnOneLine(1280, material = false)

    @Test
    fun aLongWordIsOnOneLineInADesktopWindowWithMaterial() = aLongWordIsOnOneLine(1280, material = true)

    @Test
    fun aLongWordIsOnOneLineOnAPhone() = aLongWordIsOnOneLine(390, material = false, word = LONGER)

    @Test
    fun aLongWordIsOnOneLineOnAPhoneWithMaterial() = aLongWordIsOnOneLine(390, material = true, word = LONGER)

    /** A phone keeps its three columns: the captions give way, all of them alike and no further than they may. */
    private fun aPhoneKeepsThreeColumns(width: Int, material: Boolean) = runSkikoComposeUiTest(size = Size(width.toFloat(), 1600f), density = Density(1f)) {
        show(width, material) { CatalogScreen(shelf(), {}, {}) }
        val sizes = captionSizes(LONG, "Дом")
        val measured = "$width dp, material=$material: ${columns()} columns, a tile of ${tile(3).width}, captions at ${sizes.first()}"
        assertEquals(3, columns(), measured)
        assertEquals(1, lines(LONG), measured)
        assertTrue(sizes.all { it >= LEAST_CAPTION_SCALE - 0.01f && abs(it - sizes.first()) < 0.02f }, "$measured, all: $sizes")
    }

    @Test
    fun aNarrowPhoneKeepsThreeColumns() = aPhoneKeepsThreeColumns(360, material = false)

    @Test
    fun aNarrowPhoneKeepsThreeColumnsWithMaterial() = aPhoneKeepsThreeColumns(360, material = true)

    @Test
    fun aPhoneKeepsThreeColumns() = aPhoneKeepsThreeColumns(390, material = false)

    @Test
    fun aPhoneKeepsThreeColumnsWithMaterial() = aPhoneKeepsThreeColumns(390, material = true)

    /** Every caption below this node, as [captionSizes] has it, read where it stands: nothing is waited for. */
    private fun SemanticsNode.captionsNow(): List<Float> = children.flatMap { child ->
        val own = if (SemanticsActions.GetTextLayoutResult in child.config) listOf(child.boundsInRoot.width / layoutOf(child).size.width) else emptyList()
        own + child.captionsNow()
    }

    @Test
    fun otherCaptionsHaveTheirSizeInTheFirstFrameThatShowsThem() = runSkikoComposeUiTest(size = Size(360f, 1600f), density = Density(1f)) {
        // The other tiles are the very same: nothing but the size of their captions changes.
        val short = roots.map { if (it.name == LONG) it.copy(name = "Дом") else it }
        var shown by mutableStateOf(roots)
        var root: SemanticsNode? = null
        val frames = mutableListOf<List<Float>>()
        show(360) {
            // Reads what is shown, so every change of it draws this layer; the captions are looked at after they are drawn.
            Box(Modifier.drawWithContent { drawContent(); if (shown.isNotEmpty()) root?.let { frames += it.captionsNow() } }) {
                CategoryTileGrid(shown.map { CategoryEntry.Row(it) }, {})
            }
        }
        waitForIdle()
        root = onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val small = captionSizes(LONG).single()
        assertTrue(small < 0.99f, "the long word makes the captions smaller: $small")
        mainClock.autoAdvance = false
        for ((list, size) in listOf(short to 1f, roots to small, short to 1f)) {
            frames.clear()
            shown = list
            while (frames.isEmpty()) mainClock.advanceTimeByFrame()
            val first = frames.first()
            assertEquals(roots.size, first.size)
            assertTrue(first.all { abs(it - size) < 0.02f }, "$size expected in the first frame: $first")
        }
    }

    /** The three answers of the grid to a word, whatever font it is set in. */
    @Test
    fun captionsShrinkBeforeAColumnIsGivenUpAndNoFurtherThanTheyMay() {
        fun fit(needed: Int, least: Float = LEAST_CAPTION_SCALE) = fitTiles(width = 328, gap = 8, most = 3, needed = needed, inset = 16, least = least)
        assertEquals(TileFit(3, 104, 1f), fit(104), "it fits")
        assertEquals(TileFit(3, 104, 87f / 98f), fit(114), "88 % and a little more")
        assertEquals(TileFit(2, 160, 1f), fit(116), "less than 88 %: a column goes and the captions are whole again")
        assertEquals(TileFit(2, 160, 1f), fit(114, least = 1f), "an enlarged font does not shrink")
        assertEquals(TileFit(1, 328, 1f), fit(900), "nothing holds it")
    }

    @Test
    fun anEnlargedFontIsNotMadeSmaller() = runSkikoComposeUiTest(size = Size(390f, 1600f), density = Density(1f)) {
        show(390, fontScale = 1.1f) { CatalogScreen(shelf(), {}, {}) }
        assertTrue(captionSizes(LONG, "Дом").all { abs(it - 1f) < 0.01f }, "${captionSizes(LONG, "Дом")}")
        assertEquals(1, lines(LONG))
    }

    private val red = object : StapelImages {
        @Composable
        override fun painter(source: String): Painter = ColorPainter(Color.Red)

        @Composable
        override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(ColorPainter(Color.Red))
    }

    /** One tile a row, for [name] in a font of [fontScale]: its picture stays a picture, in the middle. */
    private fun aLoneTileKeepsItsPicture(name: String, fontScale: Float) = runSkikoComposeUiTest(size = Size(390f, 1600f), density = Density(1f)) {
        val pictured = listOf(category(1, name, icon = "/1.webp"), category(2, "Дом", icon = "/2.webp"))
        show(390, fontScale = fontScale) { CompositionLocalProvider(LocalStapelImages provides red) { CatalogScreen(shelf(pictured), {}, {}) } }
        assertEquals(1, columns(2))
        val pixels = onNodeWithTag(CategoriesTestTags.entry("c1")).captureToImage().toPixelMap()
        // Right under the tile's padding and the picture's first pixels.
        val row = (0 until pixels.width).filter { pixels[it, 20] == Color.Red }
        assertEquals(160, row.size, "the picture is ${row.size} px of ${pixels.width}")
        assertTrue(abs(row.first() - (pixels.width - 1 - row.last())) <= 1, "${row.first()}..${row.last()} of ${pixels.width}")
        val column = (0 until pixels.height).count { pixels[pixels.width / 2, it] == Color.Red }
        assertEquals(160, column, "square")
        assertTrue(pixels.height - column < pixels.width, "no blank room is kept for a wider picture: ${pixels.height}")
    }

    @Test
    fun aFontTwiceAsLargeKeepsThePictureOfALoneTile() = aLoneTileKeepsItsPicture(LONG, fontScale = 2f)

    @Test
    fun aWordWiderThanTheScreenKeepsThePictureOfALoneTile() = aLoneTileKeepsItsPicture(LONG.repeat(5), fontScale = 1f)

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
    fun aFailedRefreshStandsByTheTilesAndNotUnderTheHostsContent() = page({
        val state = CategoryState(
            "c1", root, listOf(root), listOf(CategoryEntry.Row(category(2, "Дом"))), loading = false,
            error = CategoriesError.of(TransportFailure.Offline("test")),
        )
        CategoryScreen(state, {}, {}, {}, feed = null, below = { StapelText("ours") })
    }) {
        val error = onNodeWithTag(CategoriesTestTags.ERROR).getUnclippedBoundsInRoot()
        assertTrue(error.top >= tile(2).bottom && isUnderTheTiles("ours", 2), "$error")
        assertTrue(onNode(hasText("ours"), useUnmergedTree = true).getUnclippedBoundsInRoot().top >= error.bottom, "$error")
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
