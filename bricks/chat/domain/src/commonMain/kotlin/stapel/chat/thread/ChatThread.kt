package stapel.chat.thread

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import stapel.chat.Attempt
import stapel.chat.OutboxSender
import stapel.chat.StapelChat
import stapel.chat.isTransient
import stapel.chat.api.error.ChatApiError
import stapel.chat.api.model.ActivityRequest
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.ConversationResponseKind
import stapel.chat.api.model.ListConversationsMessagesDirection
import stapel.chat.api.model.MarkReadRequest
import stapel.chat.api.model.PatchedEditMessageRequest
import stapel.chat.api.wire.ChatActivityPayload
import stapel.chat.api.wire.ChatDeliveredPayload
import stapel.chat.api.wire.ChatPresenceChangedPayload
import stapel.chat.api.wire.ChatReadPayload
import stapel.chat.api.wire.ChatRoomUpdatedPayload
import stapel.chat.api.wire.ChatWire
import stapel.chat.api.wire.ClientActivityPayload
import stapel.chat.api.wire.ClientDeliveredPayload
import stapel.chat.api.wire.ClientReadPayload
import stapel.chat.api.wire.ClientViewingPayload
import stapel.chat.internal.ChatSocket
import stapel.chat.internal.ChatSpecs
import stapel.chat.model.Activity
import stapel.chat.model.ChatKickReason
import stapel.chat.model.ChatMessage
import stapel.chat.model.SendRefusal
import stapel.chat.model.ThreadAccess
import stapel.chat.model.OutboxEntry
import stapel.audio.RecordedAudio
import stapel.cache.BoundEntry
import stapel.chat.model.toChatMessage
import stapel.realtime.RealtimeFrame
import stapel.realtime.RealtimeProtocol
import stapel.realtime.RealtimeRefusal
import stapel.realtime.RealtimeSubscription
import stapel.realtime.StreamState
import stapel.realtime.StreamStatus
import stapel.realtime.socketUrlOrNull
import stapel.result.StapelResult
import stapel.runtime.AppPhase
import stapel.wire.KeyPattern
import stapel.wire.Maybe
import stapel.wire.sameAccount
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.withContext
import stapel.wire.CallAccount
import kotlin.coroutines.EmptyCoroutineContext

/**
 * What a thread screen renders.
 *
 * @property conversationId the conversation.
 * @property messages committed messages, ascending by `seq` (tombstones purged).
 * @property pending the person's unconfirmed sends, in compose order; an entry with a `failure` was refused.
 * @property activity what the other participants are doing now (typing, recording), already expired ones
 *   removed; never the viewer's own.
 * @property conversation the conversation row: participants with read/delivery markers and presence
 *   (`online`, `last_seen_at` — the other person's own sockets, never this client's). While nothing is [shown]
 *   it is the row the conversation list holds, if any: good for a title, its markers and presence may be old.
 * @property hasOlder older history can be loaded with [ChatThread.loadOlder].
 * @property stream the thread socket's status (`Live`, `Reconnecting`, `Resync`, `Refused`, …).
 * @property shown a thread is on screen (from the cache or the server); false only before the first load.
 * @property loadingOlder an older page is being fetched.
 * @property error the last failed load, or null.
 * @property access whether the viewer can write here (a closed room, a room that forbids the viewer to
 *   post, a subscription the server ended); a screen shows the reason in the composer's place.
 * @property purged ids of messages that left this thread (deleted, or moved to another room): a quote of
 *   one says so, and a reply or an edit aimed at one is dropped.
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
    val access: ThreadAccess = ThreadAccess.Writable,
    val purged: Set<String> = emptySet(),
)

/**
 * One conversation: history anchored on `seq` from REST, live changes from the conversation's resumable
 * stream, sends through the outbox. Create it with `StapelChat.thread(id)`, [open] it while its screen is
 * shown and [close] it after; every handle is closed, opened or not.
 *
 * The client loop it runs (the backend's, in full): draw the cached snapshot; hydrate over REST when there
 * is none (the conversation's `last_seq` read BEFORE the page becomes the cursor, so anything newer is
 * replayed); open `socket_path` with `hello{cursor}`; upsert every `replay`/`live` by id, order by the
 * payload's `seq`, keep the envelope's `seq` as the cursor, purge tombstones; on `resync` re-hydrate and
 * hello again; flush the outbox after each `welcome`.
 *
 * Room lifecycle: `chat.room.updated` updates the held row (a closed room makes [ThreadState.access]
 * [ThreadAccess.RoomClosed]); a send refused as `room_closed` / `write_forbidden` (REST or socket) is
 * marked failed, never retried by the outbox, and re-reads the row. A `kick` ends the thread
 * ([ThreadAccess.Ended]): the subscription is released, and for `access_revoked` the cached thread, its
 * inbox row and its outbox entries are dropped and the held messages cleared.
 *
 * Handles of one conversation share one live thread and one stream subscription: a screen opened again
 * while the previous one is still leaving (a swipe back's exit animation, a pane change) joins it, and the
 * stream closes when the last handle does. A handle closed before its open finished leaves nothing
 * subscribed.
 */
