package stapel.listings.ui

import androidx.compose.runtime.Composable
import stapel.listings.ui.internal.GalleryViewer

/**
 * The photos of a listing full size, over the whole window, for a project's own page of a listing: dragged one by
 * one, turned by the arrow keys and the wheel, zoomed by a pinch, closed by a vertical drag.
 *
 * @param photos the references of the photos; one [LocalListingsImages] does not resolve is left out.
 * @param start the photo to begin at.
 * @param onPhoto told every photo it comes to.
 */
@Composable
public fun ListingPhotosViewer(photos: List<String>, start: Int, onPhoto: (Int) -> Unit, onClose: () -> Unit) {
    val images = photos.mapNotNull(LocalListingsImages.current::image)
    if (images.isNotEmpty()) GalleryViewer(images, start.coerceIn(images.indices), onPhoto, onClose)
}
