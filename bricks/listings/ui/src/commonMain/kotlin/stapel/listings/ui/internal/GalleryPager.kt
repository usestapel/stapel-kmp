package stapel.listings.ui.internal

import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

/** Where a strip of photos stands. */
@Stable
internal interface GalleryPosition {
    /** The photo nearest to the middle, also while the strip moves. */
    val current: Int

    /** The photo the strip came to rest on. */
    val settled: Int

    /** The photo the strip is on its way to; [settled] at rest. */
    val target: Int

    /** Moves the strip to [index], at once unless [animated]. */
    suspend fun turnTo(index: Int, animated: Boolean)
}

/**
 * A strip of photos: it follows the finger, comes to rest on the nearest photo, moves one photo per flick, and
 * leaves a vertical gesture to what is around it. The one place that knows how: a gallery of the substrate would
 * replace [Foundation].
 */
internal interface GalleryPager {
    /** The position of a strip of [count] photos; it survives leaving the screen and coming back. */
    @Composable
    fun rememberPosition(count: Int): GalleryPosition

    /** Draws the strip at [position], which came from [rememberPosition]. */
    @Composable
    fun Strip(position: GalleryPosition, modifier: Modifier, photo: @Composable (Int) -> Unit)

    /** Compose Foundation's pager. */
    object Foundation : GalleryPager {
        private class Position(val pager: PagerState) : GalleryPosition {
            override val current: Int get() = pager.currentPage
            override val settled: Int get() = pager.settledPage
            override val target: Int get() = pager.targetPage
            override suspend fun turnTo(index: Int, animated: Boolean) = if (animated) pager.animateScrollToPage(index) else pager.scrollToPage(index)
        }

        @Composable
        override fun rememberPosition(count: Int): GalleryPosition {
            val pager = rememberPagerState { count }
            return remember(pager) { Position(pager) }
        }

        @Composable
        override fun Strip(position: GalleryPosition, modifier: Modifier, photo: @Composable (Int) -> Unit) {
            val pager = (position as Position).pager
            HorizontalPager(
                pager,
                modifier,
                beyondViewportPageCount = 1,
                flingBehavior = PagerDefaults.flingBehavior(pager, PagerSnapDistance.atMost(1)),
                snapPosition = SnapPosition.Start,
            ) { photo(it) }
        }
    }
}
