package stapel.wire

import stapel.result.Remediation
import stapel.result.ErrorParams
import stapel.result.ErrorEnvelope
import stapel.result.ErrorCode
import stapel.result.StapelError
import stapel.result.StapelResult
import kotlin.jvm.JvmInline

/**
 * The seam between a brick that keeps a reference to an uploaded file (the profiles brick's avatar) and
 * the media service that stores the file (stapel-cdn). A brick never depends on another brick: the
 * media library binds an implementation (`stapel.cdn.di.cdnModule()`), the consuming brick asks for
 * one, the app installs both.
 */
public fun interface MediaUploader {
    /**
     * Stores [file] for [purpose] and answers the reference to keep.
     *
     * The upload is the account's named by the calling coroutine's [CallAccount], else the one signed in at this
     * call. A file picked earlier than the call names its picker: take [ActiveAccount.current] when the person picks
     * and call this inside `withContext` of it.
     *
     * @param onProgress upload progress `(sent, total)` in bytes, as the transport writes the body.
     * @return the stored reference, or the media service's error (a refused file is a 4xx
     *   [stapel.result.DomainError]; no answer is a transport failure).
     */
    public suspend fun upload(
        purpose: MediaPurpose,
        file: FilePart,
        onProgress: ((sent: Long, total: Long?) -> Unit)?,
    ): StapelResult<StoredMedia, StapelError>
}

/** What an upload is for; the media service picks its endpoint and processing by it. */
@JvmInline
public value class MediaPurpose(
    /** The purpose name. */
    public val value: String,
) {
    /** The asset type an [image] purpose names; null for every other purpose. */
    public val assetType: String? get() = if (value.startsWith(TYPED)) value.substring(TYPED.length) else null

    /** Known purposes. */
    public companion object {
        private const val TYPED = "image:"

        /**
         * [Image] stored as [assetType], one of the types the deployment's media service has: a second kind of picture
         * through the same uploader. [Image] alone is the type the uploader was set up with.
         */
        public fun image(assetType: String): MediaPurpose {
            require(assetType.isNotBlank()) { "MediaPurpose.image: the asset type must not be blank" }
            return MediaPurpose(TYPED + assetType)
        }

        /** A person's avatar (square crops, the avatar variant ladder). */
        public val Avatar: MediaPurpose = MediaPurpose("avatar")

        /** A picture that is not an avatar (a product photo, a post image): the media service's general image upload. */
        public val Image: MediaPurpose = MediaPurpose("image")

        /** A voice recording or other audio (a chat voice message): stored as sent, no transcoding. */
        public val Audio: MediaPurpose = MediaPurpose("audio")
    }
}

/**
 * A stored file as another service keeps it.
 *
 * @property ref the reference to store (stapel-cdn: the content prefix, `avatar/<sha256>`).
 * @property source the media service that issued [ref] (`cdn`); stored next to it.
 */
public data class StoredMedia(val ref: String, val source: String)

/**
 * The picked file could not be read on this device (moved, permission revoked, storage error): nothing was
 * sent. A [MediaUploader] answers this so that a host can ask for another file. `code` =
 * `stapel.media.source_unreadable`.
 *
 * @property detail what the platform said, for logs; never shown to a person.
 */
public data class MediaSourceUnreadable(public val detail: String) : StapelError {
    /** Always [Code]. */
    override val code: ErrorCode get() = Code

    /** Null: no server was asked. */
    override val status: Int? get() = null

    /** Empty: [detail] is for logs, not for a message. */
    override val params: ErrorParams get() = ErrorParams.Empty

    /** Null: no server answered. */
    override val envelope: ErrorEnvelope? get() = null

    /** [Remediation.FixInput]: the person picks another file. */
    override val remediation: Remediation get() = Remediation.FixInput

    /** The code. */
    public companion object {
        /** `stapel.media.source_unreadable`. */
        public val Code: ErrorCode = ErrorCode("stapel.media.source_unreadable")
    }
}
