package stapel.chat.presentation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.audio.RecordedAudio
import stapel.chat.ChatDraft
import stapel.chat.StapelChat
import stapel.chat.api.error.ChatApiError
import stapel.chat.api.model.ChatCapabilitiesResponse
import stapel.chat.model.ChatMessage
import stapel.chat.model.OutboxEntry
import stapel.chat.model.OutboxVoice
import stapel.chat.model.ThreadAccess
import stapel.chat.thread.ChatThread
import stapel.chat.thread.Lookup
import stapel.chat.thread.ThreadState
import stapel.chat.upload.ChatUploads
import stapel.chat.upload.ChatUploadsFactory
import stapel.chat.upload.LocalPicture
import stapel.chat.upload.PictureToSend
import stapel.chat.upload.StagePhase
import stapel.chat.upload.StagedPicture
import stapel.chat.upload.isSettled
import stapel.chat.upload.pictureAttachmentType
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.realtime.RealtimeState
import stapel.result.StapelResult

/** One row of a thread, in display order: committed messages by `seq`, then the pending sends. */
public sealed interface ThreadItem {
    /** A committed message. */
    public data class Message(
        /** The message. */
        val message: ChatMessage,
        /** The viewer wrote it. */
        val mine: Boolean,
        /** Every other participant's read marker has reached it (only meaningful when [mine]). */
        val readByAll: Boolean,
    ) : ThreadItem

    /** An optimistic bubble: sending, or refused when [OutboxEntry.failure] is set. */
    public data class Pending(
        /** The outbox entry. */
        val entry: OutboxEntry,
    ) : ThreadItem
}

/**
 * The thread screen's state.
 *
 * @property thread everything the thread holds (messages, pending, activity, presence, stream status).
 * @property items the rows to draw, in order.
 * @property composer the compose box text. The backend has no drafts: what is being written, and the reply
 *   target with it, stays on this device and in memory, and a thread opened again starts with it.
 * @property replyTo the id of the message the next send answers (`reply_to`), or null.
 * @property editing the id of the own message the composer is editing, or null; [ThreadIntent.Send] then
 *   saves the edit instead of sending a new message.
 * @property viewer the signed-in account id (who "you" are in the participants), or null.
 * @property realtime the transport's aggregate state, for the degradation line (never a polling fallback).
 * @property canAttach pictures can be staged: the app sends pictures ([stapel.chat.ChatConfig.sendPictures]), an
 *   upload queue is wired, the server has said that it takes
 *   attachments (until it has, nothing is offered) and no edit is in progress.
 * @property staged the pictures staged above the composer, in the order a send carries them.
 * @property localPictures what this device drew for pictures it sent, by stored reference: a pending
 *   bubble shows them until the server's picture exists.
 * @property firstUnreadSeq the `seq` of the oldest held message from someone else that was unread when
 *   the thread opened (newer than the viewer's read marker as it stood then), or null when nothing was
 *   unread. The marker is taken once, from the first shown snapshot with the conversation, so reading
 *   the thread does not move this landing point; history paged in later can only lower it.
 * @property canRecord voice messages can be sent from this composer: the app sends them and the chat has a media
 *   uploader ([StapelChat.canSendVoice]), the server has said that it takes attachments and no edit is in progress.
 *   Whether the device can record is the UI's
 *   question (the app's recorder).
 * @property voiceDraft a finished recording held in the composer (one that ended by itself: an
 *   interruption, the time limit), to be played, sent ([ThreadIntent.SendVoiceDraft]) or discarded
 *   ([ThreadIntent.DiscardVoiceDraft]); null when there is none. The presenter owns its file: it is
 *   deleted on discard and when the presenter ends with it unsent.
 * @property localVoices what this device recorded for the voice messages it sent, by `client_msg_id`:
 *   the committed bubble (which echoes that id) shows the recorder's own duration and waveform until
 *   the server's exist.
 * @property sendQueued a send is waiting for the staged pictures to be stored
 *   ([ThreadIntent.AttachAndSend]): it goes, with the composer's text at that moment, once every staged
 *   picture is stored. A failed upload, a removed picture, an edit or a manual send drops the wait (the
 *   draft stays).
 * @property savingEdit the edit in the composer is being saved: it stays there until the server has it, so
 *   a failed one keeps its text and is saved again with [ThreadIntent.Send].
 * @property focus a message to scroll to and flash ([ThreadIntent.ShowMessage]), or null. It may not be held
 *   yet: the presenter looks for it, and clears this when there is no such message.
 * @property maxAttachments how many attachments one message takes (capability `max_attachments`), or null
 *   while that is not known.
 * @property maxBodyLength how many characters one message's text takes (capability `max_body_length`), or
 *   null while that is not known (nothing is limited).
 * @property resending the refused message whose text and pictures are in the composer ([ThreadIntent.ChooseAgain]), by
 *   `client_msg_id`: the next send takes its place. Null when the composer writes a new message.
 * @property sentPictures the files behind the pictures this screen sent, by stored reference, until the message is in
 *   the thread: what [ThreadIntent.ChooseAgain] uploads anew.
 */
