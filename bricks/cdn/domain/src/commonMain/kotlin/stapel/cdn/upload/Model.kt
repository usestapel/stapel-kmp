package stapel.cdn.upload

import stapel.wire.MediaSourceUnreadable
import stapel.image.PrepareOutcome
import stapel.result.Remediation
import stapel.result.StapelError
import stapel.result.TransportFailure
import stapel.result.transportFailureOrNull
import stapel.wire.StoredMedia
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Where a picture goes, and so which asset type the stored row gets (what a dedup hit must match). */
public sealed interface UploadTarget {
    /** The asset type the row is stored as; null when the deployment decides (no dedup short-circuit). */
    public val assetType: String?

    /** `POST /upload/avatar/`: asset type `avatar`. */
    public data object Avatar : UploadTarget {
        override val assetType: String get() = "avatar"
    }

    /**
     * `POST /upload/image/` with `type` = [assetType] (null: the deployment's default type).
     *
     * @property assetType the asset type, or null.
     */
    public data class Image(override val assetType: String?) : UploadTarget

    /**
     * `POST /images/{assetType}/upload/`.
     *
     * @property assetType the asset type.
     */
    public data class TypedImage(override val assetType: String) : UploadTarget
}

/**
 * The step an upload is at. In order: [Queued] → [Preparing] → [Hashing] → [Checking] →
 * [Uploading] → [Settling] → [Done]; or [Failed] / [Cancelled] from any step. A dedup hit goes from
 * [Checking] to [Settling] / [Done] with no [Uploading]; a step whose result is already known (a
 * retry) is skipped.
 */
public sealed interface UploadPhase {
    /** Waiting for a slot. */
    public data object Queued : UploadPhase

    /** Decoding, orienting, downscaling (the transcoder). */
    public data object Preparing : UploadPhase

    /** Computing the SHA-256 of the prepared bytes. */
    public data object Hashing : UploadPhase

    /** Asking stapel-cdn whether it already holds these bytes. */
    public data object Checking : UploadPhase

    /**
     * Sending the bytes.
     *
     * @property sent bytes written so far.
     * @property total the body length, when known.
     */
    public data class Uploading(val sent: Long, val total: Long?) : UploadPhase

    /** Stored; waiting (bounded) for the variant ladder. */
    public data object Settling : UploadPhase

    /**
     * Finished.
     *
     * @property result the stored reference and how it got there.
     */
    public data class Done(val result: UploadedMedia) : UploadPhase

    /**
     * Stopped by a failure.
     *
     * @property failure what failed.
     */
    public data class Failed(val failure: UploadFailure) : UploadPhase

    /** Stopped by the caller; the finished steps are kept for a retry. */
    public data object Cancelled : UploadPhase
}

/** Whether this phase ends a run. */
public val UploadPhase.isTerminal: Boolean
    get() = this is UploadPhase.Done || this is UploadPhase.Failed || this is UploadPhase.Cancelled

/** Why an upload failed. */
public sealed interface UploadFailure {
    /** Whether running the upload again may succeed. */
    public val retryable: Boolean

    /** The failure as a [StapelError] (what [stapel.wire.MediaUploader] answers). */
    public val error: StapelError

    /**
     * Refused on the device before anything was sent.
     *
     * @property refusal the rule it broke.
     */
    public data class Refused(val refusal: IntakeRefusal) : UploadFailure {
        override val retryable: Boolean get() = false
        override val error: StapelError get() = refusal
    }

    /**
     * The picked file could not be read (moved, permission revoked, storage error).
     *
     * @property detail what the platform said.
     */
    public data class Unreadable(val detail: String) : UploadFailure {
        override val retryable: Boolean get() = true
        override val error: StapelError get() = MediaSourceUnreadable(detail)
    }

    /** Nobody was signed in when the picture was handed over: it is nobody's, and is never sent as whoever comes next. */
    public data object NoAccount : UploadFailure {
        override val retryable: Boolean get() = false
        override val error: StapelError get() = TransportFailure.Unauthenticated(null)
    }

    /**
     * stapel-cdn refused the upload, or it did not arrive. Retryable when the cause may pass, when the account of the
     * upload was not signed in (it may be back: another one's session never sends it), and after an error of the app's
     * own ([TransportFailure.Unexpected]), which only the person's retry repeats.
     *
     * @property cause the typed error of the upload operation.
     */
    public data class Rejected(val cause: StapelError) : UploadFailure {
        override val retryable: Boolean
            get() = cause.remediation == Remediation.Retry || cause.remediation == Remediation.WaitAndRetry ||
                cause.transportFailureOrNull().let { it is TransportFailure.Unauthenticated || it is TransportFailure.Unexpected }
        override val error: StapelError get() = cause
    }
}

/** Why the dedup pre-check did not decide, when it did not. */
public enum class DedupSkip {
    /** Turned off on the uploader. */
    Disabled,

    /** The target's asset type is the deployment's choice, so a hit cannot be matched to it. */
    UnknownAssetType,

    /** `file/exists/` needs a signed-in user; a guest may still upload. */
    Unauthorized,

    /** The check failed; never fatal, the upload proceeds. */
    CheckFailed,
}

/** Whether the variant ladder existed when the upload stopped waiting. */
public enum class Ladder {
    /** `variants_status: ready`: the variant URLs resolve. */
    Ready,

    /** Still `pending` when the wait budget ran out (or a poll failed): show the original for now. */
    Pending,
}

/**
 * A finished upload.
 *
 * @property stored the reference to keep (`<type>/<sha256>`, source `cdn`).
 * @property deduped the pre-check hit: no bytes were sent.
 * @property dedupSkipped why the pre-check did not decide, when it did not.
 * @property ladder the variant ladder's state.
 * @property prepared what the transcoder did to the picture.
 * @property fileHash the SHA-256 of the stored bytes.
 */
public data class UploadedMedia(
    val stored: StoredMedia,
    val deduped: Boolean,
    val dedupSkipped: DedupSkip?,
    val ladder: Ladder,
    val prepared: PrepareOutcome,
    val fileHash: String,
)

/**
 * How long to wait for the variant ladder after the bytes are stored: [attempts] polls of
 * `file/exists/`, [interval] apart (stapel-react's numbers). The wait is bounded because the ladder
 * comes from a worker that may be down; when it runs out the upload is still done.
 *
 * @property attempts polls; 0 = do not wait.
 * @property interval the pause before each poll.
 */
public data class SettlePolicy(val attempts: Int = 8, val interval: Duration = 750.milliseconds) {
    init {
        require(attempts >= 0) { "SettlePolicy: attempts must not be negative" }
    }
}
