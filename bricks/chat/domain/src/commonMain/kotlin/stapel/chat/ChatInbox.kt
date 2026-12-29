package stapel.chat

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import stapel.chat.api.model.LastMessageResponseKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import stapel.cache.QuerySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.ConversationResponseKind
import stapel.chat.api.model.ConversationResponseState
import stapel.chat.api.model.LastMessageResponse
import stapel.chat.api.model.LastMessageResponsePreviewReason
import stapel.chat.api.model.ListConversationsMembership
import stapel.chat.api.wire.ChatInboxRoomUpdatedPayload
import stapel.chat.api.wire.ChatInboxPayload
import stapel.chat.api.wire.ChatWire
import stapel.chat.internal.ChatSpecs
import stapel.chat.internal.ChatSocket
import stapel.chat.model.ChatMessage
import stapel.realtime.RealtimeFrame
import stapel.realtime.RealtimeSubscription
import stapel.realtime.StreamStatus
import stapel.realtime.socketUrl
import stapel.wire.KeyPattern
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.fold
import stapel.result.map
import stapel.result.state.Resource

/**
 * The conversation list: the newest page from REST through the cache, kept current by the viewer's
 * ephemeral inbox stream (`chat:user:<id>`).
 *
 * Rules: a `chat.inbox` signal for a row on the page moves it to the top with the new last line and, for
 * someone else's new message, one more unread; anything the signal cannot say exactly (an edit, a
 * tombstone, a row not on the page, a cleared history) refetches instead of guessing; every (re)`welcome`
 * of the inbox stream refetches, because a signal missed while away is owed by nobody.
 *
 * A hidden message, an unhide (a revision of an older message: `rev_seq` above its `seq`) and a moved
 * message's tombstone refetch too: the server's line for them (`preview_reason: hidden`, the restored
 * text) is not derivable from the frame. `chat.inbox.room_updated` redraws the row's card; a room that
 * became hidden leaves the (default) list. A conversation whose access was revoked is dropped from the
 * page by its thread ([drop]); the inbox socket carries no signal for it.
 *
 * Read on this device: a thread that marks read up to a `seq` (an open thread showing its newest
 * message) clears its row's count when that covers the row's last message, and a signal for a message
 * at or below the marker never adds one, whichever arrives first.
 */
public class ChatInbox internal constructor(private val chat: StapelChat) {
    private val deps = chat.deps
    private var subscription: RealtimeSubscription? = null

    /** Everything [start] launched: the status collector of the current subscription, cancelled by [stop]. */
    private var collector: Job? = null
    private val readMarks = HashMap<String, Long>()
    private val _stream = MutableStateFlow<StreamStatus?>(null)

    /** The inbox socket's status, or null before [start]. */
    public val stream: StateFlow<StreamStatus?> = _stream.asStateFlow()

    private val _running = MutableStateFlow(false)

    /**
     * Whether the inbox is started: true from a [start] that subscribed (a signed-in viewer) until [stop].
     * Whoever shows rows of this session follows it: on false they drop what they hold (the conversation
     * list presenter returns to its empty state), so nothing of a session that ended (a sign-out, a
     * membership revoked under a live session) stays in memory behind the screen.
     */
    public val running: StateFlow<Boolean> = _running.asStateFlow()

    private val pagingState = HashMap<String, MutableStateFlow<InboxPaging>>()
    private val anchors = HashMap<String, String>()
    private val observed = HashMap<String, ConversationFilter>()
    private val observedIn = HashMap<String, String?>()
    private val pagingLock = Mutex()

    /** The pending re-reads of rows whose last line only the server can word, by conversation. */
    private val captions = HashMap<String, Job>()

    /**
     * The conversations, newest activity first: the first page, plus every page [loadMore] added.
     * Collecting it fetches per the cache policy. A refetch (a reconnect, [refresh]) returns to the first page.
     */
    public val conversations: Flow<Resource<List<ConversationResponse>>> = conversations(ConversationFilter.None)

    /** The cache entry and the paging slot of [filter]'s list in the workspace selected right now. */
    private fun spec(filter: ConversationFilter) = ChatSpecs.conversations(filter, chat.config.workspace())

    private fun slot(filter: ConversationFilter, workspace: String? = chat.config.workspace()): String =
        filter.storageSegment + (workspace?.let { "@$it" } ?: "")

