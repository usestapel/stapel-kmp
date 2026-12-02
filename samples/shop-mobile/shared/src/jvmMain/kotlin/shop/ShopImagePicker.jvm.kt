package shop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.io.asSource
import stapel.image.ImageSource
import stapel.ui.PickedImage
import stapel.ui.StapelImagePicker
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/** Desktop: the system file dialog (AWT, modal on the UI thread), pictures only, several when asked. */
@Composable
actual fun platformImagePicker(): StapelImagePicker = DesktopImagePicker

private object DesktopImagePicker : StapelImagePicker {
    override val available: Boolean get() = true

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit {
        val latest by rememberUpdatedState(onPicked)
        return remember(max) {
            {
                val dialog = FileDialog(null as Frame?, "Choose pictures", FileDialog.LOAD).apply {
                    isMultipleMode = max > 1
                    setFilenameFilter { _, name -> imageContentType(name) != null }
                    isVisible = true
                }
                latest(dialog.files.orEmpty().take(max).map { it.picked() })
            }
        }
    }
}

private fun File.picked(): PickedImage = PickedImage(
    source = ImageSource(name, imageContentType(name), length()) { inputStream().asSource() },
    preview = toURI().toString(),
)