public data class ThreadViewState(
    val thread: ThreadState,
    val items: List<ThreadItem> = emptyList(),
    val composer: String = "",
    val replyTo: String? = null,
    val editing: String? = null,
    val viewer: String? = null,
    val realtime: RealtimeState = RealtimeState(),
    val canAttach: Boolean = false,
    val staged: List<StagedPicture> = emptyList(),
    val localPictures: Map<String, LocalPicture> = emptyMap(),
    val firstUnreadSeq: Long? = null,
    val canRecord: Boolean = false,
    val voiceDraft: RecordedAudio? = null,
    val localVoices: Map<String, OutboxVoice> = emptyMap(),
    val sendQueued: Boolean = false,
    val savingEdit: Boolean = false,
    val focus: String? = null,
    val maxAttachments: Int? = null,
    val maxBodyLength: Int? = null,
    val resending: String? = null,
    val sentPictures: Map<String, PictureToSend> = emptyMap(),
) {
    /** How many more pictures can be staged for this message; null when no limit is known. */
    val attachmentRoom: Int? get() = maxAttachments?.let { (it - staged.size).coerceAtLeast(0) }


    /** The length of the text a send carries (trimmed), counted as the server counts it: in code points. */
    val bodyLength: Int get() = composer.trim().let { text -> text.count { !it.isLowSurrogate() } }

    /** The text is over [maxBodyLength]: it is kept as typed and not sent. */
    val bodyTooLong: Boolean get() = maxBodyLength != null && bodyLength > maxBodyLength

    /**
     * Whether [ThreadIntent.Send] does something: never while the thread is not writable
     * ([ThreadState.access]); an edit needs text; a new message needs text or staged pictures, and every
     * staged picture stored (a preparing, uploading or failed one holds the send and keeps the draft).
     * Nothing while an edit is being saved.
     */
    val canSend: Boolean
        get() = thread.access.canWrite && !savingEdit && !bodyTooLong &&
            if (editing != null) composer.isNotBlank() else (composer.isNotBlank() || staged.isNotEmpty()) && staged.isSettled
}

/** What the thread screen can ask. */
public sealed interface ThreadIntent {
    /** The compose box changed; announces typing (throttled by the activity's ttl). */
    public data class ComposerChanged(
        /** The new text. */
        val text: String,
    ) : ThreadIntent

    /** Send the composer's text (as a reply when [ThreadViewState.replyTo] is set), or save the edit in progress. */
    public data object Send : ThreadIntent

    /** Answer [messageId] with the next send; null cancels the reply. Ends an edit in progress. */
    public data class ReplyTo(
        /** The message replied to, or null to cancel. */
        val messageId: String?,
    ) : ThreadIntent

    /**
     * Edit the own message [messageId] in the composer (its text replaces the draft, which comes back on
     * cancel); null cancels the edit. Ends a reply in progress.
     */
    public data class StartEdit(
        /** The message to edit, or null to cancel. */
        val messageId: String?,
    ) : ThreadIntent

    /**
     * Stage picked pictures above the composer and start their uploads (ignored when nothing can be
     * attached). Those over [ThreadViewState.attachmentRoom] are left out.
     */
    public data class Attach(
        /** The pictures, in the order picked. */
        val pictures: List<PictureToSend>,
    ) : ThreadIntent

    /**
     * Stage [pictures] and send as soon as every staged picture is stored (a picture confirmed in the
     * preview is sent, reference behaviour): the send carries the composer's text and reply target as
     * they are then, and every staged picture. Ignored when nothing can be attached; pictures over
     * [ThreadViewState.attachmentRoom] are left out.
     */
    public class AttachAndSend(
        /** The pictures, in order. */
        public val pictures: List<PictureToSend>,
    ) : ThreadIntent {
        /** Debug form. */
        override fun toString(): String = "AttachAndSend($pictures)"
    }

    /**
     * Put [picture] in place of staged picture [id] (an edit changed its pixels): its upload restarts.
     * Ignored when nothing can be attached.
     */
    public class ReplaceUpload(
        /** The staged picture's [StagedPicture.id]. */
        public val id: Long,
        /** The new picture. */
        public val picture: PictureToSend,
    ) : ThreadIntent {
        /** Debug form. */
        override fun toString(): String = "ReplaceUpload($id, $picture)"
    }

    /** Upload a failed staged picture again. */
    public data class RetryUpload(
        /** Its [StagedPicture.id]. */
        val id: Long,
    ) : ThreadIntent

