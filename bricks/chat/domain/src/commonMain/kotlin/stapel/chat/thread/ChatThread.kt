package stapel.chat.thread

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.StapelChat
import stapel.chat.api.error.ChatApiError
import stapel.chat.api.model.ActivityRequest
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.ListConversationsMessagesDirection
import stapel.chat.api.model.MarkReadRequest
import stapel.chat.api.model.PatchedEditMessageRequest
import stapel.chat.internal.ActivitySignal
import stapel.chat.internal.ChatSpecs
import stapel.chat.internal.ChatWire
import stapel.chat.internal.DeliveredSignal
import stapel.chat.internal.PresenceSignal
import stapel.chat.internal.ReadSignal
import stapel.chat.model.Activity
import stapel.chat.model.ChatMessage
import stapel.chat.model.OutboxEntry
import stapel.chat.model.toChatMessage
import stapel.realtime.RealtimeFrame
import stapel.realtime.RealtimeProtocol
import stapel.realtime.RealtimeSubscription
import stapel.realtime.StreamState
import stapel.realtime.StreamStatus
import stapel.realtime.socketUrl
import stapel.result.StapelResult
import stapel.wire.Maybe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * What a thread screen renders.
 *
 * @property conversationId the conversation.
 * @property messages committed messages, ascending by `seq` (tombstones purged).
 * @property pending the person's unconfirmed sends, in compose order; an entry with a `failure` was refused.
 * @property activity what the other participants are doing now (typing, recording), already expired ones
 *   removed; never the viewer's own.
 * @property conversation the conversation row: participants with read/delivery markers and presence
 *   (`online`, `last_seen_at` — the other person's own sockets, never this client's).
 * @property hasOlder older history can be loaded with [ChatThread.loadOlder].
 * @property stream the thread socket's status (`Live`, `Reconnecting`, `Resync`, `Refused`, …).
 * @property shown a thread is on screen (from the cache or the server); false only before the first load.
 * @property loadingOlder an older page is being fetched.
 * @property error the last failed load, or null.
 */
public data class ThreadState(
    val conversationId: String,
    val messages: List<ChatMessage> = emptyList(),
    val pending: List<OutboxEntry> = emptyList(),
    val activity: List<Activity> = emptyList(),
    val conversation: ConversationResponse? = null,
    val hasOlder: Boolean = false,
    val stream: StreamStatus? = null,
    val shown: Boolean = false,
    val loadingOlder: Boolean = false,
    val error: ChatApiError? = null,
)

/**
 * One conversation: history anchored on `seq` from REST, live changes from the conversation's resumable
 * stream, sends through the outbox. Create it with `StapelChat.thread(id)`, [open] it while its screen is
 * shown and [close] it after.
 *
 * The client loop it runs (the backend's, in full): draw the cached snapshot; hydrate over REST when there
 * is none (the conversation's `last_seq` read BEFORE the page becomes the cursor, so anything newer is
 * replayed); open `socket_path` with `hello{cursor}`; upsert every `replay`/`live` by id, order by the
 * payload's `seq`, keep the envelope's `seq` as the cursor, purge tombstones; on `resync` re-hydrate and
 * hello again; flush the outbox after each `welcome`.
 */
