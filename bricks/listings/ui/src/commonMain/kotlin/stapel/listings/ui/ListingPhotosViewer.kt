package stapel.listings.ui

import androidx.compose.runtime.Composable
import stapel.listings.ui.internal.GalleryViewer
import stapel.listings.ui.internal.listingsImages

/**
 * The photos of a listing full size, over the whole window, for a project's own page of a listing: dragged one by
 * one, turned by the arrow keys and the wheel, zoomed by a pinch, closed by a vertical drag.
 *
 * @param photos the references of the photos; one [LocalListingsImages] does not resolve is left out.
 * @param start the photo to begin at, an index into [photos]; when that one is left out, the next that is not.
 * @param onPhoto told every photo it comes to, as an index into [photos].
 */
@Composable
public fun ListingPhotosViewer(photos: List<String>, start: Int, onPhoto: (Int) -> Unit, onClose: () -> Unit) {
    val images = listingsImages()
    val drawn = photos.withIndex().mapNotNull { (index, reference) -> images.image(reference)?.let { IndexedValue(index, it) } }
    if (drawn.isEmpty()) return
    val first = drawn.indexOfFirst { it.index >= start }.let { if (it < 0) drawn.lastIndex else it }
    GalleryViewer(drawn.map { it.value }, first, { onPhoto(drawn[it].index) }, onClose)
}
