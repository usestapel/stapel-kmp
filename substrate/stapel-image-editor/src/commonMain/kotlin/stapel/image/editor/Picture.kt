package stapel.image.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.decodeToImageBitmap
import stapel.image.ImageSource
import stapel.image.PixelSize
import stapel.image.edit.ImageEditRenderer

/**
 * A picture ready to edit: the pristine [source] (what an export starts from), an upright working
 * copy to draw on screen and the source's upright size at full resolution.
 *
 * @property source the picked file, untouched.
 * @property bitmap the upright working copy ([ImageEditRenderer.workingCopy]); any resolution.
 * @property display the source's upright size at full resolution ([stapel.image.edit.ImageEdit.source]).
 */
@Immutable
public class EditablePicture(public val source: ImageSource, public val bitmap: ImageBitmap, public val display: PixelSize) {
    /** Debug form. */
    override fun toString(): String = "EditablePicture(${source.fileName}, $display, copy ${bitmap.width}x${bitmap.height})"
}

/** Loading a picture for editing. */
public sealed interface PictureLoad {
    /** Decoding. */
    public data object Loading : PictureLoad

    /**
     * Ready.
     *
     * @property picture the picture.
     */
    public data class Ready(val picture: EditablePicture) : PictureLoad

    /** This device cannot decode it: offer to send it as it is, without the editor. */
    public data object Failed : PictureLoad
}

/** Loads [source] through [renderer]'s bounded working copy; [PictureLoad.Loading] until it is decoded. */
@Composable
public fun rememberEditablePicture(source: ImageSource, renderer: ImageEditRenderer): PictureLoad {
    val load by produceState<PictureLoad>(PictureLoad.Loading, source, renderer) {
        value = try {
            val copy = renderer.workingCopy(source)
            if (copy == null) PictureLoad.Failed else PictureLoad.Ready(EditablePicture(source, copy.bytes.decodeToImageBitmap(), copy.display))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            PictureLoad.Failed
        }
    }
    return load
}
