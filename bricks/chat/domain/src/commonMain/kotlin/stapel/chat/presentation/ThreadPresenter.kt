package stapel.chat.presentation

import kotlinx.coroutines.awaitCancellation
import stapel.chat.StapelChat
import stapel.chat.api.error.ChatApiError
import stapel.chat.model.ChatMessage
import stapel.chat.model.OutboxEntry
import stapel.chat.thread.ChatThread
import stapel.chat.thread.ThreadState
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
 * @property composer the compose box text (client state only: the backend has no drafts).
 * @property replyTo the id of the message the next send answers (`reply_to`), or null.
 * @property editing the id of the own message the composer is editing, or null; [ThreadIntent.Send] then
 *   saves the edit instead of sending a new message.
 * @property viewer the signed-in account id (who "you" are in the participants), or null.
 * @property realtime the transport's aggregate state, for the degradation line (never a polling fallback).
 */
public data class ThreadViewState(
    val thread: ThreadState,
    val items: List<ThreadItem> = emptyList(),
    val composer: String = "",
    val replyTo: String? = null,
    val editing: String? = null,
    val viewer: String? = null,
    val realtime: RealtimeState = RealtimeState(),
)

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

    /** Scrolled to the top: load older history. */
    public data object LoadOlder : ThreadIntent

    /** Retry a refused send. */
    public data class Retry(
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
}

/** The thread screen: opens the conversation while the presenter lives and closes it after. */
public class ThreadPresenter(
    private val chat: StapelChat,
    conversationId: String,
    context: PresenterContext,
) : Presenter<ThreadViewState, ThreadIntent, ThreadEffect>(ThreadViewState(ThreadState(conversationId)), context) {
    private val thread: ChatThread = chat.thread(conversationId)
    private var draftBeforeEdit: String = ""

    init {
        launch {
            try {
                thread.open()
                awaitCancellation()
            } finally {
                thread.close()
            }
        }
        launch {
            thread.state.collect { held -> reduce { copy(thread = held, items = itemsOf(held, chat.viewer), viewer = chat.viewer) } }
        }
        launch { chat.realtimeState.collect { realtime -> reduce { copy(realtime = realtime) } } }
    }

    override suspend fun handle(intent: ThreadIntent) {
        when (intent) {
            is ThreadIntent.ComposerChanged -> {
                reduce { copy(composer = intent.text) }
                if (intent.text.isNotBlank()) launch("activity") { thread.setActivity("typing") }
            }
            ThreadIntent.Send -> {
                val current = state.value
                val text = current.composer.trim()
                if (text.isEmpty()) return
                val editing = current.editing
                if (editing != null) {
                    reduce { copy(composer = draftBeforeEdit, editing = null) }
                    draftBeforeEdit = ""
                    launch { thread.edit(editing, text).report() }
                    return
                }
                val replyTo = current.replyTo
                reduce { copy(composer = "", replyTo = null) }
                launch { thread.send(text, replyTo = replyTo) }
            }
            is ThreadIntent.ReplyTo -> {
                if (state.value.editing != null) reduce { copy(composer = draftBeforeEdit, editing = null) }
                reduce { copy(replyTo = intent.messageId) }
            }
            is ThreadIntent.StartEdit -> {
                val id = intent.messageId
                val current = state.value
                if (id == null) {
                    if (current.editing != null) reduce { copy(composer = draftBeforeEdit, editing = null) }
                    draftBeforeEdit = ""
                    return
                }
                val message = current.thread.messages.firstOrNull { it.id == id && it.senderId == chat.viewer } ?: return
                if (current.editing == null) draftBeforeEdit = current.composer
                reduce { copy(composer = message.body, editing = id, replyTo = null) }
            }
            ThreadIntent.LoadOlder -> launch("older") { thread.loadOlder().report() }
            is ThreadIntent.Retry -> launch { thread.retry(intent.clientMsgId) }
            is ThreadIntent.Discard -> launch { thread.discard(intent.clientMsgId) }
            is ThreadIntent.Edit -> launch { thread.edit(intent.messageId, intent.body).report() }
            is ThreadIntent.Delete -> launch { thread.delete(intent.messageId).report() }
            ThreadIntent.Reconnect -> chat.reconnect()
            is ThreadIntent.Viewed -> launch("viewed") {
                thread.markDelivered(intent.uptoSeq)
                thread.markRead(intent.uptoSeq)
            }
        }
    }

    private fun StapelResult<Unit, ChatApiError>.report() {
        if (this is StapelResult.Err) emit(ThreadEffect.Failed(error))
    }
}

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