    /**
     * The conversations narrowed by [filter] (the server's own filters), kept apart from the unfiltered
     * list: its own cache entry and its own paging ([paging], [loadMore]). Live signals redraw the
     * unfiltered list in place; a filtered one refetches instead, because whether a row still belongs
     * is the server's to say.
     *
     * The list belongs to the workspace selected ([ChatConfig.workspace]) when collection starts: its cache
     * entry and paging are that workspace's, so rows of another workspace are never shown. A switch is
     * followed by collecting again (a new presenter, a restarted collector); a collector that keeps running
     * keeps the workspace it started in.
     */
    public fun conversations(filter: ConversationFilter): Flow<Resource<List<ConversationResponse>>> = flow {
        val workspace = chat.config.workspace()
        val key = slot(filter, workspace)
        observed[key] = filter
        observedIn[key] = workspace
        emitAll(
            deps.cache.observe(ChatSpecs.conversations(filter, workspace)) {
                deps.api.listPage(filter, chat.config.pageSize, null).map { page ->
                    setPaging(key, page.next)
                    page.items
                }
            },
        )
    }

    /** Whether more rows can be loaded for [filter] and whether a [loadMore] is running. */
    public fun paging(filter: ConversationFilter = ConversationFilter.None): StateFlow<InboxPaging> = pagingFlow(slot(filter)).asStateFlow()

    /**
     * Appends the next page of [filter]'s list (rows already held are not repeated). Does nothing while
     * a load runs or when there is no more; a failure leaves the held rows and the anchor as they are.
     */
    public suspend fun loadMore(filter: ConversationFilter = ConversationFilter.None): StapelResult<Unit, StapelError> {
        val workspace = chat.config.workspace()
        val key = slot(filter, workspace)
        val anchor = pagingLock.withLock {
            val state = pagingFlow(key)
            val next = anchors[key]
            if (state.value.loading || !state.value.hasMore || next == null) return StapelResult.Ok(Unit)
            state.update { it.copy(loading = true) }
            next
        }
        val held = deps.cache.bind(ChatSpecs.conversations(filter, workspace))
        val result = deps.api.listPage(filter, chat.config.pageSize, anchor)
        return result.fold(
            onOk = { page ->
                held.update { rows ->
                    val known = rows.mapTo(HashSet()) { it.id }
                    rows + page.items.filter { it.id !in known }
                }
                setPaging(key, page.next)
                StapelResult.Ok(Unit)
            },
            onErr = { error ->
                pagingFlow(key).update { it.copy(loading = false) }
                StapelResult.Err(error)
            },
        )
    }

    private fun pagingFlow(key: String): MutableStateFlow<InboxPaging> = pagingState.getOrPut(key) { MutableStateFlow(InboxPaging()) }

    private fun setPaging(key: String, next: String?) {
        if (next == null) anchors.remove(key) else anchors[key] = next
        pagingFlow(key).value = InboxPaging(hasMore = next != null, loading = false)
    }

    /** Opens the inbox stream for the signed-in viewer. Idempotent; does nothing while signed out. */
    public fun start() {
        if (subscription != null) return
        val viewer = chat.config.viewer() ?: return
        val sub = deps.realtime.subscribe(
            stream = ChatWire.Sockets.inboxStream(viewer),
            url = socketUrl(chat.config.socketBaseUrl(), chat.config.inboxPath),
            onFrame = ::onFrame,
        )
        subscription = sub
        collector = deps.scope.launch { sub.status.collect { if (subscription === sub) _stream.value = it } }
        _running.value = true
    }

    /**
     * Closes the inbox stream (sign-out, a membership that ended) and forgets what this session knew: read
     * markers, paging anchors, observed filters; [running] turns false, so presenters drop the rows they hold.
     */
    public fun stop() {
        _running.value = false
        collector?.cancel()
        collector = null
        subscription?.close()
        subscription = null
        _stream.value = null
        readMarks.clear()
        anchors.clear()
        observed.clear()
        observedIn.clear()
        pagingState.values.forEach { it.value = InboxPaging() }
        captions.values.forEach { it.cancel() }
        captions.clear()
    }

    /**
     * A system line's frame carries its marker; the words a row draws for it are the server's alone. The row is
     * read again, once for a burst ([CAPTION_DEBOUNCE]), and only its last line is taken.
     */
    private fun readCaption(conversationId: String) {
        val list = spec(ConversationFilter.None)
        captions.remove(conversationId)?.cancel()
        captions[conversationId] = deps.scope.launch {
            delay(CAPTION_DEBOUNCE)
            val read = (deps.api.getConversations(conversationId) as? StapelResult.Ok)?.value ?: return@launch
            val line = read.lastMessage ?: return@launch
            deps.cache.update(list) { rows ->
                rows.map { row ->
                    if (row.id == conversationId && line.seq >= (row.lastMessage?.seq ?: 0)) row.copy(lastMessage = line) else row
                }
            }
        }
    }

