package stapel.chat.ui.demo

import stapel.chat.api.model.LastMessageResponseKind
import stapel.chat.api.model.ConversationResponseKind
import stapel.chat.api.model.ParticipantResponseRole
import androidx.compose.runtime.Composable
import kotlinx.datetime.TimeZone
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.LastMessageResponse
import stapel.chat.api.model.ParticipantResponse
import stapel.chat.model.Activity
import stapel.chat.model.ChatMessage
import stapel.chat.model.OutboxEntry
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadViewState
import stapel.chat.thread.ThreadState
import stapel.chat.upload.LocalPicture
import stapel.chat.upload.StagePhase
import stapel.chat.upload.StagedPicture
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.ui.ChatClock
import stapel.chat.ui.ChatPeople
import stapel.chat.ui.ChatPerson
import stapel.chat.api.error.ChatApiError
import stapel.chat.model.SendRefusal
import stapel.chat.people.ChatContact
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.realtime.StreamState
import stapel.realtime.StreamStatus
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Fixed data of the chat stories: one viewer, two other people, a direct thread and a group. */
object ChatSamples {
    const val ME: String = "u-me"
    const val ANA: String = "u-ana"
    const val BEN: String = "u-ben"

    val now: Instant = Instant.parse("2026-11-30T14:20:00Z")
    val clock: ChatClock = ChatClock(now, TimeZone.UTC)

    /** Names for the three ids. */
    val people: ChatPeople = object : ChatPeople {
        @Composable
        override fun person(userId: String): ChatPerson? = when (userId) {
            ANA -> ChatPerson("Ana Lima")
            BEN -> ChatPerson("Ben Okafor")
            ME -> ChatPerson("Sam Reed")
            else -> null
        }
    }

    /** People for the picker; one has no name to show, one nothing under it. */
    val contacts: List<ChatContact> = listOf(
        ChatContact(ANA, "Ana Lima", "Lisbon"), ChatContact(BEN, "Ben Okafor"), ChatContact("u-unknown", ""),
        ChatContact("u-cleo", "Cleo Marchetti-Vandenberghe of the Harbour Rowing Club", "Usually answers within a day, except at weekends and holidays"),
    )

    /** The server's one refusal of a direct conversation. */
    val refused: ChatApiError = ChatApiError.ChatSendRefused(
        ErrorEnvelope(ErrorCode(SendRefusal.REST_SEND_REFUSED), 403, ErrorParams(emptyMap()), serverText = "refused"),
    )

    /** A small inline preview (a data URI) for the picture story. */
    const val PREVIEW: String = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAABgAAAAQCAIAAACDRijCAAADo0lEQVR42mXMX2f7XAAA4H2SH2OMMfbb/1U7XbZVOl2UyZiMyZjenZuUSMJxNIkTkTp0UiK9OIRz0bR0ESK5SJWW0u/xfoj36s3ly3iun7062HJgzYOVAEoRFBLIZJD2wAKAeR9MdcAQiDCgQzD5BkEAxhSMGCAz4CXAyYG9BIMNgDtg7NWVLaeseWUlKKWoFJKSyUraUxZAmfeVqa4wpERYoUNl8q0EgTKmyogpZKZ4ieLkir1UBhsF7pQq0ractua1laCVolZIWiZraU9bAG3e16a6xpAWYY0Otcm3FgTamGojppGZ5iWak2v2UhtsNLjTqghuObjm4UqApQgLCWYyTHtwAeC8D6c6ZAhGGNJ//xn/3wx6CXRyaC/hYAPhDlaRteWsNW+tBKsUrUKyMtlKe9YCWPO+NdUthqwIW78iy0ssJ7fspTXYWHBnVZG75dw1764EtxTdQnIz2U177gK487471V2G3Ai7vyLXS1wnd+2lO9i4cOdWEdlyZM2TlUBKkRQSyWSS9sgCkHmfTHXCEIkw+RURLyFOTuwlGWwI3JEq8recv+b9leCXol9Ifib7ac9fAH/e96e6z5AfYf9X5HuJ7+S+vfQHGx/u/CoKt1y45sOVEJZiWEhhJodpL1yAcN4Pp3rIUBjhkA7DyXcYBOGYhiMWklnoJaGTh/YyHGxCuAuriG45uubpSqClSAuJZjJNe3QB6LxPpzpliEaY0iGdfNMgoGNKR4ySGfUS6uTUXtLBhsIdrSK25diaZyuBlSIrJJbJLO2xBWDzPpvqjCEWYUaHbPLNgoCNKRsxRmbMS5iTM3vJBhsGd8zY+6N291XhQH0W4lKMCynO5Dg9U1tX6mNNfdBjhuIIx3QYT9pqo6PWu2qNxWQWe0ns5LH9oZ5/qqdf6t+9P0Z33xAOjOdDo3NkPB0bbfknPTNaV8ZjzXhoGFzTuLs3msOfSdtodIx616i9GDevxvWbcZn/2B/G+adx+mVUEeruI+EAPR+izhF6OkbtE8SfodYVeqyhhwbimujuHjVb6LaNGh1U76LaC7p5Rddv6PIdXXyg8090+oWqyOzum8KB+Xxodo7Mp2OzfWLyZ2brynysmQ8Nk2uad/dms2Xets1Gx6x3zdqLefNqXr+Zl+/mxYd5/mmefplVhLv7WDjAz4e4c4SfjnH7BPNnuHWFH2v4oYG5Jr67x80Wvm3jRgfXu7j2gm9e8fUbvnzHFx/4/BOffuG//wEz0lPDDzEQegAAAABJRU5ErkJggg=="