    /** Take a staged picture out (its upload stops). */
    public data class RemoveUpload(
        /** Its [StagedPicture.id]. */
        val id: Long,
    ) : ThreadIntent

    /**
     * Send a finished recording as a voice message (as a reply when [ThreadViewState.replyTo] is set); the
     * outbox takes over its file. An edit in progress goes on. Held as the voice draft while the thread is not writable
     * or the server is not known to take attachments; ignored (the file deleted) when the chat sends no voice.
     */
    public class SendVoice(
        /** The recording. */
        public val audio: RecordedAudio,
    ) : ThreadIntent {
        /** Debug form. */
        override fun toString(): String = "SendVoice($audio)"
    }

    /**
     * Hold a recording that ended by itself as the composer's voice draft (replacing, and deleting, an
     * earlier one); under an edit it is held too. Ignored (the file deleted) when the chat sends no voice.
     */
    public class StageVoice(
        /** The recording. */
        public val audio: RecordedAudio,
    ) : ThreadIntent {
        /** Debug form. */
        override fun toString(): String = "StageVoice($audio)"
    }

    /** Send the composer's voice draft. */
    public data object SendVoiceDraft : ThreadIntent

    /** Discard the composer's voice draft (its file is deleted). */
    public data object DiscardVoiceDraft : ThreadIntent

    /** Scrolled to the top: load older history. */
    public data object LoadOlder : ThreadIntent

    /** Retry a refused send. */
    public data class Retry(
        /** Its `client_msg_id`. */
        val clientMsgId: String,
    ) : ThreadIntent

    /**
     * Take a message refused because of its attachment ([OutboxEntry.needsNewAttachment]) back into the composer: its
     * text (before what is being written, unless it is there already), its reply target, and those of its pictures this screen still has the files
     * of, which are uploaded anew. The refused message stays where it is until [Send] replaces it, under the same
     * `client_msg_id`, or the person discards it. An edit in progress ends. When another refused message is in the
     * composer already, that one is put back first: its text and pictures leave the composer, what was written besides stays.
     */
    public data class ChooseAgain(
        /** Its `client_msg_id`. */
        val clientMsgId: String,
    ) : ThreadIntent

    /** Drop a pending or refused send. */
    public data class Discard(
        /** Its `client_msg_id`. */
        val clientMsgId: String,
    ) : ThreadIntent

    /** Edit an own message. */
    public data class Edit(
        /** The message id. */
        val messageId: String,
        /** The new text. */
        val body: String,
    ) : ThreadIntent

    /** Delete an own message. */
    public data class Delete(
        /** The message id. */
        val messageId: String,
    ) : ThreadIntent

    /** The "reconnect" action beside a refused or degraded line. */
    public data object Reconnect : ThreadIntent

    /** Load the thread again after its first load failed (nothing is shown yet): see [ChatThread.reload]. */
    public data object Reload : ThreadIntent

    /**
     * The thread is on the person's screen, or no longer (covered, leaving, the window lost focus): see
     * [ChatThread.setViewing]. The app's own foreground is followed without it.
     */
    public data class OnScreen(
        /** Whether it is. */
        val shown: Boolean,
    ) : ThreadIntent

    /**
     * Bring [messageId] into view (a link or a notification names it): [ThreadViewState.focus] holds it
     * until the screen has shown it and says [MessageShown], or until it turns out not to be reachable. It
     * is looked for among the held messages, then in what the socket's first replay brings, then by its own
     * position ([ChatThread.find]).
     */
    public data class ShowMessage(
        /** The message id. */
        val messageId: String,
    ) : ThreadIntent

    /** The screen has scrolled to [ThreadViewState.focus]. */
    public data object MessageShown : ThreadIntent

    /** Messages up to this `seq` are on screen: delivered and read. */
    public data class Viewed(
        /** The highest visible message `seq`. */
        val uptoSeq: Long,
    ) : ThreadIntent
}

/** One-shot outcomes for the thread screen. */
public sealed interface ThreadEffect {
    /** An edit, delete or load failed; render its code. */
    public data class Failed(
        /** The error. */
        val error: ChatApiError,
    ) : ThreadEffect

    /** The message [ThreadIntent.ShowMessage] named is not there; the thread stays where it is. Not sent when the server could not be asked. */
    public data object LinkedMessageMissing : ThreadEffect
}

