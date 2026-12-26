package stapel.cdn.media

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import stapel.cdn.api.CdnApi
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.wire.ActiveAccount
import stapel.wire.CallAccount
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia

/**
 * stapel-cdn's [MediaUploader] over the generated [CdnApi]: [MediaPurpose.Avatar] goes to the avatar
 * upload (`POST /cdn/api/v1/upload/avatar/`), [MediaPurpose.Image] to the general image upload
 * (`POST /cdn/api/v1/upload/image/`, the file as a binary part, the asset type [imageType] or, when
 * null, the deployment's default; [MediaPurpose.image] names its own), [MediaPurpose.Audio] to the audio upload
 * (`POST /cdn/api/v1/upload/audio/`, stored as sent); the stored reference is the answer's content
 * `prefix` (`<type>/<sha256>`; an audio answer's `ref`, `audio/<sha256>`), tagged with source
 * [SOURCE]. Upload progress is the transport's (`OperationCall.onProgress`). Any other purpose is refused before anything is sent
 * ([IllegalArgumentException]).
 *
 * @param account who is signed in (`sessionModule()` binds it). An upload is the account's named by the calling
 *   coroutine's `CallAccount`, else the one signed in when [upload] is called; with neither nothing is sent
 *   ([TransportFailure.Unauthenticated]).
 * @param imageType the stapel-cdn asset type (`STAPEL_CDN['ASSET_TYPES']`) images are stored as;
 *   required by a deployment with several types and no `DEFAULT_UPLOAD_TYPE`.
 */
public class CdnMediaUploader(
    private val api: CdnApi,
    private val account: ActiveAccount,
    private val imageType: String? = null,
) : MediaUploader {
    /**
     * Uploads [file] to the endpoint of [purpose]; the answer's `image.prefix` (a picture) or
     * `audio.ref` (audio) comes back as the reference.
     */
    override suspend fun upload(
        purpose: MediaPurpose,
        file: FilePart,
        onProgress: ((sent: Long, total: Long?) -> Unit)?,
    ): StapelResult<StoredMedia, StapelError> {
        val type = purpose.assetType
        require(type != null || purpose in KNOWN) { "stapel-cdn has no upload for purpose '${purpose.value}'" }
        val maker = account.maker() ?: return StapelResult.Err(TransportFailure.Unauthenticated(null))
        return withContext(maker) {
            when (purpose) {
                MediaPurpose.Avatar -> api.uploadAvatar(file, onProgress).stored { it.image.prefix }
                MediaPurpose.Audio -> uploadAudio(api, file, onProgress)
                else -> api.uploadImage(file, type ?: imageType, onProgress).stored { it.image.prefix }
            }
        }
    }

    /** Constants. */
    public companion object {
        /** The `source` tag of a stapel-cdn reference. */
        public const val SOURCE: String = "cdn"

        private val KNOWN = setOf(MediaPurpose.Avatar, MediaPurpose.Image, MediaPurpose.Audio)
    }
}

/** Whose upload a call made now is: the calling coroutine's account, else the one signed in; null = nobody's. */
internal suspend fun ActiveAccount.maker(): CallAccount? = currentCoroutineContext()[CallAccount] ?: current()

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
