package shop

import androidx.compose.runtime.Composable
import stapel.ui.PickedImage
import stapel.ui.StapelImagePicker

/** The web build has no picture picker yet: attach buttons are hidden ([StapelImagePicker.available] false). */
@Composable
actual fun platformImagePicker(): StapelImagePicker = NoWebImagePicker

private object NoWebImagePicker : StapelImagePicker {
    override val available: Boolean get() = false

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit = {}
}