/**
 * The thread screen: opens the conversation while the presenter lives and closes it after.
 *
 * It belongs to the account that was signed in when it was created (the first one it sees, when there was
 * none yet): once another account is signed in it takes no more intents, sends nothing and writes no draft.
 * When that account takes over ([StapelChat.accountChanges]) it closes its thread and empties its state; the
 * new account's screen needs a presenter of its own.
 *
 * What is sent goes to this conversation, whatever is on screen by then. A message sent while its pictures are still
 * uploading ([ThreadIntent.AttachAndSend]) is kept in the outbox from that moment. When the presenter goes first, the
 * upload goes on without it and the message is a waiting row of the thread; if the upload fails then, or the app is
 * closed during it, the row says it was not sent ([OutboxEntry.UPLOAD_INTERRUPTED]).
 * Pictures staged and not sent go with the presenter; the text stays as the conversation's draft.
 *
 * @param uploads builds the composer's upload queue, in a scope that ends with the presenter or with the upload of a
 *   message sent before that; null = pictures cannot
 *   be attached ([ThreadViewState.canAttach] stays false). Not used when the app sends no pictures.
 */
public class ThreadPresenter(
    private val chat: StapelChat,
    conversationId: String,
    context: PresenterContext,
    uploads: ChatUploadsFactory? = null,
) : Presenter<ThreadViewState, ThreadIntent, ThreadEffect>(
    ThreadViewState(
        ThreadState(conversationId),
        composer = chat.drafts[chat.viewer, conversationId]?.text.orEmpty(),
        replyTo = chat.drafts[chat.viewer, conversationId]?.replyTo,
        resending = chat.drafts[chat.viewer, conversationId]?.resending,
    ),
    context,
) {
    private val thread: ChatThread = chat.thread(conversationId)

    /** On the presenter's dispatcher, but not a part of its scope: see [leave]. */
    private val uploadScope = CoroutineScope(context.scope.coroutineContext + SupervisorJob(chat.deps.scope.coroutineContext[Job]))
    private val queue: ChatUploads? = uploads?.takeIf { chat.config.sendPictures }?.create(uploadScope)

    /**
     * The message that goes once its pictures are stored ([ThreadViewState.sendQueued]): the id it is kept under in the
     * outbox, and the write that keeps it; null [kept] for a refused message sent anew, which is in the outbox already.
     */
    private class QueuedSend(val id: String, val kept: Job?)

    private var queuedSend: QueuedSend? = null
    private var draftBeforeEdit = ChatDraft("")

    /**
     * What the composer held before the refused message [id] was taken back into it, but for the text: the reply target
     * and the staged pictures.
     */
    private class TakenBack(val id: String, val replyTo: String?, val staged: Set<Long>)

    private var takenBack: TakenBack? = null
    private var readAtOpen: Long? = null

    /** Whose presenter this is. */
    private var owner: String? = chat.viewer

    /** The draft as this presenter last read or wrote it: only one it has changed since is written. */
    private var keptDraft = ChatDraft(state.value.composer, state.value.replyTo, state.value.resending)
    private var search: Job? = null

    /** Another account took over: the thread is closed for good. */
    private var released = false

    /** What the server accepts; null until it is known. */
    private var limits: ChatCapabilitiesResponse? = null
    private val attachments: Boolean get() = limits?.let { it.attachments && it.maxAttachments > 0 } == true
    private val attachable: Boolean get() = queue != null && attachments
    private val recordable: Boolean get() = chat.canSendVoice && attachments

    /** Another account is signed in than the one this presenter belongs to. */
    private val foreign: Boolean
        get() {
            if (released) return true
            val viewer = chat.viewer ?: return false
            if (owner == null) owner = viewer
            return owner != viewer
        }

    init {
        val born = chat.accountChanges.value
        val opened = launch {
            try {
                thread.open()
                awaitCancellation()
            } finally {
                thread.close()
                state.value.voiceDraft?.let(::drop)
            }
        }
        val follows = launch {
            thread.state.collect { held ->
                val viewer = chat.viewer
                if (readAtOpen == null && held.shown) readAtOpen = readMarkerOf(held, viewer)
                val firstUnread = readAtOpen?.let { firstUnreadSeq(held, viewer, it) }
                reduce { copy(thread = held, items = itemsOf(held, viewer), viewer = viewer, firstUnreadSeq = firstUnread).settled() }
                dropUnreachableTargets(held)
            }
        }
        launch {
            chat.accountChanges.first { it != born }
            released = true
            opened.cancel()
            follows.cancel()
            search?.cancel()
            queue?.clear()
            state.value.voiceDraft?.let(::drop)
            // Kept in the outbox of its account, as not sent.
            queuedSend?.also { queuedSend = null }?.let { chat.outbox.uploadOver(it.id) }
            reduce { ThreadViewState(ThreadState(thread.conversationId)) }
        }
        launch {
            try {
                awaitCancellation()
            } finally {
                leave()
            }
        }
        launch {
            chat.knownCapabilities.collect { known ->
                limits = known
                reduce {
                    val limited = copy(maxAttachments = known?.maxAttachments, maxBodyLength = known?.maxBodyLength?.takeIf { it > 0 })
                    if (editing == null) limited.copy(canAttach = attachable, canRecord = recordable) else limited
                }
            }
        }
        launch { chat.realtimeState.collect { realtime -> reduce { copy(realtime = realtime) } } }
        queue?.let { q ->
            launch {
                q.items.collect { staged ->
                    reduce { copy(staged = staged) }
                    if (state.value.sendQueued) {
                        settleQueuedSend()
                        dropQueuedSend()
                    }
                }
            }
        }
    }

    override suspend fun handle(intent: ThreadIntent) {
        if (foreign) return refuse(intent)
        act(intent)
        dropQueuedSend()
        keepDraft()
    }

    /** Deletes [audio] on the app's scope: the screen may be closing. */
    private fun drop(audio: RecordedAudio) {
        chat.deps.scope.launch { audio.delete() }
    }

    /** An intent that comes after another account signed in: nothing is done but letting go of what it holds. */
    private suspend fun refuse(intent: ThreadIntent) {
        when (intent) {
            is ThreadIntent.SendVoice -> drop(intent.audio)
            is ThreadIntent.StageVoice -> drop(intent.audio)
            is ThreadIntent.OnScreen -> if (!intent.shown) thread.setViewing(false)
            else -> Unit
        }
    }

    /**
     * What is being written stays with the conversation ([StapelChat.drafts]); under an edit, what it covers.
     * Another screen of the same conversation may hold a newer draft: one not changed here is not written.
     */
    private fun keepDraft() {
        val current = state.value
        if (owner == null || chat.viewer != owner || current.thread.access is ThreadAccess.Ended) return
        val writing = if (current.editing != null) draftBeforeEdit else ChatDraft(current.composer, current.replyTo, current.resending)
        // An empty composer opened again shows nothing of a message taken back: what is written then is a message of its own.
        val draft = if (writing.text.isBlank()) writing.copy(resending = null) else writing
        if (draft == keptDraft) return
        keptDraft = draft
        chat.drafts[owner, thread.conversationId] = draft
    }

    private suspend fun act(intent: ThreadIntent) {
        when (intent) {
            is ThreadIntent.ComposerChanged -> {
                // Emptied: what is written next is a message of its own.
                reduce { copy(composer = intent.text, resending = resending.takeUnless { intent.text.isBlank() && staged.isEmpty() }) }
                if (intent.text.isNotBlank()) launch("activity") { thread.setActivity("typing") }
            }
            ThreadIntent.Send -> send()
            is ThreadIntent.SendVoice -> {
                val current = state.value
                when {
                    !chat.canSendVoice -> drop(intent.audio)
                    !attachments || !current.thread.access.canWrite -> stage(intent.audio)
                    else -> sendVoice(intent.audio, current.replyTo)
                }
            }
            is ThreadIntent.StageVoice -> if (chat.canSendVoice) stage(intent.audio) else drop(intent.audio)
            ThreadIntent.SendVoiceDraft -> {
                val current = state.value
                val draft = current.voiceDraft ?: return
                reduce { copy(voiceDraft = null) }
                sendVoice(draft, current.replyTo)
            }
            ThreadIntent.DiscardVoiceDraft -> {
                val draft = state.value.voiceDraft ?: return
                reduce { copy(voiceDraft = null) }
                drop(draft)
            }
            is ThreadIntent.Attach -> {
                if (!state.value.canAttach || !state.value.thread.access.canWrite) return
                val fitting = fitting(intent.pictures)
                if (fitting.isNotEmpty()) queue?.add(fitting)
            }
            is ThreadIntent.AttachAndSend -> {
                val q = queue ?: return
                if (!state.value.canAttach) return
                val fitting = fitting(intent.pictures)
                if (fitting.isEmpty()) return
                // The queue's next list (with these pictures) decides: see settleQueuedSend.
                reduce { copy(sendQueued = true) }
                keepQueuedSend(q.items.value.mapNotNull { it.picked } + fitting)
                q.add(fitting)
            }
            is ThreadIntent.ReplaceUpload -> {
                if (state.value.canAttach) queue?.replace(intent.id, intent.picture)
            }
            is ThreadIntent.RetryUpload -> queue?.retry(intent.id)
            is ThreadIntent.RemoveUpload -> {
                reduce { copy(sendQueued = false) }
                queue?.remove(intent.id)
            }
            is ThreadIntent.ReplyTo -> {
                val target = intent.messageId
                if (target != null && !isReachable(state.value.thread, target)) return
                if (state.value.editing != null) endEdit()
                reduce { copy(replyTo = intent.messageId) }
            }
            is ThreadIntent.StartEdit -> {
                val id = intent.messageId
                val current = state.value
                if (id == null) {
                    if (current.editing != null) endEdit()
                    return
                }
                if (!current.thread.access.canWrite) return
                val message = current.thread.messages.firstOrNull { it.id == id && it.senderId == chat.viewer && it.replyable } ?: return
                if (current.editing == null) draftBeforeEdit = ChatDraft(current.composer, resending = current.resending)
                reduce { copy(composer = message.body, editing = id, replyTo = null, canAttach = false, canRecord = false, sendQueued = false, savingEdit = false, resending = null) }
            }
            ThreadIntent.LoadOlder -> launch("older") { thread.loadOlder().report() }
            is ThreadIntent.Retry -> launch { thread.retry(intent.clientMsgId) }
            is ThreadIntent.ChooseAgain -> chooseAgain(intent.clientMsgId)
            is ThreadIntent.Discard -> launch { thread.discard(intent.clientMsgId) }
            is ThreadIntent.Edit -> launch { thread.edit(intent.messageId, intent.body).report() }
            is ThreadIntent.Delete -> launch { thread.delete(intent.messageId).report() }
            ThreadIntent.Reconnect -> chat.reconnect()
            ThreadIntent.Reload -> launch("reload") { thread.reload() }
            is ThreadIntent.OnScreen -> thread.setViewing(intent.shown)
            is ThreadIntent.ShowMessage -> {
                reduce { copy(focus = intent.messageId) }
                search?.cancel()
                search = launch {
                    val found = thread.lookUp(intent.messageId)
                    if (found != Lookup.Found && state.value.focus == intent.messageId) {
                        reduce { copy(focus = null) }
                        if (found == Lookup.Missing && thread.state.value.access !is ThreadAccess.Ended) emit(ThreadEffect.LinkedMessageMissing)
                    }
                }
            }
            ThreadIntent.MessageShown -> {
                search?.cancel()
                reduce { copy(focus = null) }
            }
            is ThreadIntent.Viewed -> launch("viewed") {
                thread.markDelivered(intent.uptoSeq)
                thread.markRead(intent.uptoSeq)
            }
        }
    }

    private fun chooseAgain(clientMsgId: String) {
        val entry = state.value.thread.pending.firstOrNull { it.clientMsgId == clientMsgId && it.needsNewAttachment } ?: return
        if (!state.value.thread.access.canWrite) return
        if (state.value.editing != null) endEdit()
        if (state.value.resending == clientMsgId) return
        state.value.resending?.let(::putBack)
        val replyTo = entry.replyTo?.takeIf { isReachable(state.value.thread, it) }
        takenBack = TakenBack(clientMsgId, state.value.replyTo, queue?.items?.value.orEmpty().map { it.id }.toSet())
        reduce {
            val there = "\n${entry.body}\n" in "\n$composer\n"
            copy(
                composer = if (there) composer else listOf(entry.body, composer).filter { it.isNotBlank() }.joinToString("\n"),
                replyTo = replyTo ?: this.replyTo, resending = clientMsgId, sendQueued = false,
            )
        }
        if (!state.value.canAttach) return
        val held = entry.attachments.mapNotNull { a -> ((a as? JsonObject)?.get("key") as? JsonPrimitive)?.content?.let(state.value.sentPictures::get) }
        fitting(held).takeIf { it.isNotEmpty() }?.let { queue?.add(it) }
    }

    /**
     * The refused message [id], in the composer to be sent anew, is put back as it was: its text, its reply target and the
     * pictures staged for it leave the composer; what was written besides stays. A text the person changed is theirs.
     */
    private fun putBack(id: String) {
        val before = takenBack?.takeIf { it.id == id }
        takenBack = null
        val entry = state.value.thread.pending.firstOrNull { it.clientMsgId == id }
        val body = entry?.body.orEmpty()
        reduce {
            val rest = when {
                body.isBlank() -> composer
                composer.trim() == body -> ""
                composer.startsWith("$body\n") -> composer.removePrefix("$body\n")
                else -> composer
            }
            copy(composer = rest, replyTo = if (entry?.replyTo != null && replyTo == entry.replyTo) before?.replyTo else replyTo, resending = null, sendQueued = false)
        }
        queue?.let { q -> q.items.value.filter { it.id !in before?.staged.orEmpty() }.forEach { q.remove(it.id) } }
    }

    /** What the thread's new state ends: the files of messages that are in it, a refused message that is gone. */
    private fun ThreadViewState.settled(): ThreadViewState {
        // Before the thread is shown its outbox may not have been read yet. One that another screen sent anew is not refused any more.
        val refused = resending?.takeIf { id -> !thread.shown || thread.pending.any { it.clientMsgId == id && it.needsNewAttachment } }
        if (sentPictures.isEmpty()) return if (refused == resending) this else copy(resending = refused)
        val confirmed = thread.messages.flatMapTo(mutableSetOf()) { m -> if (m.clientMsgId == null) emptyList() else m.attachments.mapNotNull { it.key } }
        return copy(resending = refused, sentPictures = sentPictures - confirmed)
    }

    /** The first of [pictures] that still fit in the message. */
    private fun fitting(pictures: List<PictureToSend>): List<PictureToSend> {
        val max = limits?.maxAttachments ?: return emptyList()
        return pictures.take((max - (queue?.items?.value?.size ?: 0)).coerceAtLeast(0))
    }

    /**
     * A reply target or an edit whose message was hidden or left the thread (deleted, moved) is dropped:
     * the composer gives the draft back from an edit, the reply strip goes. A revoked thread ends both.
     */
    private fun dropUnreachableTargets(held: ThreadState) {
        val current = state.value
        val editing = current.editing
        if (editing != null && (!isReachable(held, editing) || !held.access.canWrite)) {
            endEdit()
        }
        val reply = state.value.replyTo
        if (reply != null && !isReachable(held, reply)) reduce { copy(replyTo = null) }
    }

    /** The composer's send: saves the edit in progress, or posts the text and the staged pictures. */
    private fun send() {
        val current = state.value
        if (!current.canSend) return
        val text = current.composer.trim()
        val editing = current.editing
        if (editing != null) {
            reduce { copy(savingEdit = true, sendQueued = false) }
            launch { saveEdit(editing, current.composer, text) }
            return
        }
        val replyTo = current.replyTo
        val pictures = current.staged
        val attachments = pictures.mapNotNull { it.attachment }
        val local = pictures.mapNotNull { p -> (p.phase as? StagePhase.Done)?.let { it.key to p.picture } }
        val files = pictures.mapNotNull { p -> (p.phase as? StagePhase.Done)?.let { done -> p.picked?.let { done.key to it } } }
        val resending = current.resending
        // Writing moves on from a message still being sought: the view follows what was sent.
        search?.cancel()
        reduce {
            copy(
                composer = "", replyTo = null, localPictures = localPictures + local, sentPictures = sentPictures + files,
                sendQueued = false, focus = null, resending = null,
            )
        }
        queue?.clear()
        val queued = queuedSend.also { queuedSend = null }
        val under = resending ?: queued?.takeIf { it.kept != null }?.id
        // Not this screen's: leaving right after the send does not lose the message.
        sendInOrder {
            thread.store(under, text, replyTo, attachments)
            if (queued != null) chat.outbox.uploadOver(queued.id)
        }
    }

    /** Keeps a message in the outbox with [store], after those sent before it, and sends what is waiting. */
    private fun sendInOrder(store: suspend () -> Unit) {
        val stored = chat.outbox.inOrder(store)
        chat.deps.scope.launch {
            stored.join()
            thread.flush()
        }
    }

    /** The send is asked for while [pictures] are uploading: it is kept from now on, whatever becomes of this screen. */
    private fun keepQueuedSend(pictures: List<PictureToSend>) {
        if (queuedSend != null) return
        val current = state.value
        if (current.resending != null) {
            queuedSend = QueuedSend(current.resending, null)
            return
        }
        val id = chat.deps.ids.uuid()
        chat.outbox.uploading(id, left = false)
        queuedSend = QueuedSend(id, chat.outbox.inOrder { thread.keepUploading(id, current.composer.trim(), current.replyTo, pictures.map(::named)) })
    }

    /** The queued send was called off: its message is the composer's again. */
    private fun dropQueuedSend() {
        if (state.value.sendQueued) return
        val queued = queuedSend ?: return
        queuedSend = null
        if (queued.kept == null) return
        chat.outbox.inOrder {
            thread.discard(queued.id)
            chat.outbox.uploadOver(queued.id)
        }
    }

    /**
     * The presenter's scope ended. A message waiting for its pictures goes on without it, under the id it is kept by:
     * the uploads run to their end, then it is sent. Anything else staged ends here.
     */
    private fun leave() {
        val current = state.value
        val pictures = queue
        val queued = queuedSend.also { queuedSend = null }
        if (pictures == null || queued == null || foreign || !current.sendQueued || current.bodyTooLong) {
            uploadScope.cancel()
            if (queued != null) {
                chat.deps.scope.launch {
                    queued.kept?.join()
                    if (current.bodyTooLong && queued.kept != null) thread.discard(queued.id)
                    chat.outbox.uploadOver(queued.id)
                }
            }
            return
        }
        val id = current.resending ?: queued.id
        val text = current.composer.trim()
        val names = pictures.items.value.map { staged -> staged.picked?.let(::named) ?: named("image", staged.fileName) }
        chat.outbox.uploading(id, left = true)
        if (owner != null && chat.viewer == owner) chat.drafts[owner, thread.conversationId] = ChatDraft("")
        chat.deps.scope.launch {
            try {
                queued.kept?.join()
                thread.keepUploading(id, text, current.replyTo, names)
                val stored = pictures.items.first { all -> all.isSettled || all.any { it.phase is StagePhase.Failed } }
                if (stored.isSettled && chat.outbox.holds(id)) thread.resend(id, text, current.replyTo, stored.mapNotNull { it.attachment })
            } finally {
                uploadScope.cancel()
                chat.outbox.uploadOver(id)
            }
        }
    }

    private fun named(picture: PictureToSend): JsonElement = named(pictureAttachmentType(picture.source.contentType), picture.source.fileName)

    private fun named(type: String, fileName: String): JsonElement = JsonObject(mapOf("type" to JsonPrimitive(type), "name" to JsonPrimitive(fileName)))

    /**
     * Saves [text] as [messageId]'s: the composer keeps the edit until the server has it. Text typed
     * meanwhile stays in the edit; an edit the person left meanwhile is not brought back.
     */
    private suspend fun saveEdit(messageId: String, shown: String, text: String) {
        val result = thread.edit(messageId, text)
        if (state.value.editing == messageId) {
            if (result is StapelResult.Ok && state.value.composer == shown) endEdit() else reduce { copy(savingEdit = false) }
            keepDraft()
        }
        result.report()
    }

    /** Leaves the edit: the composer gives back the draft it covered. */
    private fun endEdit() {
        val draft = draftBeforeEdit
        draftBeforeEdit = ChatDraft("")
        reduce { copy(composer = draft.text, resending = draft.resending, editing = null, savingEdit = false, canAttach = attachable, canRecord = recordable).settled() }
    }

    /** A queued send goes once everything staged is stored; a failure or an empty composer drops it. */
    private fun settleQueuedSend() {
        val current = state.value
        when {
            !current.sendQueued -> Unit
            foreign -> reduce { copy(sendQueued = false) }
            current.staged.any { it.phase is StagePhase.Failed } -> reduce { copy(sendQueued = false) }
            current.staged.isEmpty() && current.composer.isBlank() -> reduce { copy(sendQueued = false) }
            // A text over the limit must not go by itself the moment it is shortened while being typed.
            current.bodyTooLong -> reduce { copy(sendQueued = false) }
            current.canSend -> {
                send()
                keepDraft()
            }
        }
    }

    /** Holds [audio] as the voice draft, under an edit too. */
    private fun stage(audio: RecordedAudio) {
        val previous = state.value.voiceDraft
        reduce { copy(voiceDraft = audio) }
        if (previous != null && previous.handle != audio.handle) drop(previous)
    }

    private fun sendVoice(audio: RecordedAudio, replyTo: String?) {
        val voice = OutboxVoice.of(audio)
        val id = chat.deps.ids.uuid()
        search?.cancel()
        reduce { copy(replyTo = null, localVoices = localVoices + (id to voice), focus = null) }
        sendInOrder { thread.storeVoice(id, audio, replyTo) }
    }

    private fun StapelResult<Unit, ChatApiError>.report() {
        if (this is StapelResult.Err) emit(ThreadEffect.Failed(error))
    }
}

