package stapel.search.ui.internal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.flow.distinctUntilChanged
import stapel.search.ui.SearchTestTags
import stapel.ui.StapelTheme

/** Cells left below the last visible one when the next page is asked for. */
private const val PREFETCH = 6

/** The grid of paged results. The one place that knows how it is laid out: a grid of the substrate would replace [Foundation]. */
internal interface PagedGrid {
    /**
     * Draws [items] in as many columns of at least [minCell] as fit, then [footer] across all of them.
     *
     * @param resetKey the grid goes back to its top when this changes.
     * @param head rows over the items that scroll with them.
     * @param contentPadding the room kept free around everything.
     * @param rail what stands beside the rows and scrolls with them, null for nothing: a start padding of [contentPadding]
     *   wide enough for it is the caller's to give.
     * @param canLoadMore whether [onLoadMore] is wanted; it is called when the end comes near.
     */
    @Composable
    fun <T : Any> Grid(
        items: List<T>,
        key: (T) -> String,
        minCell: Dp,
        resetKey: Any?,
        canLoadMore: Boolean,
        onLoadMore: () -> Unit,
        modifier: Modifier,
        footer: @Composable () -> Unit,
        head: LazyGridScope.() -> Unit,
        contentPadding: PaddingValues,
        rail: Rail?,
        item: @Composable (T) -> Unit,
    )

    /**
     * What stands [start] away from the edge beside the rows, [width] wide, [top] under the edge while nothing is scrolled.
     *
     * @property first drawn over the first row, which only keeps its room: the keyboard and a screen reader come to it
     *   before what stands beside, and to the rows after that.
     */
    class Rail(val start: Dp, val width: Dp, val top: Dp, val first: @Composable () -> Unit, val content: @Composable () -> Unit)

    /** Compose Foundation's lazy grid. */
    object Foundation : PagedGrid {
        @Composable
        override fun <T : Any> Grid(
            items: List<T>,
            key: (T) -> String,
            minCell: Dp,
            resetKey: Any?,
            canLoadMore: Boolean,
            onLoadMore: () -> Unit,
            modifier: Modifier,
            footer: @Composable () -> Unit,
            head: LazyGridScope.() -> Unit,
            contentPadding: PaddingValues,
            rail: Rail?,
            item: @Composable (T) -> Unit,
        ) {
            val grid = rememberLazyGridState()
            var shown by remember { mutableStateOf(resetKey) }
            // Before the new rows are laid out: a lazy grid would follow the row it stood on to its new place.
            if (shown != resetKey) SideEffect {
                grid.requestScrollToItem(0)
                shown = resetKey
            }
            val wanted by rememberUpdatedState(canLoadMore)
            val loadMore by rememberUpdatedState(onLoadMore)
            LaunchedEffect(grid) {
                snapshotFlow {
                    val last = grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                    last != null && last >= grid.layoutInfo.totalItemsCount - 1 - PREFETCH && wanted
                }.distinctUntilChanged().collect { near -> if (near) loadMore() }
            }
            val gap = StapelTheme.spacing.s2
            val travel = rememberGridTravel()
            Box(if (rail == null) modifier else modifier.clipToBounds()) {
                // Placed in the order the keyboard and a screen reader go: the first row, what stands beside, the results.
                if (rail != null) GridFirst(grid, travel, contentPadding, rail.first)
                if (rail != null) GridRail(grid, travel, rail.start, rail.width, rail.top, rail.content)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minCell),
                    modifier = Modifier.fillMaxSize().testTag(SearchTestTags.GRID),
                    state = grid,
                    contentPadding = contentPadding,
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    head()
                    items(items, key = key) { item(it) }
                    item(key = "stapel.search.footer", span = { GridItemSpan(maxLineSpan) }) { footer() }
                    if (rail != null) item(key = RAIL_END, span = { GridItemSpan(maxLineSpan) }) {
                        Spacer(Modifier.height(with(LocalDensity.current) { railFiller(grid, travel).toDp() }))
                    }
                }
            }
        }
    }
}
