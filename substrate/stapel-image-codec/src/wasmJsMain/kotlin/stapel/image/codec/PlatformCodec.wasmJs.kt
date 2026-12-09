package stapel.image.codec

import stapel.image.ImageHeader
import stapel.image.ImageProbe
import stapel.image.ImageSource
import stapel.image.PixelSize

/**
 * The browser has no codec here yet: the browser decodes asynchronously (`createImageBitmap`,
 * `OffscreenCanvas.convertToBlob`), which the synchronous [Codec] cannot wait for. Every picture is
 * therefore kept as it is with `KeepReason.Undecodable` (the server, which decodes more, decides), the same
 * path a desktop takes for HEIC. Resizing, turning upright and dropping metadata before upload need the
 * suspending codec.
 */
internal actual fun platformCodec(): Codec = NoBrowserCodec

private object NoBrowserCodec : Codec {
    override fun probe(source: ImageSource, header: ImageHeader): ImageProbe? = null

    override fun render(source: ImageSource, probe: ImageProbe, target: PixelSize): Rendered? = null
}