    /**
     * The viewer read [conversationId] up to [uptoSeq] here: its row stops counting what that covers, in the
     * unfiltered list and in every filtered list held (a row a list holds only for being unread leaves it).
     */
    internal suspend fun noteRead(conversationId: String, uptoSeq: Long) {
        readMarks[conversationId] = maxOf(readMarks[conversationId] ?: 0L, uptoSeq)
        forEachHeldList { filter, spec ->
            deps.cache.update(spec) { rows ->
                rows.mapNotNull { row ->
                    val last = row.lastMessage?.seq?.toLong() ?: row.lastSeq.toLong()
                    if (row.id == conversationId && row.unreadCount > 0 && uptoSeq >= last) {
                        if (filter.unread == true) null else row.copy(unreadCount = 0)
                    } else {
                        row
                    }
                }
            }
        }
    }

    /** Takes [conversationId] off the held lists (the viewer can no longer read it). */
    internal suspend fun drop(conversationId: String) {
        readMarks.remove(conversationId)
        forEachHeldList { _, spec -> deps.cache.update(spec) { rows -> rows.filterNot { it.id == conversationId } } }
    }

    /** The unfiltered list and every filtered list this session observed, each in the workspace it was observed in. */
    private suspend inline fun forEachHeldList(action: suspend (ConversationFilter, QuerySpec<List<ConversationResponse>>) -> Unit) {
        action(ConversationFilter.None, spec(ConversationFilter.None))
        observed.entries.toList().forEach { (key, filter) ->
            if (!filter.isEmpty) action(filter, ChatSpecs.conversations(filter, observedIn[key]))
        }
    }

    /**
     * Refetches the head of the list and merges it with the pages already held: the head's rows first, in the
     * server's order and as the server drew them; the held rows past the head stay in their order, so the tail
     * a user scrolled to survives; a held row the head proves gone drops out (the head is the whole list, or
     * the row ranks above the head's last row, by pin then recency, and is missing from it). The paging anchor
     * is kept, so [loadMore] continues after the held tail. Use it on a tab return or a foreground; [refresh]
     * starts over from the first page. A failure changes nothing and is returned.
     */
    public suspend fun refreshQuietly(filter: ConversationFilter = ConversationFilter.None): StapelResult<Unit, StapelError> {
        val workspace = chat.config.workspace()
        val key = slot(filter, workspace)
        val held = deps.cache.bind(ChatSpecs.conversations(filter, workspace))
        return deps.api.listPage(filter, chat.config.pageSize, null).fold(
            onOk = { head ->
                held.update { rows -> mergeHead(rows, head.items, head.next == null) }
                if (head.next == null) setPaging(key, null)
                StapelResult.Ok(Unit)
            },
            onErr = { StapelResult.Err(it) },
        )
    }

    /** The row of [conversationId] on a list this device holds, or null. */
    internal suspend fun heldRow(conversationId: String): ConversationResponse? {
        forEachHeldList { _, spec -> deps.cache.peek(spec)?.data?.firstOrNull { it.id == conversationId }?.let { return it } }
        return null
    }

    /** The viewer's direct conversation with [userId] on the held list (not one about a subject), or null. */
    internal suspend fun heldDirect(userId: String): ConversationResponse? {
        val viewer = chat.config.viewer() ?: return null
        if (userId == viewer) return null
        return deps.cache.peek(spec(ConversationFilter.None))?.data?.firstOrNull { row ->
            row.kind == ConversationResponseKind.Direct && row.subject == null && row.leftAt == null &&
                row.participants.orEmpty().mapTo(HashSet()) { it.userId } == setOf(viewer, userId)
        }
    }

    /** Refetches the list. */
    public suspend fun refresh() {
        deps.cache.invalidate(ChatSpecs.conversationsPattern)
    }

    /** A filtered list is the server's to compute: a signal refetches the ones being observed. */
    private suspend fun refreshFiltered() {
        observed.entries.toList().forEach { (key, filter) ->
            if (!filter.isEmpty) deps.cache.invalidate(KeyPattern.exact(ChatSpecs.conversations(filter, observedIn[key]).key))
        }
    }

