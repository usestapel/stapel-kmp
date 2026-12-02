package stapel.cdn.media

import stapel.cdn.api.CdnApi
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia

/**
 * stapel-cdn's [MediaUploader] over the generated [CdnApi]: [MediaPurpose.Avatar] goes to the avatar
 * upload (`POST /cdn/api/v1/upload/avatar/`), [MediaPurpose.Image] to the general image upload
 * (`POST /cdn/api/v1/upload/image/`, the file as a binary part, the asset type [imageType] or, when
 * null, the deployment's default), [MediaPurpose.Audio] to the audio upload
 * (`POST /cdn/api/v1/upload/audio/`, stored as sent); the stored reference is the answer's content
 * `prefix` (`<type>/<sha256>`; an audio answer's `ref`, `audio/<sha256>`), tagged with source
 * [SOURCE]. Upload progress is the transport's (`OperationCall.onProgress`). Any other purpose is refused before anything is sent
 * ([IllegalArgumentException]).
 *
 * @param imageType the stapel-cdn asset type (`STAPEL_CDN['ASSET_TYPES']`) images are stored as;
 *   required by a deployment with several types and no `DEFAULT_UPLOAD_TYPE`.
 */
public class CdnMediaUploader(private val api: CdnApi, private val imageType: String? = null) : MediaUploader {
    /**
     * Uploads [file] to the endpoint of [purpose]; the answer's `image.prefix` (a picture) or
     * `audio.ref` (audio) comes back as the reference.
     */
    override suspend fun upload(
        purpose: MediaPurpose,
        file: FilePart,
        onProgress: ((sent: Long, total: Long?) -> Unit)?,
    ): StapelResult<StoredMedia, StapelError> = when (purpose) {
        MediaPurpose.Avatar -> api.uploadAvatar(file, onProgress).stored { it.image.prefix }
        MediaPurpose.Image -> api.uploadImage(file, imageType, onProgress).stored { it.image.prefix }
        MediaPurpose.Audio -> uploadAudio(api, file, onProgress)
        else -> throw IllegalArgumentException("stapel-cdn has no upload for purpose '${purpose.value}'")
    }

    /** Constants. */
    public companion object {
        /** The `source` tag of a stapel-cdn reference. */
        public const val SOURCE: String = "cdn"
    }
}

/** `POST /cdn/api/v1/upload/audio/`: the recording as sent; the answer's `audio.ref` is the reference. */
internal suspend fun uploadAudio(
    api: CdnApi,
    file: FilePart,
    onProgress: ((sent: Long, total: Long?) -> Unit)?,
): StapelResult<StoredMedia, StapelError> = api.uploadAudio(file, onProgress).stored { it.audio.ref }

private inline fun <T, E : StapelError> StapelResult<T, E>.stored(ref: (T) -> String): StapelResult<StoredMedia, StapelError> = when (this) {
    is StapelResult.Ok -> StapelResult.Ok(StoredMedia(ref(value), CdnMediaUploader.SOURCE))
    is StapelResult.Err -> this
}