    private fun participant(id: String, read: Int, online: Boolean = false, lastSeen: Instant? = null) =
        ParticipantResponse(userId = id, role = ParticipantResponseRole.Member, lastReadSeq = read, online = online, lastSeenAt = lastSeen)

    fun direct(id: String = "c-ana", peerRead: Int = 9, online: Boolean = false, unread: Int = 0, last: LastMessageResponse? = null, peer: String = ANA) =
        ConversationResponse(
            id = id, kind = ConversationResponseKind.Direct, scopeKey = "demo", supportStatus = "", lastSeq = 12, unreadCount = unread,
            createdAt = now - 72.hours, updatedAt = last?.createdAt ?: now,
            lastMessage = last,
            participants = listOf(participant(ME, 12), participant(peer, peerRead, online, now - 25.minutes)),
        )

    val group: ConversationResponse = ConversationResponse(
        id = "c-trip", kind = ConversationResponseKind.Group, scopeKey = "demo", supportStatus = "", lastSeq = 20, unreadCount = 3,
        createdAt = now - 200.hours, updatedAt = now - 5.minutes, title = "Weekend trip",
        lastMessage = LastMessageResponse(seq = 20, kind = LastMessageResponseKind.Text, createdAt = now - 5.minutes, senderId = BEN, bodyPreview = "I'll bring the tent"),
        participants = listOf(participant(ME, 18), participant(ANA, 20, online = true), participant(BEN, 20)),
    )

    val conversations: List<ConversationResponse> = listOf(
        direct(unread = 2, online = true, last = LastMessageResponse(seq = 12, kind = LastMessageResponseKind.Text, createdAt = now - 3.minutes, senderId = ANA, bodyPreview = "Perfect, see you at the station at nine")),
        group,
        direct("c-ben", peer = BEN, last = LastMessageResponse(seq = 4, kind = LastMessageResponseKind.Text, createdAt = now - 26.hours, senderId = ME, bodyPreview = "Thanks, the invoice is attached")),
        direct("c-shop", peer = "u-unknown", last = LastMessageResponse(seq = 2, kind = LastMessageResponseKind.Text, createdAt = now - 300.hours, senderId = "u-unknown", bodyPreview = null, attachmentTypes = listOf("image"), attachmentCount = 1)),
    )

    fun message(seq: Long, sender: String?, body: String, at: Instant, replyTo: String? = null, edited: Boolean = false, kind: String = "text", attachments: List<AttachmentResponse> = emptyList(), conversation: String = "c-ana") =
        ChatMessage(
            id = "m$seq", conversationId = conversation, senderId = sender, seq = seq, revSeq = seq, kind = kind, body = body,
            replyTo = replyTo, attachments = attachments, edited = edited, createdAt = at,
        )

    val yesterday: Instant = now - 20.hours

    val directMessages: List<ChatMessage> = listOf(
        message(1, ANA, "Hi! Is the bike still for sale?", yesterday),
        message(2, ME, "Hi Ana, yes it is", yesterday + 4.minutes),
        message(3, ME, "It was serviced last month, new chain and brake pads", yesterday + 5.minutes),
        message(4, ANA, "Great. Could I see it tomorrow morning?", yesterday + 11.minutes),
        message(5, ME, "Sure", now - 50.minutes, replyTo = "m4"),
        message(6, ME, "Station square at nine works for me. I can also bring the spare saddle if you want to compare them.", now - 49.minutes, edited = true),
        message(7, ANA, "Perfect, see you at the station at nine", now - 3.minutes, replyTo = "m6"),
    )

