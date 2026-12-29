package stapel.categories.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.categories.catalog.BrowseStage
import stapel.categories.catalog.ChildControl
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.presentation.CategoryIntent
import stapel.categories.presentation.CategoryState
import stapel.categories.presentation.ShelfIntent
import stapel.categories.presentation.ShelfState
import stapel.categories.ui.internal.LongestWord
import stapel.categories.ui.internal.TileGrid
import stapel.categories.ui.internal.captionOf
import stapel.categories.ui.internal.pictureOf
import stapel.categories.ui.internal.rememberLongestWord
import stapel.categories.ui.internal.scrollsSideways
import stapel.i18n.StringKey
import stapel.image.Fit
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.PaneMeasure
import stapel.ui.StapelAsyncImage
import stapel.ui.StapelChip
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelSurface
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ChipKind
import stapel.ui.skin.SurfaceTone
import stapel.ui.stapelString

/** Room for a caption of two words at the default type size; the grid derives its columns from it. */
internal val TileMinWidth = 104.dp

/** A picture grows no further: a grid of few columns is a list of names with pictures, not of pictures. */
private val PictureMaxWidth = 160.dp

/** The text of a category: its name, translated when the server sent a key. */
@Composable
internal fun categoryName(category: Category): String =
    if (category.nameIsKey) stapelString(StringKey(category.name)) else category.name

/** The text of an entry: its name, translated when the server sent a key. */
@Composable
internal fun entryName(entry: CategoryEntry): String =
    if (entry.nameIsKey) stapelString(StringKey(entry.name)) else entry.name

/**
 * The top level of the catalogue (`categories.catalog`, `/c`): a grid of its categories.
 *
 * @param measure how wide the page may grow.
 * @param below the host's own content under the tiles, in the page's scroll; null (the default) and a page without tiles
 *   draw none. It does not scroll vertically itself.
 */
@Composable
public fun CatalogScreen(
    state: ShelfState,
    onIntent: (ShelfIntent) -> Unit,
    onOpen: (Category) -> Unit,
    modifier: Modifier = Modifier,
    measure: PaneMeasure = PaneMeasure.Reading,
    below: (@Composable () -> Unit)? = null,
) {
    StapelPage(modifier.testTag(CategoriesTestTags.CATALOG), measure = measure) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            StapelScreenTitle(stapelString(CategoriesStrings.CatalogTitle))
            val error = state.error
            when {
                state.categories.isNotEmpty() -> {
                    CategoryTileGrid(state.categories.map { CategoryEntry.Row(it) }, onOpen)
                    below?.invoke()
                }
                error != null -> ErrorState(
                    error,
                    retry = TrackedAction({ onIntent(ShelfIntent.Refresh) }, CategoriesUiEvents.LoadRetried.with("screen" to "catalog")),
                    testTag = CategoriesTestTags.ERROR,
                )
                state.loading -> StapelProgress(modifier = Modifier.fillMaxWidth())
                else -> EmptyState(stapelString(CategoriesStrings.CatalogEmpty))
            }
        }
    }
}

/**
 * One category (`categories.category`, `/c/:slug`). A root with children is a second grid of tiles; every
 * other category is the host's [feed] under the path to it and a filter of its children.
 *
 * @param measure how wide the page may grow, the feed included.
 * @param below the host's own content under the tiles of a root and a failed refresh of them, in the page's scroll,
 *   given that root; null (the default), a page without tiles and a page with a [feed] draw none. It does not scroll
 *   vertically itself.
 */
@Composable
public fun CategoryScreen(
    state: CategoryState,
    onIntent: (CategoryIntent) -> Unit,
    onOpen: (Category) -> Unit,
    onCatalog: () -> Unit,
    feed: CategoryFeedSlot?,
    modifier: Modifier = Modifier,
    measure: PaneMeasure = PaneMeasure.Reading,
    below: (@Composable (Category) -> Unit)? = null,
) {
    val category = state.category
    val feeding = category != null && feed != null && state.stage == BrowseStage.Feed
    StapelPage(modifier.testTag(CategoriesTestTags.CATEGORY), measure = measure, scrollable = !feeding) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            when {
                state.notFound -> UnknownCategory(onCatalog)
                category == null && state.error != null -> Failure(state, onIntent)
                category == null -> StapelProgress(modifier = Modifier.fillMaxWidth())
                else -> {
                    StapelScreenTitle(categoryName(category))
                    CategoryPath(state.trail.dropLast(1), onOpen)
                    if (state.stage == BrowseStage.Tiles) {
                        when {
                            state.entries.isNotEmpty() -> CategoryTileGrid(state.entries, onOpen)
                            state.entriesLoading -> StapelProgress(modifier = Modifier.fillMaxWidth())
                            state.error == null -> EmptyState(stapelString(CategoriesStrings.NoSubcategories))
                        }
                    } else if (state.entries.isNotEmpty()) {
                        CategoryFilter(state, onIntent, onOpen)
                    }
                    if (state.error != null) Failure(state, onIntent)
                    // After a failed refresh too: what went wrong with the tiles stands by the tiles.
                    if (state.stage == BrowseStage.Tiles && state.entries.isNotEmpty()) below?.invoke(category)
                }
            }
        }
        if (feeding) feed.Feed(CategoryFeed(category, state.selected))
    }
}

@Composable
private fun Failure(state: CategoryState, onIntent: (CategoryIntent) -> Unit) {
    val error = state.error ?: return
    ErrorState(
        error,
        retry = TrackedAction({ onIntent(CategoryIntent.Refresh) }, CategoriesUiEvents.LoadRetried.with("screen" to "category")),
        testTag = CategoriesTestTags.ERROR,
    )
}

