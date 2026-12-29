package stapel.categories.ui.demo

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.dp
import stapel.categories.error.CategoriesError
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.CategoryShelf
import stapel.categories.presentation.CategoryState
import stapel.categories.presentation.ShelfState
import stapel.categories.ui.CatalogScreen
import stapel.categories.ui.CategoriesUiBundle
import stapel.categories.ui.CategoryFeedSlot
import stapel.categories.ui.CategoryScreen
import stapel.categories.ui.categoriesErrorCatalogs
import stapel.image.ImageRequest
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.ServerRefusal
import stapel.result.TransportFailure
import stapel.result.text.ErrorTextResolver
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import stapel.ui.LocalStapelErrorText
import stapel.ui.LocalStapelImages
import stapel.ui.PaneMeasure
import stapel.ui.StapelImageState
import stapel.ui.StapelImages
import stapel.ui.StapelListItem
import stapel.ui.StapelTheme

private val ru = listOf(StoryState.Default, StoryState("ru", "Russian", locale = "ru"))

/** Wider than any measure but `PaneMeasure.Full` lets a page grow. */
private val desktop = listOf(StoryState("desktop", "Desktop window", width = 1440.dp))

private fun story(id: String, title: String, screen: String, states: List<StoryState> = emptyList(), content: @Composable StoryScope.() -> Unit): Story =
    Story(id, title, "Catalogue", StoryKind.Screen, states = states, covers = setOf(StoryTarget.Screen(screen)), content = content)

private fun category(id: Int, name: String, parent: Category? = null, children: Int = 0, expandBy: String? = null, axisLabel: String? = null) = Category(
    id = id, name = name, nameIsKey = false, slug = name.lowercase().replace(' ', '-'), parentId = parent?.id,
    ancestorIds = parent?.let { it.ancestorIds + it.id }.orEmpty(), childCount = children, expandBy = expandBy, axisLabel = axisLabel,
)

private val garden = category(1, "Garden", children = 4)
private val roots = listOf(
    garden, category(2, "Books", children = 3), category(3, "Music"), category(4, "Kitchen", children = 2),
    category(5, "Bicycles", children = 2), category(6, "Toys"),
)
private val tools = category(11, "Tools", garden, expandBy = "condition", axisLabel = "Condition")
private val gardenChildren = listOf(tools, category(12, "Plants", garden), category(13, "Furniture", garden), category(14, "Watering", garden))
private val conditions = listOf(
    CategoryEntry.Value("New", "new", mapOf("condition" to "new")),
    CategoryEntry.Value("Used", "used", mapOf("condition" to "used")),
)

/** What a host draws under the filter: its own items of the category, narrowed to the picked value. */
private val sampleFeed = CategoryFeedSlot { feed ->
    Column {
        for (item in listOf("Garden spade", "Pruning shears", "Watering can")) {
            StapelListItem(headline = item, supporting = feed.selected?.name ?: feed.category.name)
        }
    }
}

/** Draws every category picture as a role colour: stories load nothing. */
@Composable
private fun SamplePictures(content: @Composable () -> Unit) {
    val picture = ColorPainter(StapelTheme.colors.info)
    val images = object : StapelImages {
        @Composable
        override fun painter(source: String): Painter = picture

        @Composable
        override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(picture)
    }
    CompositionLocalProvider(LocalStapelImages provides images, content = content)
}

private val stories: List<Story> = listOf(
    story("catalog.ready", "Catalogue", "Catalog", ru) {
        CatalogScreen(ShelfState(CategoryShelf.Roots, roots, loading = false), { event(it.toString()) }, { event("open ${it.slug}") })
    },
    story("catalog.full", "Catalogue over the whole window", "Catalog", desktop) {
        CatalogScreen(ShelfState(CategoryShelf.Roots, roots, loading = false), { event(it.toString()) }, { event("open ${it.slug}") }, measure = PaneMeasure.Full)
    },
    story("catalog.pictures", "Catalogue with pictures", "Catalog") {
        SamplePictures {
            val pictured = roots.map { it.copy(icon = "/media/${it.slug}.webp") }
            CatalogScreen(ShelfState(CategoryShelf.Roots, pictured, loading = false), { event(it.toString()) }, { event("open ${it.slug}") })
        }
    },
    story("catalog.empty", "Catalogue, empty", "Catalog") {
        CatalogScreen(ShelfState(CategoryShelf.Roots, loading = false), { event(it.toString()) }, { event("open ${it.slug}") })
    },
    story("catalog.offline", "Catalogue, offline", "Catalog", ru) {
        CatalogScreen(
            ShelfState(CategoryShelf.Roots, loading = false, error = CategoriesError.of(TransportFailure.Offline("demo"))),
            { event(it.toString()) }, { event("open ${it.slug}") },
        )
    },
    story("category.tiles", "Category, a second level of tiles", "Category") {
        CategoryScreen(
            CategoryState("garden", garden, listOf(garden), gardenChildren.map { CategoryEntry.Row(it) }, loading = false),
            { event(it.toString()) }, { event("open ${it.slug}") }, { event("catalogue") }, feed = null,
        )
    },
    story("category.feed", "Category, the filter over a feed", "Category", ru) {
        CategoryScreen(
            CategoryState("tools", tools, listOf(garden, tools), conditions, selected = conditions[1], loading = false),
            { event(it.toString()) }, { event("open ${it.slug}") }, { event("catalogue") }, feed = sampleFeed,
        )
    },
    story("category.full", "Category over the whole window", "Category", desktop) {
        CategoryScreen(
            CategoryState("tools", tools, listOf(garden, tools), conditions, selected = conditions[1], loading = false),
            { event(it.toString()) }, { event("open ${it.slug}") }, { event("catalogue") }, feed = sampleFeed, measure = PaneMeasure.Full,
        )
    },
    story("category.unknown", "Category, unknown address", "Category", ru) {
        val refusal = ServerRefusal(ErrorEnvelope(ErrorCode("error.404.categories_slug_not_found"), 404, ErrorParams(emptyMap())))
        CategoryScreen(
            CategoryState("nowhere", loading = false, error = CategoriesError.of(refusal)),
            { event(it.toString()) }, { event("open ${it.slug}") }, { event("catalogue") }, feed = null,
        )
    },
)

/** The stories of the catalogue screens. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "categories",
    title = "Categories",
    stories = stories,
    environment = StoryEnvironment(
        bundles = listOf(CategoriesUiBundle),
        locales = listOf("en", "ru"),
        provide = { content ->
            CompositionLocalProvider(LocalStapelErrorText provides ErrorTextResolver(categoriesErrorCatalogs())) { content() }
        },
    ),
)
