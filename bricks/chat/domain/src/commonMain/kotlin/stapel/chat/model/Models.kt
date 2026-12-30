package stapel.chat.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import stapel.audio.AudioHandle
import stapel.audio.RecordedAudio
import kotlinx.serialization.json.JsonElement
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.api.model.MessageResponse
import stapel.wire.DeferredWrite
import kotlin.time.Instant

/**
 * One message as this library holds it, from the REST history or a socket journal frame (the two carry
 * the same shape under different id names: `id` over REST, `message_id` on the socket).
 *
 * @property id the message id; a client upserts by it.
 * @property conversationId the conversation.
 * @property senderId the author, or null for a system line.
 * @property seq the message's place in the thread: the sort key, allocated once, never changes.
 * @property revSeq its place in the revision journal: re-allocated on every edit and delete.
 * @property kind `text` or `system` (a system line's [body] is a marker key, not a sentence).
 * @property body the text.
 * @property replyTo the id of the message replied to, or null.
 * @property attachments render metadata per attachment (`preview_b64`, `aspect`, `duration_ms`, …).
 * @property clientMsgId the sender's idempotency key, echoed back so an optimistic bubble is reconciled.
 * @property edited whether it was edited.
 * @property editedAt when it was last edited.
 * @property deleted a tombstone: the id to purge.
 * @property deletedAt when it was deleted.
 * @property createdAt when it was posted.
 * @property hidden hidden by a moderator or a moderation verdict: the row stays in its place as a
 *   placeholder, with no [body] and no [attachments] (this library drops them even when REST hands its
 *   author or a moderator the original), and it cannot be replied to or edited. Lifting the hide
 *   re-delivers the message whole under a newer [revSeq].
 * @property hiddenAt when it was hidden; null while it is not.
 * @property movedTo set on the tombstone a moved message leaves behind: the id of its copy in the room it
 *   went to. Such a tombstone is [deleted] and is purged like any other.
 * @property movedFrom set on a moved message's copy: the id of the original it replaces.
 */
@Serializable
public data class ChatMessage(
    val id: String,
    val conversationId: String,
    val senderId: String?,
    val seq: Long,
    val revSeq: Long,
    val kind: String,
    val body: String,
    val replyTo: String? = null,
    val attachments: List<AttachmentResponse> = emptyList(),
    val clientMsgId: String? = null,
    val edited: Boolean = false,
    val editedAt: Instant? = null,
    val deleted: Boolean = false,
    val deletedAt: Instant? = null,
    val createdAt: Instant,
    val hidden: Boolean = false,
    val hiddenAt: Instant? = null,
    val movedTo: String? = null,
    val movedFrom: String? = null,
) {
    /** Whether a reply or an edit may target it: a live message that is not hidden. */
    val replyable: Boolean get() = !deleted && !hidden && movedTo == null
}

/**
 * The REST message as a [ChatMessage]. A hidden message loses its body and attachments here, so the
 * author's and a moderator's REST copy draws the same placeholder as every socket frame does.
 */
public fun MessageResponse.toChatMessage(): ChatMessage {
    val isHidden = hidden == true
    return ChatMessage(
        id = id,
        conversationId = conversationId,
        senderId = senderId,
        seq = seq.toLong(),
        revSeq = revSeq.toLong(),
        kind = kind.wire,
        body = if (isHidden) "" else body,
        replyTo = replyTo,
        attachments = if (isHidden) emptyList() else attachments.orEmpty(),
        clientMsgId = clientMsgId,
        edited = edited == true,
        editedAt = editedAt,
        deleted = deleted == true,
        deletedAt = deletedAt,
        createdAt = createdAt,
        hidden = isHidden,
        hiddenAt = hiddenAt,
        movedTo = movedTo,
        movedFrom = movedFrom,
    )
}

/**
 * A message the person sent that the server has not confirmed yet: the optimistic bubble. Kept in the
 * outbox (durable when the cache is) until the committed row with the same [clientMsgId] arrives, over the
 * REST answer or the socket echo, whichever is first.
 *
 * @property clientMsgId the idempotency key: a retry after a dropped connection returns the first row.
 * @property conversationId the conversation.
 * @property body the text.
 * @property replyTo the id replied to, or null.
 * @property attachments attachment descriptors as the send endpoint takes them (`{key, type, …}`).
 * @property createdAt when it was composed, on this device's clock (display order of pending bubbles).
 * @property failure the error code of a refusal that retrying will not change (too long, not a
 *   participant, …): the REST error code (`error.400.…`) when the send endpoint refused it, the socket
 *   error code (`too_long`, `send_refused`, …) when an `error` frame carrying this [clientMsgId] did, the
 *   media service's code when it refused the voice recording ([OutboxVoice]), [OutboxVoice.UNAVAILABLE] /
 *   [OutboxVoice.FILE_MISSING] when the recording cannot be uploaded at all; null while it is waiting.
 * @property voice the voice recording this entry sends, uploaded by the outbox before the message
 *   (its stored reference then joins [attachments]); null for any other message.
 * @property failureParams what the text of [failure] names (`{index}` of an attachment, `{max}`), when the
 *   refusal carried it: the REST answer does, the socket's `error` frame does not.
 * @property attempts how many sends of this entry ended without an answer that settles it (no response,
 *   timeout, 5xx, rate limit) since it was composed or last retried after a refusal.
 * @property retryAt when the outbox tries the entry again while it is [waitingToRetry]; null while it is
 *   queued or in flight.
 * @property rateLimited the server named the wait that ends at [retryAt]: only [retryAt] passing or the
 *   person's "try again" sends before it.
 * @property accountId whose message it is: it is uploaded and posted as this account's or not at all, and waits
 *   in this account's storage while another one is signed in. Null only for a session that names no account.
 * @property workspaceId the workspace it was written in, null for none: it is uploaded and posted as that
 *   one, whichever is active when it goes out.
 * @property unavailableMs how long, in milliseconds, it has waited online for a server that could not check its
 *   attachments ([stapel.chat.ChatConfig.attachmentRetryLimit]); 0 again after the person's retry of a failed one.
 */
