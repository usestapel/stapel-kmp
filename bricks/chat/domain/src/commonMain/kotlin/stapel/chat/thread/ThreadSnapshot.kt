package stapel.chat.thread

import kotlinx.serialization.Serializable
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.ConversationResponseState
import stapel.chat.api.model.ParticipantResponse
import stapel.chat.api.wire.ChatRoomUpdatedPayload
import stapel.chat.model.ChatMessage
import kotlin.time.Instant

/**
 * What a device holds of one thread, and the rules for changing it. Stored in the cache as one entry per
 * conversation, so an offline open draws the last known thread at once.
 *
 * Rules (each has a test in `ThreadSnapshotTest`):
 * 1. Upsert by [ChatMessage.id]; a revision older than the one held (`revSeq` lower) never overwrites it.
 * 2. Order by the payload's `seq`, never by the envelope seq and never by time.
 * 3. A tombstone purges its id, and the id stays purged: a late copy of the live message (an older REST
 *    page) cannot bring it back. A moved message's tombstone (`moved_to` set) is one: the message left
 *    this conversation.
 * 4. [cursor] (the highest envelope seq applied, i.e. `rev_seq`) only moves forward and only from journal
 *    frames or a hydration's conversation `last_seq`; it is what `hello{last_seq}` sends.
 * 5. A hidden message stays in its place as a placeholder; hiding and unhiding are revisions (a fresh
 *    `rev_seq`), so rule 1 decides which of the two a late copy may overwrite.
 *
 * @property conversationId the conversation.
 * @property messages live messages, ascending by `seq`; tombstones are not kept.
 * @property cursor the resume cursor.
 * @property olderAnchor the history anchor of the next older page, or null.
 * @property hasOlder whether older history exists on the server beyond [messages].
 * @property conversation the conversation row (participants with markers and presence, `socket_path`).
 * @property purged ids of tombstones seen.
 */
@Serializable
public data class ThreadSnapshot(
    val conversationId: String,
    val messages: List<ChatMessage> = emptyList(),
    val cursor: Long = 0L,
    val olderAnchor: String? = null,
    val hasOlder: Boolean = false,
    val conversation: ConversationResponse? = null,
    val purged: Set<String> = emptySet(),
) {
    /** Applies one message; [envelopeSeq] is the journal frame's seq (null for a REST row). */
    public fun upsert(message: ChatMessage, envelopeSeq: Long? = null): ThreadSnapshot {
        val moved = if (envelopeSeq != null && envelopeSeq > cursor) copy(cursor = envelopeSeq) else this
        if (message.conversationId != conversationId) return moved
        if (message.id in purged) return moved
        if (message.deleted || message.movedTo != null) {
            return moved.copy(messages = messages.filterNot { it.id == message.id }, purged = purged + message.id)
        }
        val held = messages.firstOrNull { it.id == message.id }
        if (held != null && held.revSeq > message.revSeq) return moved
        val rest = if (held == null) messages else messages.filterNot { it.id == message.id }
        val index = rest.indexOfFirst { it.seq > message.seq }.let { if (it < 0) rest.size else it }
        return moved.copy(messages = rest.subList(0, index) + message + rest.subList(index, rest.size))
    }

    /** Applies every message of a REST page (any order). */
    public fun upsertAll(page: List<ChatMessage>): ThreadSnapshot = page.fold(this) { acc, m -> acc.upsert(m) }

    /** Applies a room card change (`chat.room.updated`) to the held conversation row. */
    public fun withRoom(room: ChatRoomUpdatedPayload): ThreadSnapshot {
        val row = conversation ?: return this
        if (room.conversationId != conversationId) return this
        return copy(
            conversation = row.copy(
                title = room.title,
                description = room.description,
                state = ConversationResponseState.of(room.state),
                hidden = room.hidden,
                pinned = room.pinned,
            ),
        )
    }

    /** The `seq` of the newest live message, or null. */
    public val newestSeq: Long? get() = messages.lastOrNull()?.seq

    /** The read marker of [userId] from the conversation row (0 when unknown). */
    public fun readMarker(userId: String): Long =
        conversation?.participants?.firstOrNull { it.userId == userId }?.lastReadSeq?.toLong() ?: 0L

    /**
     * Takes [row] as the conversation row, keeping every participant's read and delivery marker at the
     * highest value seen: the row may have been read before a marker the socket already brought.
     */
    public fun withConversation(row: ConversationResponse): ThreadSnapshot {
        val held = conversation?.participants.orEmpty().associateBy { it.userId }
        if (held.isEmpty()) return copy(conversation = row)
        return copy(conversation = row.copy(participants = row.participants?.map { fresh -> held[fresh.userId]?.let { fresh.notBehind(it) } ?: fresh }))
    }

    /** Moves [userId]'s read marker forward to [seq] (markers never move back). */
    public fun withRead(userId: String, seq: Long): ThreadSnapshot = withParticipant(userId) {
        if (seq > it.lastReadSeq) it.copy(lastReadSeq = seq.toInt()) else it
    }

    /** Moves [userId]'s delivery marker forward to [seq]. */
    public fun withDelivered(userId: String, seq: Long): ThreadSnapshot = withParticipant(userId) {
        if (seq > (it.lastDeliveredSeq ?: 0)) it.copy(lastDeliveredSeq = seq.toInt()) else it
    }

    /** Applies a presence flip of [userId] (the OTHER person's own sockets, never this client's). */
    public fun withPresence(userId: String, online: Boolean, lastSeenAt: Instant?, onlineUntil: Instant?): ThreadSnapshot =
        withParticipant(userId) { it.copy(online = online, lastSeenAt = lastSeenAt ?: it.lastSeenAt, onlineUntil = onlineUntil) }

    private fun withParticipant(
        userId: String,
        change: (ParticipantResponse) -> ParticipantResponse,
    ): ThreadSnapshot {
        val row = conversation ?: return this
        val participants = row.participants ?: return this
        if (participants.none { it.userId == userId }) return this
        return copy(conversation = row.copy(participants = participants.map { if (it.userId == userId) change(it) else it }))
    }
}

/** This participant with markers no lower than [held]'s. */
private fun ParticipantResponse.notBehind(held: ParticipantResponse): ParticipantResponse {
    val delivered = listOfNotNull(lastDeliveredSeq, held.lastDeliveredSeq).maxOrNull()
    return copy(lastReadSeq = maxOf(lastReadSeq, held.lastReadSeq), lastDeliveredSeq = delivered)
}