public class ChatThread internal constructor(
    private val core: ThreadCore,
) {
    private var opened = false
    private var closed = false
    private var viewing = false

    /** The conversation id. */
    public val conversationId: String get() = core.conversationId

    /** The thread as a screen renders it. */
    public val state: StateFlow<ThreadState> get() = core.state

    /**
     * Starts the thread: the cached snapshot at once, a REST hydration when nothing is cached (a refreshed
     * conversation row otherwise), then the socket. Idempotent; a closed handle does nothing. Returns the
     * hydration's failure, if any; a cached thread stays shown when the refresh fails. The start belongs to
     * the conversation, not to the caller: cancelling this call stops waiting for it, never another handle's.
     */
    public suspend fun open(): StapelResult<Unit, ChatApiError> {
        if (opened || closed) return StapelResult.Ok(Unit)
        opened = true
        return core.start()
    }

    /**
     * Runs a start again that failed with nothing to show (the screen's retry): [ThreadState.error] is cleared
     * while it runs. Does nothing for a thread that is shown, not opened or closed; calls made while one runs
     * join it.
     */
    public suspend fun reload(): StapelResult<Unit, ChatApiError> =
        if (!opened || closed) StapelResult.Ok(Unit) else core.start()

    /** Lets go of the thread; the socket and every job stop when no other handle holds it. Not reopenable. */
    public fun close() {
        if (closed) return
        setViewing(false)
        closed = true
        core.release()
    }

    /** Loads the next older page of history (anchored on `seq`). */
    public suspend fun loadOlder(): StapelResult<Unit, ChatApiError> = core.loadOlder()

    /**
     * Makes the message [messageId] one of [ThreadState.messages], and says whether it is. A message a push
     * names is often newer than the cached page, so the held messages are looked at first, then what the
     * socket's first replay brings (waited for, up to [REPLAY_WAIT]); only then the server is asked for the
     * message's own `seq`: a newer one takes the newest page, an older one the pages between it and the
     * oldest held message. False when the server has no such message for the viewer, when it lies further
     * back than [FIND_REACH] messages, or when the server cannot be asked for a long time.
     */
    public suspend fun find(messageId: String): Boolean = core.find(messageId) == Lookup.Found

    /** [find], telling a message that is not there from one that could not be asked for. */
    internal suspend fun lookUp(messageId: String): Lookup = core.find(messageId)

    /**
     * Sends a message: it shows at once as a pending bubble with a fresh `client_msg_id`, goes into the
     * outbox, and is posted over REST (idempotent by that id). A send that fails for a reason that may pass
     * waits ([OutboxEntry.waitingToRetry]) and is tried again while the thread is open. Returns the
     * `client_msg_id`.
     */
    public suspend fun send(body: String, replyTo: String? = null, attachments: List<JsonElement> = emptyList()): String =
        core.send(body, replyTo, attachments)

    /**
     * Sends a voice message: the pending bubble shows at once (it plays [audio]'s file and draws the
     * recorder's waveform), the outbox uploads the recording ([stapel.wire.MediaPurpose.Audio]) and then
     * posts the message carrying the stored reference as an `audio` attachment. The outbox owns the file
     * from here: it is deleted once the message is committed or discarded. Returns the `client_msg_id`.
     */
    public suspend fun sendVoice(audio: RecordedAudio, replyTo: String? = null): String = core.sendVoice(audio, replyTo)

    internal suspend fun storeVoice(clientMsgId: String, audio: RecordedAudio, replyTo: String?) =
        core.storeVoice(clientMsgId, audio, replyTo)

    /** Keeps a message in the outbox, in the place of [clientMsgId] when that one is held; [flush] sends it. */
    internal suspend fun store(clientMsgId: String?, body: String, replyTo: String?, attachments: List<JsonElement>) {
        core.store(clientMsgId, body, replyTo, attachments)
    }

    /**
     * Sends the refused entry [clientMsgId] with new content, under its id and in its place. A message the outbox no
     * longer holds is sent as a new one.
     */
    public suspend fun resend(clientMsgId: String, body: String, replyTo: String? = null, attachments: List<JsonElement> = emptyList()): Unit =
        core.resend(clientMsgId, body, replyTo, attachments)

    /**
     * Sends a refused entry again, or one that is waiting to be retried, at once; nothing for one that can only be
     * refused again ([OutboxEntry.canRetry]: [resend] it).
     */
    public suspend fun retry(clientMsgId: String): Unit = core.retry(clientMsgId)

    internal suspend fun keepUploading(clientMsgId: String, body: String, replyTo: String?, names: List<JsonElement>): Unit =
        core.keepUploading(clientMsgId, body, replyTo, names)

    /** Drops a pending or refused entry. */
    public suspend fun discard(clientMsgId: String): Unit = core.discard(clientMsgId)

    /** Sends whatever this conversation has waiting in the outbox. */
    public suspend fun flush(): Unit = core.flush()

    /** Edits the person's own message; the committed row (with a fresh `rev_seq`) is applied. */
    public suspend fun edit(messageId: String, body: String): StapelResult<Unit, ChatApiError> = core.edit(messageId, body)

    /** Deletes the person's own message; the answer is its tombstone, which purges it here. */
    public suspend fun delete(messageId: String): StapelResult<Unit, ChatApiError> = core.delete(messageId)

    /**
     * Moves the viewer's read marker to the message `seq` [uptoSeq] (never back). Over the socket when it
     * is open, over REST otherwise.
     */
    public suspend fun markRead(uptoSeq: Long): Unit = core.markRead(uptoSeq)

    /** Moves the viewer's delivery marker ("this device holds it", distinct from read). */
    public suspend fun markDelivered(uptoSeq: Long): Unit = core.markDelivered(uptoSeq)

    /**
     * Announces the viewer's activity ([state] from the backend's registry: `typing`, `recording_audio`,
     * …). The same state is re-sent no faster than its `ttl_s`; there is no "stopped" call, it lapses.
     */
    public suspend fun setActivity(state: String = "typing"): Unit = core.setActivity(state)

    /**
     * Says whether this handle's thread is on the person's screen. While it is, the app is in the
     * foreground and the socket is up, a direct conversation announces it to the server every
     * [VIEWING_PERIOD], which holds back this person's own notifications for it; the announcement is taken
     * back at once when any of that ends, and before the socket closes. The server decides whether it wants
     * the announcement (capability `viewing_lease_s`, 0 = nothing is sent), and a change of that is followed
     * while the thread is shown. Handles of one conversation
     * count together; [close] ends this one's.
     */
    public fun setViewing(active: Boolean) {
        if (closed || active == viewing) return
        viewing = active
        core.viewing(active)
    }

    /** The thread's timings and bounds. */
    public companion object {
        /** How long [find] waits for the socket's first replay before it asks the server. */
        public val REPLAY_WAIT: Duration = 8.seconds

        /** How many messages before the oldest held one [find] loads at most. */
        public const val FIND_REACH: Int = 1000

        /** The repeat the backend asks for (its lease holds for at least two of them). */
        public val VIEWING_PERIOD: Duration = 4.seconds
    }
}

