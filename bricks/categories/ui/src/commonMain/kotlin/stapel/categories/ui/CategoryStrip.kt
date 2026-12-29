package stapel.categories.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.ui.internal.rememberLongestWord
import stapel.categories.ui.internal.scrollsSideways
import stapel.image.Fit
import stapel.ui.StapelAsyncImage
import stapel.ui.StapelProgress
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.skin.ProgressKind
import stapel.ui.skin.SkeletonShape
import stapel.ui.stapelFocusRing
import stapel.ui.tracked

/** A tile at the default type size; one longer word makes the tiles of its strip wider, up to [StripTileMost]. */
private val StripTileWidth = 92.dp
private val StripTileMost = 132.dp
private val StripPicture = 52.dp

/** A caption takes two lines at most. */
private const val CAPTION_LINES = 2

/**
 * Categories in a few short rows, for a page that is about something else (a home page over its listings): the picture
 * over the name, with nothing drawn behind them. All of them fit the width when they can; otherwise the rows scroll
 * sideways together, filled from the top down, so the first categories are the ones in sight. The strip is as tall
 * whatever the names are. Entries with no category behind them (values) are not drawn.
 *
 * @param entries the entries, in display order.
 * @param onOpen opens a category.
 * @param rows how many rows at most.
 */
@Composable
public fun CategoryStrip(entries: List<CategoryEntry>, onOpen: (Category) -> Unit, modifier: Modifier = Modifier, rows: Int = 2) {
    require(rows > 0) { "a strip has at least one row" }
    val categories = categoriesOf(entries)
    if (categories.isEmpty()) return
    val longest = rememberLongestWord(categories.map { categoryName(it) }, StapelTheme.type.caption)
    val density = LocalDensity.current
    val beside = StapelTheme.spacing.s1 * 2
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Enlarged text and a long word need a wider tile, not a broken word.
        val scale = density.fontScale.coerceAtLeast(1f)
        val word = with(density) { (longest.width + 1).toDp() } + beside
        val least = word.coerceIn(StripTileWidth * scale, StripTileMost * scale)
        val fits = (maxWidth / least).toInt().coerceAtLeast(1)
        val needed = (categories.size + rows - 1) / rows
        if (needed <= fits) {
            val columns = minOf(fits, categories.size)
            val tile = maxWidth / columns
            Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
                for (row in categories.chunked(columns)) Row { for (category in row) StripTile(category, tile, onOpen) }
            }
        } else {
            val tile = cutTile(maxWidth, least)
            Row(Modifier.fillMaxWidth().scrollsSideways()) {
                for (column in categories.chunked(rows)) {
                    Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) { for (category in column) StripTile(category, tile, onOpen) }
                }
            }
        }
    }
}

/**
 * The place of a [CategoryStrip] whose categories are being read, as tall as [rows] rows of it.
 *
 * @param rows as many as the strip will have.
 */
@Composable
public fun CategoryStripPlaceholder(modifier: Modifier = Modifier, rows: Int = 2) {
    val least = StripTileWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = (maxWidth / least).toInt().coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            repeat(rows) {
                Row {
                    repeat(columns) {
                        TileFrame(this@BoxWithConstraints.maxWidth / columns, Modifier) {
                            StapelProgress(ProgressKind.Skeleton, Modifier.size(StripPicture), skeleton = SkeletonShape.Block)
                            Box(Modifier.captionHeight(), contentAlignment = Alignment.TopCenter) {
                                StapelProgress(ProgressKind.Skeleton, Modifier.width(StripPicture).height(StapelTheme.spacing.s3), skeleton = SkeletonShape.Block)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A tile of at least [least] of which a part stands at the end of [width]: a cut tile says that there are more. */
internal fun cutTile(width: Dp, least: Dp): Dp {
    val seen = width / least
    val whole = seen.toInt()
    return when {
        seen - whole in 0.25f..0.85f || whole < 1 -> least
        seen - whole > 0.85f -> width / (whole + 0.6f)
        whole == 1 -> least
        else -> width / (whole - 0.4f)
    }
}

@Composable
private fun StripTile(category: Category, width: Dp, onOpen: (Category) -> Unit) {
    val image = category.icon?.let { LocalCategoryImages.current.image(it) }
    val interaction = remember { MutableInteractionSource() }
    val shape = StapelTheme.shapes.md
    TileFrame(
        width,
        Modifier
            .clip(shape)
            .clickable(
                interactionSource = interaction, indication = null, role = Role.Button,
                onClick = tracked(CategoriesUiEvents.CategoryOpened.with("slug" to category.slug, "from" to "strip")) { onOpen(category) },
            )
            .testTag(CategoriesTestTags.entry(category.slug))
            .stapelFocusRing(interaction, shape),
    ) {
        // A category without a picture keeps its place: the names of a row stand on one line.
        Box(Modifier.size(StripPicture)) {
            if (image != null) StapelAsyncImage(image, contentDescription = null, modifier = Modifier.size(StripPicture), fit = Fit.Contain, aspectRatio = 1f)
        }
        Box(Modifier.captionHeight(), contentAlignment = Alignment.TopCenter) {
            StapelText(
                categoryName(category), style = StapelTheme.type.caption, textAlign = TextAlign.Center,
                maxLines = CAPTION_LINES, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TileFrame(width: Dp, modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        Modifier.width(width).then(modifier).padding(horizontal = StapelTheme.spacing.s1),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1),
    ) { content() }
}

@Composable
private fun Modifier.captionHeight(): Modifier =
    height(with(LocalDensity.current) { StapelTheme.type.caption.lineHeight.toDp() * CAPTION_LINES })
