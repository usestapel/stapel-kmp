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
 */
public data class ThreadViewState(
    val thread: ThreadState,
    val items: List<ThreadItem> = emptyList(),
    val composer: String = "",
)

/** What the thread screen can ask. */
public sealed interface ThreadIntent {
    /** The compose box changed; announces typing (throttled by the activity's ttl). */
    public data class ComposerChanged(
        /** The new text. */
        val text: String,
    ) : ThreadIntent

    /** Send the composer's text. */
    public data object Send : ThreadIntent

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
            thread.state.collect { held -> reduce { copy(thread = held, items = itemsOf(held, chat.viewer)) } }
        }
    }

    override suspend fun handle(intent: ThreadIntent) {
        when (intent) {
            is ThreadIntent.ComposerChanged -> {
                reduce { copy(composer = intent.text) }
                if (intent.text.isNotBlank()) launch("activity") { thread.setActivity("typing") }
            }
            ThreadIntent.Send -> {
                val text = state.value.composer.trim()
                if (text.isEmpty()) return
                reduce { copy(composer = "") }
                launch { thread.send(text) }
            }
            ThreadIntent.LoadOlder -> launch("older") { thread.loadOlder().report() }
            is ThreadIntent.Retry -> launch { thread.retry(intent.clientMsgId) }
            is ThreadIntent.Discard -> launch { thread.discard(intent.clientMsgId) }
            is ThreadIntent.Edit -> launch { thread.edit(intent.messageId, intent.body).report() }
            is ThreadIntent.Delete -> launch { thread.delete(intent.messageId).report() }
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
