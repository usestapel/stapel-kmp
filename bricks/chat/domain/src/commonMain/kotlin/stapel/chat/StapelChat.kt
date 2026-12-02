package stapel.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import stapel.cache.StapelCache
import stapel.chat.api.ChatApi
import stapel.chat.api.error.ChatApiError
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.api.wire.ChatWire
import stapel.chat.internal.ChatSpecs
import stapel.chat.model.ChatMessage
import stapel.chat.model.OutboxEntry
import stapel.chat.model.toChatMessage
import stapel.chat.thread.ChatThread
import stapel.realtime.RealtimeClient
import stapel.realtime.RealtimeState
import kotlinx.coroutines.flow.StateFlow
import stapel.result.StapelResult
import stapel.result.TransportCarrier
import stapel.result.TransportFailure
import stapel.runtime.IdGenerator
import kotlin.time.Clock

/**
 * Where the chat library finds the things it does not own.
 *
 * @property socketBaseUrl the chat service's HTTP base URL; socket URLs are built beside it
 *   (`https://host/…` + a row's `socket_path` → `wss://host/ws/chat/<id>`).
 * @property viewer the signed-in account id, or null (the inbox stream key and "is this mine").
 * @property pageSize messages per history page.
 * @property inboxPath the inbox socket route (`ws/chat/inbox` on the shipped backend).
 */
public class ChatConfig(
    public val socketBaseUrl: () -> String,
    public val viewer: () -> String?,
    public val pageSize: Int = 50,
    public val inboxPath: String = ChatWire.Sockets.INBOX_PATH,
)

/**
 * Collaborators of [StapelChat].
 *
 * @property api the generated client.
 * @property cache the app's cache (threads, the inbox page and the outbox are stored in it).
 * @property realtime the app's realtime client.
 * @property scope the application scope (socket consumers, typing expiry).
 * @property clock time source (outbox timestamps, activity expiry).
 * @property ids `client_msg_id` source.
 */
public class ChatDependencies(
    public val api: ChatApi,
    public val cache: StapelCache,
    public val realtime: RealtimeClient,
    public val scope: CoroutineScope,
    public val clock: Clock,
    public val ids: IdGenerator,
)

/**
 * The chat library's entry: one per app. The conversation list is [inbox]; a thread is [thread], opened
 * by its screen and closed when the screen goes. Sockets are the module (the backend has no polling mode);
 * REST serves history, hydration, the sends and the writes a socket does not own.
 */
public class StapelChat(
    internal val deps: ChatDependencies,
    internal val config: ChatConfig,
) {
    internal val outbox: Outbox = Outbox(deps)

    /** The conversation list and its inbox stream. */
    public val inbox: ChatInbox = ChatInbox(this)

    /** The realtime transport's state, for the "reconnecting" / degradation indicator. */
    public val realtimeState: StateFlow<RealtimeState> get() = deps.realtime.state

    /** The signed-in account id, or null. */
    public val viewer: String? get() = config.viewer()

    /** Try the sockets again now (the action beside a refused or degraded indicator). */
    public fun reconnect(): Unit = deps.realtime.reconnect()

    /** A handle on one conversation; call [ChatThread.open] to start it and [ChatThread.close] to stop it. */
    public fun thread(conversationId: String): ChatThread = ChatThread(this, conversationId)
}

/**
 * The durable outbox: sends survive a dropped connection and a process restart (with a durable cache).
 *
 * Rules: one entry per `client_msg_id`; entries of a conversation are sent in order, and a transient
 * failure (no response, 5xx) stops the walk so a later message never overtakes an earlier one; a refusal
 * (4xx) marks that entry failed and the walk goes on; an entry leaves the outbox when the committed row
 * with its `client_msg_id` arrives by either path.
 */
internal class Outbox(private val deps: ChatDependencies) {
    private val mutex = Mutex()
    private val flushing = Mutex()
    private var loaded: List<OutboxEntry>? = null
    val listeners = mutableListOf<(List<OutboxEntry>) -> Unit>()

    suspend fun entries(): List<OutboxEntry> = mutex.withLock { load() }

    private suspend fun load(): List<OutboxEntry> =
        loaded ?: (deps.cache.peek(ChatSpecs.outbox)?.data ?: emptyList()).also { loaded = it }

    private suspend fun change(transform: (List<OutboxEntry>) -> List<OutboxEntry>) {
        val next = mutex.withLock {
            val updated = transform(load())
            loaded = updated
            deps.cache.write(ChatSpecs.outbox, updated)
            updated
        }
        listeners.toList().forEach { it(next) }
    }

    suspend fun add(entry: OutboxEntry) = change { list -> list.filterNot { it.clientMsgId == entry.clientMsgId } + entry }

    suspend fun remove(clientMsgId: String) = change { list -> list.filterNot { it.clientMsgId == clientMsgId } }

    suspend fun markFailed(clientMsgId: String, code: String?) =
        change { list -> list.map { if (it.clientMsgId == clientMsgId) it.copy(failure = code ?: "unknown") else it } }

    suspend fun clearFailure(clientMsgId: String) =
        change { list -> list.map { if (it.clientMsgId == clientMsgId) it.copy(failure = null) else it } }

    /** Sends the waiting entries of [conversationId] in order; [onCommitted] receives each committed row. */
    suspend fun flush(conversationId: String, onCommitted: suspend (ChatMessage) -> Unit) {
        flushing.withLock {
            for (entry in entries().filter { it.conversationId == conversationId && it.failure == null }) {
                val request = SendMessageRequest(
                    body = entry.body,
                    attachments = entry.attachments.takeIf { it.isNotEmpty() },
                    replyTo = entry.replyTo,
                    clientMsgId = entry.clientMsgId,
                )
                when (val result = deps.api.createConversationsMessages(conversationId, request)) {
                    is StapelResult.Ok -> {
                        onCommitted(result.value.toChatMessage())
                        remove(entry.clientMsgId)
                    }
                    is StapelResult.Err -> {
                        if (isTransient(result.error)) return
                        markFailed(entry.clientMsgId, result.error.code.value)
                    }
                }
            }
        }
    }
}

/** No answer, or a server fault: the send is retried later, never reported as refused. */
internal fun isTransient(error: ChatApiError): Boolean {
    if (error is TransportCarrier && error.failure is TransportFailure.NoResponse) return true
    val status = error.status
    return status == null || status >= 500 || status == 429
}