    private suspend fun onFrame(frame: RealtimeFrame) {
        when (frame.type) {
            ChatWire.ServerFrames.WELCOME, ChatWire.ServerFrames.CHAT_CONVERSATION_CLEARED -> refresh()
            ChatWire.ServerFrames.CHAT_INBOX -> {
                val signal = ChatSocket.decode(frame.payload, ChatInboxPayload.serializer()) ?: return refresh()
                val message = ChatSocket.message(signal.message) ?: return refresh()
                if (message.edited || message.deleted || message.hidden || message.movedTo != null || message.revSeq > message.seq) {
                    return refresh()
                }
                var found = false
                val readUpTo = readMarks[signal.conversationId] ?: 0L
                deps.cache.update(spec(ConversationFilter.None)) { rows ->
                    val row = rows.firstOrNull { it.id == signal.conversationId } ?: return@update rows
                    found = true
                    listOf(applyInbox(row, message, chat.config.viewer(), readUpTo)) + rows.filterNot { it.id == row.id }
                }
                if (!found) refresh() else if (message.kind == "system") readCaption(signal.conversationId)
                refreshFiltered()
            }
            ChatWire.ServerFrames.CHAT_INBOX_ROOM_UPDATED -> {
                val room = ChatSocket.decode(frame.payload, ChatInboxRoomUpdatedPayload.serializer()) ?: return refresh()
                var found = false
                deps.cache.update(spec(ConversationFilter.None)) { rows ->
                    if (rows.none { it.id == room.conversationId }) return@update rows
                    found = true
                    if (room.hidden) rows.filterNot { it.id == room.conversationId } else rows.map { if (it.id == room.conversationId) applyRoom(it, room) else it }
                }
                if (!found && !room.hidden) refresh()
                refreshFiltered()
            }
        }
    }
}

/**
 * [held] rows merged with a freshly fetched [head] (the first page): the head's rows lead; a held row missing
 * from it stays after them in its order unless the head proves it gone ([headIsAll], or it ranks above the
 * head's last row by pin and recency).
 */
internal fun mergeHead(held: List<ConversationResponse>, head: List<ConversationResponse>, headIsAll: Boolean): List<ConversationResponse> {
    val inHead = head.mapTo(HashSet()) { it.id }
    val last = head.lastOrNull()
    val tail = held.filter { row ->
        when {
            row.id in inHead -> false
            headIsAll || last == null -> false
            else -> !((row.pinned == true) == (last.pinned == true) && row.updatedAt > last.updatedAt)
        }
    }
    return head + tail
}

/** A row after one new message, as the backend would draw it (`last_message`, `unread_count`). */
internal fun applyInbox(row: ConversationResponse, message: ChatMessage, viewer: String?, readUpTo: Long = 0L): ConversationResponse {
    if (row.lastMessage != null && row.lastMessage.seq.toLong() >= message.seq) return row
    val authoredByOther = message.kind != "system" && message.senderId != null && message.senderId != viewer && message.seq > readUpTo
    val types = message.attachments.map { it.type }.distinct()
    val preview = message.body.takeIf { message.kind == "text" && it.isNotBlank() }?.lineSequence()?.first()?.take(PREVIEW_MAX)
    return row.copy(
        lastSeq = maxOf(row.lastSeq, message.revSeq.toInt()),
        unreadCount = row.unreadCount + if (authoredByOther) 1 else 0,
        updatedAt = message.createdAt,
        lastMessage = LastMessageResponse(
            seq = message.seq.toInt(),
            kind = LastMessageResponseKind.of(message.kind),
            createdAt = message.createdAt,
            senderId = message.senderId,
            bodyPreview = preview,
            previewReason = if (preview == null && message.attachments.isNotEmpty()) LastMessageResponsePreviewReason.Attachment else null,
            attachmentTypes = types,
            attachmentCount = message.attachments.size,
        ),
    )
}

/** A row after a room card change (`chat.inbox.room_updated`). */
internal fun applyRoom(row: ConversationResponse, room: ChatInboxRoomUpdatedPayload): ConversationResponse = row.copy(
    title = room.title,
    description = room.description,
    state = ConversationResponseState.of(room.state),
    hidden = room.hidden,
    pinned = room.pinned,
)

private const val PREVIEW_MAX = 140
private val CAPTION_DEBOUNCE = 300.milliseconds