@Composable
private fun UnknownCategory(onCatalog: () -> Unit) {
    EmptyState(
        stapelString(CategoriesStrings.UnknownSlug),
        description = stapelString(CategoriesStrings.UnknownSlugHint),
        action = ButtonSpec(
            stapelString(CategoriesStrings.BackToCatalog), onCatalog,
            testTag = CategoriesTestTags.BACK_TO_CATALOG, event = CategoriesUiEvents.CatalogReturned,
        ),
    )
}

/** The ancestors of a category, each opening its own page; nothing for a root. */
@Composable
private fun CategoryPath(ancestors: List<Category>, onOpen: (Category) -> Unit) {
    if (ancestors.isEmpty()) return
    Row(Modifier.fillMaxWidth().scrollsSideways(), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
        for (ancestor in ancestors) {
            StapelChip(
                categoryName(ancestor),
                onClick = { onOpen(ancestor) },
                testTag = CategoriesTestTags.entry(ancestor.slug),
                event = CategoriesUiEvents.CategoryOpened.with("slug" to ancestor.slug, "from" to "path"),
            )
        }
    }
}

/** The children of a category as a filter over its feed: a value narrows it, a subcategory opens. */
@Composable
private fun CategoryFilter(state: CategoryState, onIntent: (CategoryIntent) -> Unit, onOpen: (Category) -> Unit) {
    // The axis is named only where the children are its values; the name is a translation key.
    state.category?.axisLabel?.takeIf { state.control == ChildControl.Segmented }?.let { label ->
        StapelText(stapelString(StringKey(label)), style = StapelTheme.type.label)
    }
    Row(
        Modifier.fillMaxWidth().scrollsSideways().testTag(CategoriesTestTags.FILTER),
        horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2),
    ) {
        if (state.entries.any { it is CategoryEntry.Value }) {
            StapelChip(
                stapelString(CategoriesStrings.All),
                kind = ChipKind.Choice,
                selected = state.selected == null,
                onClick = { onIntent(CategoryIntent.Select(null)) },
                testTag = CategoriesTestTags.ALL,
                event = CategoriesUiEvents.ValueSelected.with("value" to "all"),
            )
        }
        for (entry in state.entries) {
            when (entry) {
                is CategoryEntry.Value -> StapelChip(
                    entryName(entry),
                    kind = ChipKind.Choice,
                    selected = state.selected == entry,
                    onClick = { onIntent(CategoryIntent.Select(entry)) },
                    testTag = CategoriesTestTags.value(entry.value),
                    event = CategoriesUiEvents.ValueSelected.with("value" to entry.value),
                )
                is CategoryEntry.Row -> SubcategoryChip(entry.category, onOpen)
                is CategoryEntry.Link -> SubcategoryChip(entry.target, onOpen)
            }
        }
    }
}

@Composable
private fun SubcategoryChip(category: Category, onOpen: (Category) -> Unit) {
    StapelChip(
        categoryName(category),
        onClick = { onOpen(category) },
        testTag = CategoriesTestTags.entry(category.slug),
        event = CategoriesUiEvents.CategoryOpened.with("slug" to category.slug, "from" to "filter"),
    )
}

/**
 * A grid of category tiles: the picture over the name, on a plain surface of the skin with no gradient or
 * pattern behind it; the tiles of a row are equally tall. There are as many columns as fit. When a word of a caption
 * does not fit its tile, the captions of the grid become a little smaller together (not for a person who enlarged the
 * system's font), and when that is not enough there are fewer columns. Entries with no category behind them (values)
 * are not drawn: they are a filter.
 *
 * @param entries the entries, in display order.
 * @param onOpen opens a category.
 * @param minTileWidth the least width of a tile; 104 dp, or what `di.CategoriesBrick` was given on the brick's pages.
 */
@Composable
public fun CategoryTileGrid(
    entries: List<CategoryEntry>,
    onOpen: (Category) -> Unit,
    modifier: Modifier = Modifier,
    minTileWidth: Dp = LocalBrickPages.current.minTileWidth,
) {
    val categories = categoriesOf(entries)
    val space = StapelTheme.spacing.s2
    val longest = rememberLongestWord(categories.map { categoryName(it) }, StapelTheme.type.label)
    TileGrid(categories, minTileWidth, spacing = space, padding = space, longest, modifier.fillMaxWidth()) { CategoryTile(it, longest, onOpen) }
}

/** The categories behind [entries]; a value has none. */
internal fun categoriesOf(entries: List<CategoryEntry>): List<Category> = entries.mapNotNull { entry ->
    when (entry) {
        is CategoryEntry.Row -> entry.category
        is CategoryEntry.Link -> entry.target
        is CategoryEntry.Value -> null
    }
}

@Composable
private fun CategoryTile(category: Category, longest: LongestWord, onOpen: (Category) -> Unit) {
    val name = categoryName(category)
    val image = category.icon?.let { LocalCategoryImages.current.image(it) }
    StapelSurface(
        tone = SurfaceTone.Sunken,
        onClick = { onOpen(category) },
        testTag = CategoriesTestTags.entry(category.slug),
        event = CategoriesUiEvents.CategoryOpened.with("slug" to category.slug, "from" to "tile"),
    ) {
        Column(
            Modifier.fillMaxSize().heightIn(min = StapelTheme.layout.minTouchTarget).padding(StapelTheme.spacing.s2),
            // Pictures of one row stand on one line however long the names are.
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1, if (image == null) Alignment.CenterVertically else Alignment.Top),
        ) {
            if (image != null) StapelAsyncImage(image, contentDescription = null, modifier = Modifier.pictureOf(PictureMaxWidth), fit = Fit.Contain, aspectRatio = 1f)
            StapelText(name, Modifier.captionOf(longest).fillMaxWidth(), style = StapelTheme.type.label, textAlign = TextAlign.Center)
        }
    }
}