    /** A thread with a long run Ana wrote while the viewer was away: unread from `m8` on (the viewer had read up to 7). */
    val catchUpMessages: List<ChatMessage> = directMessages + listOf(
        "One more thing about the bike", "Does it come with lights?", "And is the bell the original one?",
        "My brother might come along to have a look too", "He rides a lot more than I do", "We could also meet a bit later",
        "Ten would work better for him", "Let me know what suits you", "Also: cash or transfer?", "I can bring exact change",
        "Sorry for all the questions!", "See you tomorrow either way",
    ).mapIndexed { i, body -> message(8L + i, ANA, body, now - 2.minutes + (i * 8).seconds) }

    fun items(messages: List<ChatMessage>, peerRead: Long, pending: List<OutboxEntry> = emptyList()): List<ThreadItem> =
        messages.map { ThreadItem.Message(it, it.senderId == ME, it.senderId == ME && peerRead >= it.seq) } + pending.map { ThreadItem.Pending(it) }

    fun outbox(
        id: String,
        body: String,
        failure: String? = null,
        replyTo: String? = null,
        attachments: List<String> = emptyList(),
        retryAt: Instant? = null,
    ) =
        OutboxEntry(
            clientMsgId = id, conversationId = "c-ana", body = body, replyTo = replyTo, createdAt = now - 1.minutes, accountId = "me", failure = failure, retryAt = retryAt,
            attachments = attachments.map { JsonObject(mapOf("key" to JsonPrimitive(it), "type" to JsonPrimitive("image"))) },
        )

    /** A second picture, portrait, for stacks. */
    val portrait: AttachmentResponse = AttachmentResponse(
        key = "image/demo2", type = "image", mime = "image/webp", width = 800, height = 1000, aspect = 0.8,
        previewB64 = PREVIEW, previewKind = "blur", href = "https://cdn.example/image/demo2",
    )

    /** Pictures picked on this device: drawn by the story loader from `local://`. */
    fun local(n: Int, width: Int = 1200, height: Int = 900): LocalPicture = LocalPicture("local://pick/$n", width, height)

    /** A staged picture in [phase]. */
    fun staged(id: Long, phase: StagePhase): StagedPicture = StagedPicture(id, "IMG_$id.jpg", local(id.toInt()), phase)

    val live: StreamStatus = StreamStatus(stream = "chat:conv:c-ana", state = StreamState.Live)

    fun thread(
        messages: List<ChatMessage> = directMessages,
        conversation: ConversationResponse = direct(peerRead = 5, online = true),
        pending: List<OutboxEntry> = emptyList(),
        peerRead: Long = 5,
        stream: StreamStatus? = live,
        activity: List<Activity> = emptyList(),
        shown: Boolean = true,
        hasOlder: Boolean = false,
    ): ThreadViewState = ThreadViewState(
        thread = ThreadState(
            conversationId = conversation.id, messages = messages, pending = pending, activity = activity, conversation = conversation,
            hasOlder = hasOlder, stream = stream, shown = shown,
        ),
        items = items(messages, peerRead, pending),
        viewer = ME,
    )

    val groupMessages: List<ChatMessage> = listOf(
        message(15, ANA, "Who has the big tent?", now - 2.hours, conversation = "c-trip"),
        message(16, BEN, "Me, it sleeps four", now - 110.minutes, conversation = "c-trip"),
        message(17, BEN, "Needs a new pole though", now - 109.minutes, conversation = "c-trip"),
        message(18, ME, "I can pick one up on Friday", now - 60.minutes, conversation = "c-trip"),
        message(19, null, "chat.member_joined", now - 30.minutes, kind = "system", conversation = "c-trip"),
        message(20, BEN, "I'll bring the tent", now - 5.minutes, replyTo = "m15", conversation = "c-trip"),
    )

    val picture: AttachmentResponse = AttachmentResponse(
        key = "image/demo", type = "image", mime = "image/webp", width = 1200, height = 800, aspect = 1.5,
        previewB64 = PREVIEW, previewKind = "blur", href = "https://cdn.example/image/demo",
    )
}