public class ChatThread internal constructor(
    private val chat: StapelChat,
    /** The conversation id. */
    public val conversationId: String,
) {
    private val deps = chat.deps
    private val api = deps.api
    private val spec = ChatSpecs.thread(conversationId)
    private val mutex = Mutex()
    private val job = SupervisorJob(deps.scope.coroutineContext[Job])
    private val scope = CoroutineScope(deps.scope.coroutineContext + job)
    private var snapshot = ThreadSnapshot(conversationId)
    private var activities = mapOf<String, Activity>()
    private var subscription: RealtimeSubscription? = null
    private var opened = false
    private var localRead = 0L
    private var localDelivered = 0L
    private var lastActivity: Pair<String, Instant>? = null
    private var activityTtl: Duration = DEFAULT_ACTIVITY_TTL

    private val _state = MutableStateFlow(ThreadState(conversationId))

    /** The thread as a screen renders it. */
    public val state: StateFlow<ThreadState> = _state.asStateFlow()

    private val outboxListener: (List<OutboxEntry>) -> Unit = { entries ->
        _state.update { it.copy(pending = entries.filter { e -> e.conversationId == conversationId }) }
    }

    private fun viewer(): String? = chat.config.viewer()

    /**
     * Starts the thread: the cached snapshot at once, a REST hydration when nothing is cached (a refreshed
     * conversation row otherwise), then the socket. Idempotent. Returns the hydration's failure, if any;
     * a cached thread stays shown when the refresh fails.
     */
    public suspend fun open(): StapelResult<Unit, ChatApiError> {
        if (opened) return StapelResult.Ok(Unit)
        opened = true
        chat.outbox.listeners += outboxListener
        outboxListener(chat.outbox.entries())
        val cached = deps.cache.peek(spec)?.data
        mutex.withLock { if (cached != null) snapshot = cached }
        publish(shown = cached != null)
        val loaded = if (cached == null || cached.conversation == null) hydrate() else refreshConversation()
        if (loaded is StapelResult.Err && snapshot.conversation == null) {
            _state.update { it.copy(error = loaded.error) }
            return loaded
        }
        subscribe()
        return StapelResult.Ok(Unit)
    }

    /** Stops the socket and every job of this thread. The handle cannot be reopened. */
    public fun close() {
        chat.outbox.listeners -= outboxListener
        subscription?.close()
        subscription = null
        scope.cancel()
    }

    private fun subscribe() {
        val row = snapshot.conversation
        val path = row?.socketPath ?: "ws/chat/$conversationId"
        val stream = row?.streamKey ?: ChatWire.conversationStream(conversationId)
        val sub = deps.realtime.subscribe(
            stream = stream,
            url = socketUrl(chat.config.socketBaseUrl(), path),
            lastSeq = { snapshot.cursor },
            onFrame = ::onFrame,
        )
        subscription = sub
        scope.launch {
            var wasUp = false
            sub.status.collect { status ->
                _state.update { it.copy(stream = status) }
                val up = status.state == StreamState.Replaying || status.state == StreamState.Live
                if (up && !wasUp) flush()
                wasUp = up
                if (status.state == StreamState.Resync) {
                    if (hydrate() is StapelResult.Ok) sub.resubscribe()
                }
            }
        }
    }

    /** Fetches the conversation and the newest history page and makes them the snapshot. */
    private suspend fun hydrate(): StapelResult<Unit, ChatApiError> {
        val row = when (val r = api.getConversations(conversationId)) {
            is StapelResult.Ok -> r.value
            is StapelResult.Err -> return r
        }
        val page = when (val r = api.listConversationsMessages(conversationId, limit = chat.config.pageSize)) {
            is StapelResult.Ok -> r.value
            is StapelResult.Err -> return r
        }
        mutate { held ->
            ThreadSnapshot(
                conversationId = conversationId,
                cursor = maxOf(held.cursor, row.lastSeq.toLong()),
                olderAnchor = page.nextCursor?.text,
                hasOlder = page.hasNext,
                conversation = row,
                purged = held.purged,
            ).upsertAll(page.items.map { it.toChatMessage() })
        }
        localRead = maxOf(localRead, viewer()?.let(snapshot::readMarker) ?: 0L)
        publish(shown = true, error = null)
        return StapelResult.Ok(Unit)
    }

    private suspend fun refreshConversation(): StapelResult<Unit, ChatApiError> =
        when (val r = api.getConversations(conversationId)) {
            is StapelResult.Ok -> {
                mutate { it.copy(conversation = r.value) }
                localRead = maxOf(localRead, viewer()?.let(snapshot::readMarker) ?: 0L)
                StapelResult.Ok(Unit)
            }
            is StapelResult.Err -> r
        }

    /** Loads the next older page of history (anchored on `seq`). */
    public suspend fun loadOlder(): StapelResult<Unit, ChatApiError> {
        val anchor = snapshot.olderAnchor ?: return StapelResult.Ok(Unit)
        _state.update { it.copy(loadingOlder = true) }
        val result = api.listConversationsMessages(
            conversationId,
            anchor = anchor,
            direction = ListConversationsMessagesDirection.Next,
            limit = chat.config.pageSize,
        )
        return when (result) {
            is StapelResult.Ok -> {
                mutate {
                    it.upsertAll(result.value.items.map { m -> m.toChatMessage() })
                        .copy(olderAnchor = result.value.nextCursor?.text, hasOlder = result.value.hasNext)
                }
                _state.update { it.copy(loadingOlder = false) }
                StapelResult.Ok(Unit)
            }
            is StapelResult.Err -> {
                _state.update { it.copy(loadingOlder = false, error = result.error) }
                result
            }
        }
    }

    /**
     * Sends a message: it shows at once as a pending bubble with a fresh `client_msg_id`, goes into the
     * outbox, and is posted over REST (idempotent by that id). Offline it waits and is sent after the next
     * `welcome`. Returns the `client_msg_id`.
     */
    public suspend fun send(body: String, replyTo: String? = null, attachments: List<JsonElement> = emptyList()): String {
        val id = deps.ids.uuid()
        chat.outbox.add(OutboxEntry(id, conversationId, body, replyTo, attachments, deps.clock.now()))
        flush()
        return id
    }

    /** Sends a refused entry again (after the person changed nothing, or something else changed). */
    public suspend fun retry(clientMsgId: String) {
        chat.outbox.clearFailure(clientMsgId)
        flush()
    }

    /** Drops a pending or refused entry. */
    public suspend fun discard(clientMsgId: String): Unit = chat.outbox.remove(clientMsgId)

    /** Sends whatever this conversation has waiting in the outbox. */
    public suspend fun flush() {
        chat.outbox.flush(conversationId) { committed -> mutate { it.upsert(committed) } }
    }

    /** Edits the person's own message; the committed row (with a fresh `rev_seq`) is applied. */
    public suspend fun edit(messageId: String, body: String): StapelResult<Unit, ChatApiError> =
        when (val r = api.patchConversationsMessages(conversationId, messageId, PatchedEditMessageRequest(Maybe.Present(body)))) {
            is StapelResult.Ok -> {
                mutate { it.upsert(r.value.toChatMessage()) }
                StapelResult.Ok(Unit)
            }
            is StapelResult.Err -> r
        }

    /** Deletes the person's own message; the answer is its tombstone, which purges it here. */
    public suspend fun delete(messageId: String): StapelResult<Unit, ChatApiError> =
        when (val r = api.deleteConversationsMessages(conversationId, messageId)) {
            is StapelResult.Ok -> {
                mutate { it.upsert(r.value.toChatMessage()) }
                StapelResult.Ok(Unit)
            }
            is StapelResult.Err -> r
        }

    /**
     * Moves the viewer's read marker to the message `seq` [uptoSeq] (never back). Over the socket when it
     * is open, over REST otherwise.
     */
    public suspend fun markRead(uptoSeq: Long) {
        if (uptoSeq <= localRead) return
        localRead = uptoSeq
        viewer()?.let { me -> mutate { it.withRead(me, uptoSeq) } }
        val sent = subscription?.send("read", JsonObject(mapOf("upto_seq" to JsonPrimitive(uptoSeq)))) == true
        if (!sent) api.conversationsRead(conversationId, MarkReadRequest(uptoSeq.toInt()))
    }

    /** Moves the viewer's delivery marker ("this device holds it", distinct from read). */
    public suspend fun markDelivered(uptoSeq: Long) {
        if (uptoSeq <= localDelivered) return
        localDelivered = uptoSeq
        val sent = subscription?.send("delivered", JsonObject(mapOf("upto_seq" to JsonPrimitive(uptoSeq)))) == true
        if (!sent) api.conversationsRead(conversationId, MarkReadRequest(localRead.toInt(), deliveredUptoSeq = uptoSeq.toInt()))
    }

    /**
     * Announces the viewer's activity ([state] from the backend's registry: `typing`, `recording_audio`,
     * …). The same state is re-sent no faster than its `ttl_s`; there is no "stopped" call, it lapses.
     */
    public suspend fun setActivity(state: String = "typing") {
        val now = deps.clock.now()
        lastActivity?.let { (held, at) -> if (held == state && now - at < activityTtl) return }
        lastActivity = state to now
        val sent = subscription?.send("activity", JsonObject(mapOf("state" to JsonPrimitive(state)))) == true
        if (!sent) {
            val r = api.conversationsActivity(conversationId, ActivityRequest(state))
            if (r is StapelResult.Ok && r.value.ttlS > 0) activityTtl = r.value.ttlS.seconds
        }
    }

    // ---- the socket ------------------------------------------------------------------------------------

    private suspend fun onFrame(frame: RealtimeFrame) {
        when (frame.type) {
            RealtimeProtocol.REPLAY, RealtimeProtocol.LIVE -> {
                val message = ChatWire.message(frame.payload) ?: return
                mutate { it.upsert(message, frame.envelopeSeq) }
                val echo = message.clientMsgId
                if (echo != null && chat.outbox.entries().any { it.clientMsgId == echo }) chat.outbox.remove(echo)
            }
            ChatWire.SIGNAL_READ -> ChatWire.decode(frame.payload, ReadSignal.serializer())?.let { s ->
                mutate { it.withRead(s.userId, s.lastReadSeq) }
            }
            ChatWire.SIGNAL_DELIVERED -> ChatWire.decode(frame.payload, DeliveredSignal.serializer())?.let { s ->
                mutate { it.withDelivered(s.userId, s.lastDeliveredSeq) }
            }
            ChatWire.SIGNAL_PRESENCE -> ChatWire.decode(frame.payload, PresenceSignal.serializer())?.let { s ->
                mutate { it.withPresence(s.userId, s.online, s.lastSeenAt, s.onlineUntil) }
            }
            ChatWire.SIGNAL_ACTIVITY -> ChatWire.decode(frame.payload, ActivitySignal.serializer())?.let(::onActivity)
        }
    }

    private fun onActivity(signal: ActivitySignal) {
        if (signal.userId == viewer()) return
        if (signal.state == "idle" || signal.ttlSeconds <= 0) {
            activities = activities - signal.userId
        } else {
            val ttl = signal.ttlSeconds.seconds
            activities = activities + (signal.userId to Activity(signal.userId, signal.state, deps.clock.now() + ttl))
            scope.launch {
                delay(ttl)
                publish()
            }
        }
        publish()
    }

    private suspend fun mutate(transform: (ThreadSnapshot) -> ThreadSnapshot) {
        val next = mutex.withLock {
            snapshot = transform(snapshot)
            snapshot
        }
        deps.cache.write(spec, next)
        publish()
    }

    private fun publish(shown: Boolean? = null, error: ChatApiError? = _state.value.error) {
        val now = deps.clock.now()
        activities = activities.filterValues { it.until > now }
        val held = snapshot
        _state.update {
            it.copy(
                messages = held.messages,
                conversation = held.conversation,
                hasOlder = held.hasOlder,
                activity = activities.values.sortedBy { a -> a.userId },
                shown = shown ?: it.shown || held.conversation != null,
                error = error,
            )
        }
    }

    private companion object {
        val DEFAULT_ACTIVITY_TTL: Duration = 5.seconds
    }
}