/** How [ThreadCore.find] ended. */
internal enum class Lookup {
    /** The message is one of the held ones. */
    Found,

    /** The server has no such message for the viewer, or it lies out of reach. */
    Missing,

    /** The server could not be asked. */
    Unreachable,
}

/** No message has this position. */
private const val NO_SUCH_MESSAGE = -1L

/**
 * The live thread of one conversation, shared by its open handles through `StapelChat`'s thread registry:
 * the snapshot, the stream subscription and the jobs. [start] runs once in the thread's own scope (a caller's cancellation
 * does not cancel it); [shutdown] stops everything, and a start still running then subscribes nothing.
 */
internal class ThreadCore(
    private val chat: StapelChat,
    val conversationId: String,
) {
    private val deps = chat.deps
    private val api = deps.api
    /** [StapelChat.accountChanges] when this thread was made: it serves that account only. */
    val account: Int = chat.accountChanges.value
    private val spec = ChatSpecs.thread(conversationId)

    /** See [writtenBy]. */
    private var writer: String? = chat.config.viewer()

    /** The workspace this conversation was opened in; what is written here is sent as it. */
    private val workspace: String? = chat.config.workspace()

    /** The cached thread in the partition of [home]; see [store]. */
    private var stored: BoundEntry<ThreadSnapshot>? = null

    /** Whose thread this is: the viewer and the workspace when its cache entry was first found open. */
    private var home: Pair<String?, String?>? = null
    private val mutex = Mutex()
    private val job = SupervisorJob(deps.scope.coroutineContext[Job])
    private val scope = CoroutineScope(deps.scope.coroutineContext + job)
    private var snapshot = ThreadSnapshot(conversationId)

    /** The conversation list's row, what the thread is titled with until its own is loaded. */
    private var preview: ConversationResponse? = null
    private var activities = mapOf<String, Activity>()
    private val closed = MutableStateFlow(false)
    private val subscriptionRef = MutableStateFlow<RealtimeSubscription?>(null)
    private val subscription: RealtimeSubscription? get() = subscriptionRef.value
    private val starting = Mutex()
    private var startup: Deferred<StapelResult<Unit, ChatApiError>>? = null
    private var listening = false
    private var startFailed = false
    private val viewers = MutableStateFlow(0)

    /** The server was last told that the thread is on screen. */
    private var announced = false
    private var localRead = 0L
    private var localDelivered = 0L
    private var lastActivity: Pair<String, Instant>? = null
    private var ended: ThreadAccess.Ended? = null
    private var activityTtl: Duration = DEFAULT_ACTIVITY_TTL

    private val _state = MutableStateFlow(ThreadState(conversationId))

    val state: StateFlow<ThreadState> = _state.asStateFlow()

    private val outboxListener: (List<OutboxEntry>) -> Unit = { entries ->
        _state.update { it.copy(pending = entries.filter { e -> e.conversationId == conversationId }) }
    }

    private fun viewer(): String? = chat.config.viewer()

    /** The outbox's way back to this thread when a wait is over. */
    private val outboxSender = OutboxSender(conversationId) { attempt ->
        if (account == chat.accountChanges.value) scope.launch { flush(attempt) }
    }

    /**
     * Joins the start: the first call runs it, later calls wait for the same one; a start that failed
     * before anything was shown runs again for the next caller.
     */
    suspend fun start(): StapelResult<Unit, ChatApiError> {
        val run = starting.withLock {
            val held = startup
            if (held != null && !(held.isCompleted && startFailed)) held else scope.async { startOnce() }.also { startup = it }
        }
        return run.await()
    }

    private suspend fun startOnce(): StapelResult<Unit, ChatApiError> {
        startFailed = false
        _state.update { it.copy(error = null) }
        if (!listening) {
            listening = true
            chat.outbox.listeners += outboxListener
            outboxListener(chat.outbox.shown(chat.outbox.entries()))
            chat.outbox.attach(outboxSender)
        }
        val cached = store()?.peek()?.data
        mutex.withLock { if (cached != null && snapshot.conversation == null) snapshot = cached }
        if (snapshot.conversation == null) {
            preview = chat.inbox.heldRow(conversationId).takeIf { account == chat.accountChanges.value }
        }
        publish(shown = snapshot.conversation != null)
        val loaded = if (snapshot.conversation == null) hydrate() else refreshConversation()
        if (loaded is StapelResult.Err && snapshot.conversation == null) {
            _state.update { it.copy(error = loaded.error) }
            startFailed = true
            return loaded
        }
        subscribe()
        return StapelResult.Ok(Unit)
    }

    /** The last handle let go: the socket and every job stop. */
    fun release(): Unit = chat.threads.release(this)

    fun shutdown() {
        closed.value = true
        chat.outbox.listeners -= outboxListener
        chat.outbox.detach(outboxSender)
        scope.cancel()
        val sub = subscriptionRef.getAndUpdate { null } ?: return
        // Queued on the socket ahead of its close.
        if (announced) deps.scope.launch(start = CoroutineStart.UNDISPATCHED) { sendViewing(sub, false) }
        sub.close()
    }

    private fun subscribe() {
        if (closed.value || subscription != null) return
        val row = snapshot.conversation
        val path = row?.socketPath ?: ChatWire.Sockets.conversationPath(conversationId)
        val stream = row?.streamKey ?: ChatWire.Sockets.conversationStream(conversationId)
        val url = socketUrlOrNull(chat.config.socketBaseUrl(), path)
        if (url == null) {
            // `socket_path` is a path on the chat's own host; an address of any other form opens no socket.
            val refused = StreamStatus(stream, StreamState.Refused, RealtimeRefusal.ForeignOrigin, "socket_path is not a path")
            return _state.update { it.copy(stream = refused) }
        }
        // The account changed while the thread was starting: a subscription made now would be the next one's.
        val taken = account != chat.accountChanges.value
        if (taken || writer != null && !sameAccount(writer, viewer())) {
            _state.update { it.copy(stream = StreamStatus(stream, StreamState.Refused, RealtimeRefusal.Session)) }
            // Taken over, it is over for good: the conversation gets another thread.
            if (!taken) scope.launch { subscribeOnReturn() }
            return
        }
        val sub = deps.realtime.subscribe(
            stream = stream,
            url = url,
            lastSeq = { snapshot.cursor },
            onFrame = ::onFrame,
        )
        subscriptionRef.value = sub
        // Shut down while subscribing: let go of what was just taken.
        if (closed.value) {
            subscriptionRef.getAndUpdate { null }?.close()
            return
        }
        scope.launch { announceViewing(sub) }
        scope.launch {
            var wasUp = false
            sub.status.collect { status ->
                _state.update { it.copy(stream = status) }
                val up = status.isUp()
                if (up && !wasUp) flush()
                wasUp = up
                if (status.state == StreamState.Resync) {
                    if (hydrate() is StapelResult.Ok) sub.resubscribe()
                }
                if (status.state == StreamState.Refused && status.refusal == RealtimeRefusal.Revoked) {
                    end(ChatKickReason.of(status.reason))
                }
            }
        }
    }

    /** No subscription exists that could be woken: the thread itself waits for its account to be signed in again. */
    private suspend fun subscribeOnReturn() {
        val back = chat.config.viewerChanges.map { }.onStart { emit(Unit) }.firstOrNull { sameAccount(writer, viewer()) }
        if (back != null) subscribe()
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
                conversation = held.withConversation(row).conversation,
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
                mutate { it.withConversation(r.value) }
                localRead = maxOf(localRead, viewer()?.let(snapshot::readMarker) ?: 0L)
                StapelResult.Ok(Unit)
            }
            is StapelResult.Err -> r
        }

    /** Loads the next older page of history (anchored on `seq`). */
    suspend fun loadOlder(limit: Int = chat.config.pageSize): StapelResult<Unit, ChatApiError> {
        val anchor = snapshot.olderAnchor ?: return StapelResult.Ok(Unit)
        _state.update { it.copy(loadingOlder = true) }
        try {
            val result = api.listConversationsMessages(
                conversationId,
                anchor = anchor,
                direction = ListConversationsMessagesDirection.Next,
                limit = limit,
            )
            return when (result) {
                is StapelResult.Ok -> {
                    mutate {
                        it.upsertAll(result.value.items.map { m -> m.toChatMessage() })
                            .copy(olderAnchor = result.value.nextCursor?.text, hasOlder = result.value.hasNext)
                    }
                    StapelResult.Ok(Unit)
                }
                is StapelResult.Err -> {
                    _state.update { it.copy(error = result.error) }
                    result
                }
            }
        } finally {
            _state.update { it.copy(loadingOlder = false) }
        }
    }

    /** See [ChatThread.find]. */
    suspend fun find(messageId: String): Lookup {
        _state.first { it.shown || it.access is ThreadAccess.Ended }
        withTimeoutOrNull(ChatThread.REPLAY_WAIT) { _state.first { it.holds(messageId) || it.settled } }
        val seq = seqOf(messageId) ?: return held(messageId, otherwise = Lookup.Unreachable)
        if (seq == NO_SUCH_MESSAGE) return held(messageId, otherwise = Lookup.Missing)
        if (seq > (snapshot.newestSeq ?: 0L)) {
            val newest = hydrate()
            if (newest is StapelResult.Err) return lost(newest.error)
        }
        var pages = 0
        while (!_state.value.holds(messageId)) {
            val oldest = snapshot.messages.firstOrNull()?.seq ?: return Lookup.Missing
            val distance = oldest - seq
            if (distance <= 0 || distance > ChatThread.FIND_REACH || !snapshot.hasOlder || pages++ == FIND_PAGES) return Lookup.Missing
            val limit = maxOf(chat.config.pageSize, minOf(distance + FIND_CONTEXT, MAX_PAGE).toInt())
            val older = loadOlder(limit)
            if (older is StapelResult.Err) return lost(older.error)
        }
        return Lookup.Found
    }

    private fun held(messageId: String, otherwise: Lookup): Lookup = if (_state.value.holds(messageId)) Lookup.Found else otherwise

    private fun lost(error: ChatApiError): Lookup = if (isTransient(error)) Lookup.Unreachable else Lookup.Missing

    /**
     * The position of [messageId] by the server, or [NO_SUCH_MESSAGE]; null when it was found held meanwhile or
     * the server could not be asked. While it cannot be reached it is asked again, up to [FIND_TRIES] times.
     */
    private suspend fun seqOf(messageId: String): Long? {
        repeat(FIND_TRIES) {
            if (_state.value.holds(messageId) || _state.value.access is ThreadAccess.Ended) return null
            when (val r = api.getConversationsMessages(conversationId, messageId)) {
                is StapelResult.Ok -> return r.value.seq.toLong()
                is StapelResult.Err -> if (!isTransient(r.error)) return NO_SUCH_MESSAGE
            }
            withTimeoutOrNull(FIND_RETRY) { _state.first { it.holds(messageId) } }
        }
        return null
    }

    /**
     * Sends a message: it shows at once as a pending bubble with a fresh `client_msg_id`, goes into the
     * outbox, and is posted over REST (idempotent by that id). Offline it waits and is sent after the next
     * `welcome`. Returns the `client_msg_id`.
     */
    suspend fun send(body: String, replyTo: String? = null, attachments: List<JsonElement> = emptyList()): String {
        val id = store(null, body, replyTo, attachments)
        flush()
        return id
    }

    /** Keeps a message under [clientMsgId] when the outbox holds that one, else as a new one; returns its id. */
    suspend fun store(clientMsgId: String?, body: String, replyTo: String?, attachments: List<JsonElement>): String {
        val before = clientMsgId?.let { id -> chat.outbox.entries().firstOrNull { it.clientMsgId == id } }
        if (before == null) {
            val id = deps.ids.uuid()
            chat.outbox.add(OutboxEntry(id, conversationId, body, replyTo, attachments, deps.clock.now(), accountId = writtenBy(), workspaceId = writtenIn()))
            return id
        }
        // The rest of the entry (its writer, its workspace, when it was written) stays.
        chat.outbox.rewrite(OutboxEntry(before.clientMsgId, conversationId, body, replyTo, attachments, before.createdAt, accountId = before.accountId, workspaceId = before.workspaceId))
        return before.clientMsgId
    }

    suspend fun resend(clientMsgId: String, body: String, replyTo: String?, attachments: List<JsonElement>) {
        store(clientMsgId, body, replyTo, attachments)
        flush()
    }

    /**
     * Keeps a message whose pictures ([names]) are still uploading, under [clientMsgId]: what is left of it when the app is
     * closed before they are stored. [resend] sends it; an entry with that id is written over.
     */
    suspend fun keepUploading(clientMsgId: String, body: String, replyTo: String?, names: List<JsonElement>) {
        val before = chat.outbox.entries().firstOrNull { it.clientMsgId == clientMsgId }
        chat.outbox.rewrite(
            OutboxEntry(
                clientMsgId, conversationId, body, replyTo, names, before?.createdAt ?: deps.clock.now(),
                failure = OutboxEntry.UPLOAD_INTERRUPTED, accountId = writtenBy(), workspaceId = writtenIn(),
            ),
        )
    }

    /**
     * Sends a voice message: the pending bubble shows at once (it plays [audio]'s file and draws the
     * recorder's waveform), the outbox uploads the recording ([stapel.wire.MediaPurpose.Audio]) and then
     * posts the message carrying the stored reference as an `audio` attachment. The outbox owns the file
     * from here: it is deleted once the message is committed or discarded. Returns the `client_msg_id`.
     */
    suspend fun sendVoice(audio: RecordedAudio, replyTo: String? = null): String {
        val id = deps.ids.uuid()
        storeVoice(id, audio, replyTo)
        flush()
        return id
    }

    suspend fun storeVoice(clientMsgId: String, audio: RecordedAudio, replyTo: String?) {
        val voice = chat.outbox.voiceOf(audio)
        val place = chat.voiceFiles?.placeOf(audio.handle)
        place?.sending(audio)
        val entry = OutboxEntry(clientMsgId, conversationId, "", replyTo, emptyList(), deps.clock.now(), voice = voice, accountId = writtenBy(), workspaceId = writtenIn())
        when {
            chat.outbox.add(entry) -> place?.stored()
            // No message names it: nobody would ever delete it.
            place != null -> place.drop()
            else -> audio.delete()
        }
    }

    /**
     * Whose thread this is, and so whose every message written here: the account it was opened for. One opened
     * before the session named the account takes the first that is named.
     */
    private suspend fun writtenBy(): String? = writer ?: chat.outbox.owner().also { writer = it }

    /**
     * What the person does here is done as the account this thread is of. A screen still up after another account
     * took over marks, edits and deletes nothing as that one.
     */
    private suspend fun <T> asWriter(act: suspend () -> T): T =
        withContext(writer?.let(::CallAccount) ?: EmptyCoroutineContext) { act() }

    /** A thread opened before the workspace was known takes the one active when it is written in. */
    private fun writtenIn(): String? = workspace ?: chat.config.workspace()

    /** Sends a refused entry again (after the person changed nothing, or something else changed). */
    suspend fun retry(clientMsgId: String) {
        chat.outbox.clearFailure(clientMsgId)
        flush(Attempt.Forced)
    }

    /** Drops a pending or refused entry. */
    suspend fun discard(clientMsgId: String): Unit = chat.outbox.remove(clientMsgId)

    /** Sends whatever this conversation has waiting in the outbox. */
    suspend fun flush() = flush(Attempt.Now)

    private suspend fun flush(attempt: Attempt) {
        if (ended != null) return
        chat.outbox.flush(conversationId, attempt, onRefused = ::onSendRefused) { committed ->
            // A message whose screen was left may be sent by that screen's thread: the one shown now gets it at once.
            val shown = chat.threads.held(conversationId, account)?.takeIf { it.snapshot.conversation != null } ?: this
            shown.mutate { it.upsert(committed) }
        }
    }

    /** Edits the person's own message; the committed row (with a fresh `rev_seq`) is applied. */
    suspend fun edit(messageId: String, body: String): StapelResult<Unit, ChatApiError> =
        when (val r = asWriter { api.patchConversationsMessages(conversationId, messageId, PatchedEditMessageRequest(Maybe.Present(body))) }) {
            is StapelResult.Ok -> {
                mutate { it.upsert(r.value.toChatMessage()) }
                StapelResult.Ok(Unit)
            }
            is StapelResult.Err -> r
        }

    /** Deletes the person's own message; the answer is its tombstone, which purges it here. */
    suspend fun delete(messageId: String): StapelResult<Unit, ChatApiError> =
        when (val r = asWriter { api.deleteConversationsMessages(conversationId, messageId) }) {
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
    suspend fun markRead(uptoSeq: Long) {
        if (uptoSeq <= localRead) return
        localRead = uptoSeq
        chat.inbox.noteRead(conversationId, uptoSeq)
        viewer()?.let { me -> mutate { it.withRead(me, uptoSeq) } }
        val sent = subscription?.send(ChatWire.ClientFrames.READ, ChatSocket.encode(ClientReadPayload.serializer(), ClientReadPayload(uptoSeq))) == true
        if (!sent) asWriter { api.conversationsRead(conversationId, MarkReadRequest(uptoSeq.toInt())) }
    }

    /** Moves the viewer's delivery marker ("this device holds it", distinct from read). */
    suspend fun markDelivered(uptoSeq: Long) {
        if (uptoSeq <= localDelivered) return
        localDelivered = uptoSeq
        val sent = subscription?.send(ChatWire.ClientFrames.DELIVERED, ChatSocket.encode(ClientDeliveredPayload.serializer(), ClientDeliveredPayload(uptoSeq))) == true
        if (!sent) asWriter { api.conversationsRead(conversationId, MarkReadRequest(localRead.toInt(), deliveredUptoSeq = uptoSeq.toInt())) }
    }

    /**
     * Announces the viewer's activity ([state] from the backend's registry: `typing`, `recording_audio`,
     * …). The same state is re-sent no faster than its `ttl_s`; there is no "stopped" call, it lapses.
     */
    suspend fun setActivity(state: String = "typing") {
        val now = deps.clock.now()
        lastActivity?.let { (held, at) -> if (held == state && now - at < activityTtl) return }
        lastActivity = state to now
        val sent = subscription?.send(ChatWire.ClientFrames.ACTIVITY, ChatSocket.encode(ClientActivityPayload.serializer(), ClientActivityPayload(state))) == true
        if (!sent) {
            val r = asWriter { api.conversationsActivity(conversationId, ActivityRequest(state)) }
            if (r is StapelResult.Ok && r.value.ttlS > 0) activityTtl = r.value.ttlS.seconds
        }
    }

    /** One handle's thread came on screen, or went. */
    fun viewing(active: Boolean) {
        viewers.update { if (active) it + 1 else it - 1 }
        chat.shownThreads.update { if (active) it + 1 else it - 1 }
    }

    /**
     * Announces the thread as viewed on [sub] while a handle shows it, the app is in the foreground, [sub]
     * is up and the conversation is direct (only a direct message's notification is held back by it).
     */
    private suspend fun announceViewing(sub: RealtimeSubscription) {
        val phase = deps.lifecycle?.phase ?: flowOf(AppPhase.Foreground)
        combine(viewers, phase, _state) { count, app, held ->
            count > 0 && app == AppPhase.Foreground && held.conversation?.kind == ConversationResponseKind.Direct && held.stream.isUp()
        }.distinctUntilChanged().collectLatest { shown ->
            if (!shown) {
                if (announced) sendViewing(sub, false)
                return@collectLatest
            }
            chat.knownCapabilities.map { (it?.viewingLeaseS ?: 0) > 0 }.distinctUntilChanged().collectLatest { wanted ->
                // A server that wants no announcement gets no frame at all, not even the one taking it back.
                if (!wanted) announced = false
                while (wanted) {
                    sendViewing(sub, true)
                    delay(ChatThread.VIEWING_PERIOD)
                }
            }
        }
    }

    private suspend fun sendViewing(sub: RealtimeSubscription, active: Boolean) {
        announced = active
        sub.send(ChatWire.ClientFrames.VIEWING, ChatSocket.encode(ClientViewingPayload.serializer(), ClientViewingPayload(active)))
    }

    // ---- the socket ------------------------------------------------------------------------------------

    private suspend fun onFrame(frame: RealtimeFrame) {
        if (ended != null) return
        when (frame.type) {
            ChatWire.ServerFrames.REPLAY, ChatWire.ServerFrames.LIVE -> {
                val message = ChatSocket.message(frame.payload) ?: return
                // A message from someone ends what they were doing (typing it): their indicator goes at once.
                message.senderId?.let { sender -> if (activities.containsKey(sender)) activities = activities - sender }
                mutate { it.upsert(message, frame.envelopeSeq) }
                val echo = message.clientMsgId
                if (echo != null && chat.outbox.entries().any { it.clientMsgId == echo }) chat.outbox.remove(echo)
            }
            ChatWire.ServerFrames.ERROR -> ChatSocket.sendRefusal(frame.payload)?.let { refusal ->
                val id = refusal.clientMsgId ?: return
                if (refusal.code in RETRYABLE_SEND_ERRORS) return chat.outbox.park(id)
                if (chat.outbox.entries().any { it.clientMsgId == id }) {
                    chat.outbox.markFailed(id, refusal.code)
                    onSendRefused(refusal.code)
                }
            }
            ChatWire.ServerFrames.CHAT_ROOM_UPDATED -> ChatSocket.decode(frame.payload, ChatRoomUpdatedPayload.serializer())?.let { room ->
                mutate { it.withRoom(room) }
                // can_post is per reader and the signal does not carry it: a state change is re-read.
                if ("state" in room.changed) refreshConversation()
            }
            ChatWire.ServerFrames.CHAT_READ -> ChatSocket.decode(frame.payload, ChatReadPayload.serializer())?.let { s ->
                mutate { it.withRead(s.userId, s.lastReadSeq) }
            }
            ChatWire.ServerFrames.CHAT_DELIVERED -> ChatSocket.decode(frame.payload, ChatDeliveredPayload.serializer())?.let { s ->
                mutate { it.withDelivered(s.userId, s.lastDeliveredSeq) }
            }
            ChatWire.ServerFrames.CHAT_PRESENCE_CHANGED -> ChatSocket.decode(frame.payload, ChatPresenceChangedPayload.serializer())?.let { s ->
                mutate { it.withPresence(s.userId, s.online, s.lastSeenAt, s.onlineUntil) }
            }
            ChatWire.ServerFrames.CHAT_ACTIVITY -> ChatSocket.decode(frame.payload, ChatActivityPayload.serializer())?.let(::onActivity)
        }
    }

    /** A send refused because of the room (closed, or not the viewer's to post in): re-read the row. */
    private suspend fun onSendRefused(code: String) {
        when (SendRefusal.of(code)) {
            is SendRefusal.RoomClosed, is SendRefusal.WriteForbidden -> refreshConversation()
            is SendRefusal.Refused, is SendRefusal.Other -> Unit
        }
    }

    /**
     * The server ended this viewer's subscription: the thread is terminal. The subscription is let go (no
     * reconnect, and the stream is free for a later handle); for `access_revoked` nothing of the
     * conversation is kept on this device: the cached thread, its inbox row and its waiting sends.
     */
    private suspend fun end(reason: ChatKickReason) {
        if (ended != null) return
        val terminal = ThreadAccess.Ended(reason)
        ended = terminal
        subscriptionRef.getAndUpdate { null }?.close()
        activities = emptyMap()
        if (reason == ChatKickReason.AccessRevoked) {
            // First, on the app's scope: it is under way also when this thread is closed during what follows.
            (writer ?: viewer())?.let { chat.voiceFiles?.revoke(it, conversationId) }
            mutex.withLock { snapshot = ThreadSnapshot(conversationId) }
            preview = null
            deps.cache.remove(KeyPattern.exact(spec.key))
            chat.inbox.drop(conversationId)
            chat.outbox.dropConversation(conversationId)
            chat.drafts.drop(conversationId)
        }
        publish()
    }

    private fun onActivity(signal: ChatActivityPayload) {
        if (signal.userId == viewer()) return
        if (signal.state == "idle" || signal.ttlS <= 0) {
            activities = activities - signal.userId
        } else {
            val ttl = signal.ttlS.seconds
            val activity = Activity(signal.userId, signal.state, deps.clock.now() + ttl)
            activities = activities + (signal.userId to activity)
            scope.launch {
                delay(ttl)
                // This signal has lapsed: drop it unless a newer one replaced it (whatever the clock reads now).
                if (activities[signal.userId] === activity) activities = activities - signal.userId
                publish()
            }
        }
        publish()
    }

    private suspend fun mutate(transform: (ThreadSnapshot) -> ThreadSnapshot) {
        if (ended != null) return
        val next = mutex.withLock {
            snapshot = transform(snapshot)
            snapshot
        }
        store()?.write(next)
        publish()
    }

    /**
     * This thread's cache entry; null while no partition is open, and while the one open is another
     * workspace's or account's: what this thread still learns is then kept in memory only.
     */
    private suspend fun store(): BoundEntry<ThreadSnapshot>? {
        stored?.takeIf { it.isOpen }?.let { return it }
        val entry = deps.cache.bind(spec).takeIf { it.isOpen } ?: return null
        val here = viewer() to chat.config.workspace()
        if (home == null) home = here
        return entry.takeIf { home == here }?.also { stored = it }
    }

    private fun publish(shown: Boolean? = null, error: ChatApiError? = _state.value.error) {
        val now = deps.clock.now()
        activities = activities.filterValues { it.until > now }
        val held = snapshot
        _state.update {
            it.copy(
                messages = held.messages,
                conversation = held.conversation ?: preview,
                hasOlder = held.hasOlder,
                activity = activities.values.sortedBy { a -> a.userId },
                shown = shown ?: it.shown || held.conversation != null,
                error = error,
                access = ended ?: ThreadAccess.of(held.conversation),
                purged = held.purged,
            )
        }
    }

    private companion object {
        val DEFAULT_ACTIVITY_TTL: Duration = 5.seconds

        /** The most messages one history page holds (the contract's `limit`). */
        const val MAX_PAGE = 200L

        /** Messages loaded above the one looked for, so that it does not end up at the very top. */
        const val FIND_CONTEXT = 10L

        /** Older pages one search loads at most: [ChatThread.FIND_REACH] in full pages. */
        const val FIND_PAGES = 5

        /** How often, and how many times, an unreachable server is asked for a message's position. */
        val FIND_RETRY: Duration = 20.seconds
        const val FIND_TRIES = 6

        /**
         * Socket refusals of a send that a retry can cure (the backend: "a client may retry this one"):
         * the entry waits to be sent again instead of being marked failed, like a 5xx over REST.
         */
        val RETRYABLE_SEND_ERRORS: Set<String> = setOf(ChatWire.Errors.UNAVAILABLE)
    }
}

private fun ThreadState.holds(messageId: String): Boolean = messages.any { it.id == messageId }

/** The first replay is over, or none will come. */
private val ThreadState.settled: Boolean
    get() = stream?.state == StreamState.Live || stream?.state == StreamState.Refused || access is ThreadAccess.Ended

/** The stream's server is listening (it answered the hello). */
private fun StreamStatus?.isUp(): Boolean = this != null && (state == StreamState.Replaying || state == StreamState.Live)
