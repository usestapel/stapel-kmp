package stapel.image.edit

import stapel.image.DownscalePolicy
import stapel.image.ImageFormat
import stapel.image.ImageSource
import stapel.image.KeepReason
import stapel.image.PixelSize
import stapel.image.PreparedImage

/**
 * An upright copy of a picture for the editor to show, at most [EditGeometry.WORKING_LONG_EDGE] on
 * its long side. It is never uploaded.
 *
 * @property display the source's upright size at full resolution (what [ImageEdit.source] is).
 * @property size this copy's size.
 * @property format the encoding of [bytes] (JPEG, or PNG when the picture has transparency).
 * @property bytes the encoded copy.
 */
public class WorkingCopy(
    public val display: PixelSize,
    public val size: PixelSize,
    public val format: ImageFormat,
    public val bytes: ByteArray,
) {
    /** Debug form. */
    override fun toString(): String = "WorkingCopy(display=$display, size=$size, $format, ${bytes.size} bytes)"
}

/**
 * The platform half of the editor: a bounded working copy to edit on, and the export of an edit
 * onto the pristine source. Declared here, implemented by `stapel-image-codec`'s
 * `PlatformImageEditRenderer` (Android Canvas, iOS CoreGraphics, desktop Java2D) and installed by the
 * app; UI compiles against this interface only.
 */
public interface ImageEditRenderer {
    /**
     * The upright copy of [source] the editor shows, at most [maxLongEdge] on its long side; null
     * when this device cannot decode it.
     */
    public suspend fun workingCopy(source: ImageSource, maxLongEdge: Int = EditGeometry.WORKING_LONG_EDGE): WorkingCopy?

    /**
     * [edit] applied to [source]: decoded bounded to the working resolution, turned, mirrored,
     * cropped, marked, sized by [outputSize] under [policy] (inside the upload box) and encoded once
     * with no metadata — JPEG at the policy's quality (stepping down while above
     * [DownscalePolicy.keepUnderBytes], so the uploader keeps it as it is), or PNG when the picture
     * has real transparency. An [ImageEdit.isEmpty] edit of a picture inside the [policy]'s box
     * returns the original untouched ([KeepReason.Unedited]); a larger one is drawn down to the box
     * (an avatar policy holds an uncropped square photo to its size). An undecodable source returns it
     * untouched with [KeepReason.Undecodable].
     */
    public suspend fun render(source: ImageSource, edit: ImageEdit, policy: DownscalePolicy = DownscalePolicy.FullHd): PreparedImage
}
