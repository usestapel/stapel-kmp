package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import stapel.image.ImageSource

/**
 * A picture the person picked: the file for the upload queue and what to draw meanwhile.
 *
 * @property source the picked bytes, as an upload queue takes them (`stapel-cdn`'s `UploadQueue.add`,
 *   a brick's own seam over `stapel.wire.MediaUploader`).
 * @property preview a source [LocalStapelImages] can draw at once (a `file://` or `content://` URI the
 *   app's loader understands), or null: the caller draws a neutral box until the server's picture.
 * @property width the picture's pixel width as it will be seen (after its orientation), when known.
 * @property height the picture's pixel height, when known.
 */
@Immutable
public class PickedImage(
    public val source: ImageSource,
    public val preview: String? = null,
    public val width: Int? = null,
    public val height: Int? = null,
) {
    /** Debug form. */
    override fun toString(): String = "PickedImage($source, preview=$preview, ${width}x$height)"
}

/**
 * The picture-picking seam: a brick asks for pictures without knowing the platform. It lives here,
 * next to [LocalStapelImages], because the platform pickers need the composition (an Android activity
 * result launcher is registered while composed); the files it answers are `stapel-image`'s
 * [ImageSource], so they go to an upload queue unchanged. The app provides one through
 * [LocalStapelImagePicker]; the default, [None], offers nothing, and a caller then shows no attach
 * control at all — never a button that does nothing.
 */
@Stable
public interface StapelImagePicker {
    /** False: this picker offers nothing (hide the control that would open it). */
    public val available: Boolean

    /**
     * Remembers a launcher: calling it opens the platform picker for at most [max] pictures; [onPicked]
     * receives them in the order picked (empty when the person cancels). Call it from a click only.
     */
    @Composable
    public fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit

    /** The pictures on the clipboard (a desktop paste), or empty: the default reads nothing. */
    public suspend fun fromClipboard(): List<PickedImage> = emptyList()

    /**
     * Pictures that arrive without the launcher: dropped on the window or pasted into it (the browser picker
     * listens to the page while this flow is collected). A screen that takes pictures collects it while it is
     * shown; with no collector nothing is taken and the page keeps its own behaviour. The default: nothing.
     */
    public val arrivals: Flow<ArrivedImages> get() = emptyFlow()

    /** No picker: offers nothing. */
    public object None : StapelImagePicker {
        override val available: Boolean get() = false

        @Composable
        override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit = NOTHING
    }
}

private val NOTHING: () -> Unit = {}

/** How pictures reached [StapelImagePicker.arrivals]. */
public enum class ImageArrival {
    /** Dropped onto the window. */
    Dropped,

    /** Pasted (Ctrl/Cmd+V or the browser's paste). */
    Pasted,
}

/**
 * Pictures that arrived through [StapelImagePicker.arrivals], in the order the platform listed them.
 *
 * @property pictures the pictures (never empty).
 * @property via how they arrived.
 */
@Immutable
public class ArrivedImages(public val pictures: List<PickedImage>, public val via: ImageArrival) {
    /** Debug form. */
    override fun toString(): String = "ArrivedImages($via, ${pictures.size})"
}

/** The picture picker of the subtree; [StapelImagePicker.None] unless the app provides one. */
public val LocalStapelImagePicker: ProvidableCompositionLocal<StapelImagePicker> = staticCompositionLocalOf { StapelImagePicker.None }