/** The viewer's read marker in [state]'s conversation, or null while the conversation (or the viewer in it) is unknown. */
internal fun readMarkerOf(state: ThreadState, viewer: String?): Long? {
    if (viewer == null) return null
    return state.conversation?.participants?.firstOrNull { it.userId == viewer }?.lastReadSeq?.toLong()
}

/** Whether [messageId] may still be replied to or edited: not purged, not hidden, not a revoked thread. */
internal fun isReachable(state: ThreadState, messageId: String): Boolean {
    if (state.access is ThreadAccess.Ended || messageId in state.purged) return false
    return state.messages.firstOrNull { it.id == messageId }?.replyable ?: true
}

/**
 * The oldest held message newer than [marker] written by someone else (not a system line, not deleted,
 * not hidden: the server's unread count drops a hidden message too).
 */
internal fun firstUnreadSeq(state: ThreadState, viewer: String?, marker: Long): Long? =
    state.messages.filter { it.seq > marker && it.senderId != null && it.senderId != viewer && it.kind != "system" && !it.deleted && !it.hidden }
        .minOfOrNull { it.seq }

/** The rows of [state] for [viewer]. */
internal fun itemsOf(state: ThreadState, viewer: String?): List<ThreadItem> {
    val others = state.conversation?.participants.orEmpty().filter { it.userId != viewer && it.leftAt == null }
    val committed = state.messages.map { m ->
        val mine = viewer != null && m.senderId == viewer
        ThreadItem.Message(m, mine, mine && others.isNotEmpty() && others.all { it.lastReadSeq >= m.seq })
    }
    val confirmed = state.messages.mapNotNull { it.clientMsgId }.toSet()
    val pending = state.pending.filter { it.clientMsgId !in confirmed }.sortedBy { it.createdAt }.map { ThreadItem.Pending(it) }
    return committed + pending
}
