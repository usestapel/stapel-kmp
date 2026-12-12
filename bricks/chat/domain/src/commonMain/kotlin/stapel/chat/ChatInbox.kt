package stapel.chat

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import stapel.chat.api.model.ConversationResponse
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

    /** The status collector of the current subscription, cancelled by [stop]. */
    private var collector: Job? = null
    private val readMarks = HashMap<String, Long>()
    private val _stream = MutableStateFlow<StreamStatus?>(null)

    /** The inbox socket's status, or null before [start]. */
    public val stream: StateFlow<StreamStatus?> = _stream.asStateFlow()

    private val pagingState = HashMap<String, MutableStateFlow<InboxPaging>>()
    private val anchors = HashMap<String, String>()
    private val observed = HashMap<String, ConversationFilter>()
    private val pagingLock = Mutex()

    /**
     * The conversations, newest activity first: the first page, plus every page [loadMore] added.
     * Collecting it fetches per the cache policy. A refetch (a reconnect, [refresh]) returns to the first page.
     */
    public val conversations: Flow<Resource<List<ConversationResponse>>> = conversations(ConversationFilter.None)

    /**
     * The conversations narrowed by [filter] (the server's own filters), kept apart from the unfiltered
     * list: its own cache entry and its own paging ([paging], [loadMore]). Live signals redraw the
     * unfiltered list in place; a filtered one refetches instead, because whether a row still belongs
     * is the server's to say.
     */
    public fun conversations(filter: ConversationFilter): Flow<Resource<List<ConversationResponse>>> {
        observed[filter.storageSegment] = filter
        return deps.cache.observe(ChatSpecs.conversations(filter)) {
            val key = filter.storageSegment
            deps.api.listPage(filter, chat.config.pageSize, null).map { page ->
                setPaging(key, page.next)
                page.items
            }
        }
    }

    /** Whether more rows can be loaded for [filter] and whether a [loadMore] is running. */
    public fun paging(filter: ConversationFilter = ConversationFilter.None): StateFlow<InboxPaging> = pagingFlow(filter.storageSegment).asStateFlow()

    /**
     * Appends the next page of [filter]'s list (rows already held are not repeated). Does nothing while
     * a load runs or when there is no more; a failure leaves the held rows and the anchor as they are.
     */
    public suspend fun loadMore(filter: ConversationFilter = ConversationFilter.None): StapelResult<Unit, StapelError> {
        val key = filter.storageSegment
        val anchor = pagingLock.withLock {
            val state = pagingFlow(key)
            val next = anchors[key]
            if (state.value.loading || !state.value.hasMore || next == null) return StapelResult.Ok(Unit)
            state.update { it.copy(loading = true) }
            next
        }
        val result = deps.api.listPage(filter, chat.config.pageSize, anchor)
        return result.fold(
            onOk = { page ->
                deps.cache.update(ChatSpecs.conversations(filter)) { rows ->
                    val held = rows.mapTo(HashSet()) { it.id }
                    rows + page.items.filter { it.id !in held }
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
    }

    /** Closes the inbox stream (sign-out) and forgets what this session knew: read markers, paging anchors, observed filters. */
    public fun stop() {
        collector?.cancel()
        collector = null
        subscription?.close()
        subscription = null
        _stream.value = null
        readMarks.clear()
        anchors.clear()
        observed.clear()
        pagingState.values.forEach { it.value = InboxPaging() }
    }

    /** The viewer read [conversationId] up to [uptoSeq] here: its row stops counting what that covers. */
    internal suspend fun noteRead(conversationId: String, uptoSeq: Long) {
        readMarks[conversationId] = maxOf(readMarks[conversationId] ?: 0L, uptoSeq)
        deps.cache.update(ChatSpecs.conversations) { rows ->
            rows.map { row ->
                val last = row.lastMessage?.seq?.toLong() ?: row.lastSeq.toLong()
                if (row.id == conversationId && row.unreadCount > 0 && uptoSeq >= last) row.copy(unreadCount = 0) else row
            }
        }
    }

    /** Takes [conversationId] off the held page (the viewer can no longer read it). */
    internal suspend fun drop(conversationId: String) {
        readMarks.remove(conversationId)
        deps.cache.update(ChatSpecs.conversations) { rows -> rows.filterNot { it.id == conversationId } }
    }

    /** Refetches the list. */
    public suspend fun refresh() {
        deps.cache.invalidate(ChatSpecs.conversationsPattern)
    }

    /** A filtered list is the server's to compute: a signal refetches the ones being observed. */
    private suspend fun refreshFiltered() {
        observed.values.filterNot { it.isEmpty }.forEach { deps.cache.invalidate(KeyPattern.exact(ChatSpecs.conversations(it).key)) }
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
                deps.cache.update(ChatSpecs.conversations) { rows ->
                    val row = rows.firstOrNull { it.id == signal.conversationId } ?: return@update rows
                    found = true
                    listOf(applyInbox(row, message, chat.config.viewer(), readUpTo)) + rows.filterNot { it.id == row.id }
                }
                if (!found) refresh()
                refreshFiltered()
            }
            ChatWire.ServerFrames.CHAT_INBOX_ROOM_UPDATED -> {
                val room = ChatSocket.decode(frame.payload, ChatInboxRoomUpdatedPayload.serializer()) ?: return refresh()
                var found = false
                deps.cache.update(ChatSpecs.conversations) { rows ->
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
            kind = message.kind,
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