@Serializable
public data class OutboxEntry(
    val clientMsgId: String,
    val conversationId: String,
    val body: String,
    val replyTo: String? = null,
    val attachments: List<JsonElement> = emptyList(),
    val createdAt: Instant,
    val failure: String? = null,
    val voice: OutboxVoice? = null,
    val failureParams: Map<String, String> = emptyMap(),
    val attempts: Int = 0,
    val retryAt: Instant? = null,
    val rateLimited: Boolean = false,
    override val accountId: String?,
    override val workspaceId: String? = null,
    val unavailableMs: Long = 0,
) : DeferredWrite {
    /** A send failed for a reason that may pass: the entry is not in flight, it waits to be sent again. */
    val waitingToRetry: Boolean get() = failure == null && retryAt != null

    /**
     * Whether the person's "try again" may send it: not when it can only fail again. A message refused because of an
     * attachment that is not the sender's needs the attachment chosen anew ([needsNewAttachment]), as does one whose
     * upload was cut short ([UPLOAD_INTERRUPTED]); a voice message
     * refused for it may go, its recording is uploaded again first. One whose recording is gone ([OutboxVoice.FILE_MISSING])
     * and one that could not be read ([UNREADABLE]) never go.
     */
    val canRetry: Boolean get() = !needsNewAttachment && failure != OutboxVoice.FILE_MISSING && failure != UNREADABLE

    /**
     * It was refused because an attachment is not the sender's, and this device has no recording to upload again, or its
     * pictures were never stored ([UPLOAD_INTERRUPTED]): the person chooses the attachment anew
     * ([stapel.chat.presentation.ThreadIntent.ChooseAgain]).
     */
    val needsNewAttachment: Boolean get() = attachmentRefused && voice == null || failure == UPLOAD_INTERRUPTED

    /** The server refused an attachment as not the sender's. */
    internal val attachmentRefused: Boolean get() = refusal?.catalogCode == SendRefusal.REST_ATTACHMENT_NOT_OWNED

    /** Constants. */
    public companion object {
        /** [failure] of a stored entry this version could not read: what is left of it is kept for the person. */
        public const val UNREADABLE: String = "outbox_entry_unreadable"

        /**
         * [failure] of a message sent while its pictures were still uploading, when the upload failed after its screen was
         * left or the app was closed during it. Its [attachments] name the pictures (`{type, name}`), without a reference.
         */
        public const val UPLOAD_INTERRUPTED: String = "outbox_upload_interrupted"
    }
}

/**
 * A voice recording waiting in the outbox: the file on this device and what the recorder measured, so
 * the pending bubble plays it and draws its waveform at once, and so the committed bubble can keep
 * showing them until the server's own `duration_ms` and waveform preview exist.
 *
 * @property recording the recording's [AudioHandle] id in the recorder's storage (deleted by the outbox
 *   once the message is committed or discarded); serialized as `path`, the key outboxes already on
 *   devices carry.
 * @property fileName the name the upload reports.
 * @property contentType the media type of the file (`audio/mp4`, `audio/wav`).
 * @property sizeBytes the file size.
 * @property durationMs the recorded duration.
 * @property waveform the recorder's own level trace in [WAVEFORM_BARS] bars, each 0..1.
 * @property key the stored reference once uploaded (`audio/<sha256>`); null until then.
 */
@Serializable
public data class OutboxVoice(
    @SerialName("path") val recording: String,
    val fileName: String,
    val contentType: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val waveform: List<Float>,
    val key: String? = null,
) {
    /** [recording] as a handle of the recorder's storage. */
    public val handle: AudioHandle get() = AudioHandle(recording)

    /** Constants and the factory. */
    public companion object {
        /** The outbox form of [audio]: its file, duration and its level trace in [WAVEFORM_BARS] bars. */
        public fun of(audio: RecordedAudio): OutboxVoice = OutboxVoice(
            recording = audio.handle.id,
            fileName = audio.fileName,
            contentType = audio.format.mimeType,
            sizeBytes = audio.sizeBytes,
            durationMs = audio.duration.inWholeMilliseconds,
            waveform = audio.waveform(WAVEFORM_BARS),
        )

        /** Bars of [waveform]: enough to re-bucket to any bubble width without a visible step. */
        public const val WAVEFORM_BARS: Int = 64

        /** The attachment type of a voice message in the pinned contract's registry. */
        public const val ATTACHMENT_TYPE: String = "audio"

        /** [OutboxEntry.failure] when no media uploader is bound (the app did not install one). */
        public const val UNAVAILABLE: String = "voice_upload_unavailable"

        /** [OutboxEntry.failure] when the recording is gone from its storage before it was uploaded. */
        public const val FILE_MISSING: String = "voice_file_missing"
    }
}

/**
 * Someone else's live activity in the open thread (`typing`, `recording_audio`, … — an open registry).
 *
 * @property userId who.
 * @property state the activity name.
 * @property until when it lapses on its own (the server's `ttl_s`): there is no "stopped typing" event.
 */
public data class Activity(
    val userId: String,
    val state: String,
    val until: Instant,
)
