package stapel.chat.model

import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.ConversationResponseState
import stapel.chat.api.wire.ChatWire

/**
 * Whether the viewer can still write in a thread, and if not, why. A screen replaces its composer by the
 * reason's line while it is not [Writable].
 */
public sealed interface ThreadAccess {
    /** The viewer can send, edit and delete. */
    public data object Writable : ThreadAccess

    /**
     * The room is closed (`state: closed`): read-only for everyone until it is reopened. The wire names no
     * reason; the history holds a system line `chat.room.closed:<actor>` saying who closed it and when.
     */
    public data object RoomClosed : ThreadAccess

    /** The room's access policy lets the viewer read but not post (`can_post: false`). */
    public data object WriteForbidden : ThreadAccess

    /**
     * Terminal: the server ended the viewer's subscription (a `kick`, close 4410) for [reason]. The thread
     * will not come back on its own; an [ChatKickReason.AccessRevoked] thread also dropped its local copy.
     */
    public data class Ended(
        /** Why the server ended it. */
        val reason: ChatKickReason,
    ) : ThreadAccess

    /** Whether the composer is usable. */
    public val canWrite: Boolean get() = this == Writable

    /** Derivation from the conversation row. */
    public companion object {
        /** What [row] says (closed wins over a missing write right); [Writable] while the row is unknown. */
        public fun of(row: ConversationResponse?): ThreadAccess = when {
            row == null -> Writable
            row.state == ConversationResponseState.Closed -> RoomClosed
            row.canPost == false -> WriteForbidden
            else -> Writable
        }
    }
}

/** Why the server ended a subscription (`kick.reason`, [ChatWire.KickReasons]). */
public sealed interface ChatKickReason {
    /** The wire value. */
    public val wire: String

    /** The room's access policy no longer admits the viewer (`access_revoked`). */
    public data object AccessRevoked : ChatKickReason {
        override val wire: String get() = ChatWire.KickReasons.ACCESS_REVOKED
    }

    /** The viewer left the conversation (`left_conversation`). */
    public data object LeftConversation : ChatKickReason {
        override val wire: String get() = ChatWire.KickReasons.LEFT_CONVERSATION
    }

    /** Someone removed the viewer (`removed_from_conversation`). */
    public data object RemovedFromConversation : ChatKickReason {
        override val wire: String get() = ChatWire.KickReasons.REMOVED_FROM_CONVERSATION
    }

    /** The viewer's account was deleted (`account_deleted`). */
    public data object AccountDeleted : ChatKickReason {
        override val wire: String get() = ChatWire.KickReasons.ACCOUNT_DELETED
    }

    /** A reason this client version does not know (a newer backend). */
    public data class Unknown(
        override val wire: String,
    ) : ChatKickReason

    /** Lookup. */
    public companion object {
        /** Every reason this client version knows. */
        public val known: List<ChatKickReason> = listOf(AccessRevoked, LeftConversation, RemovedFromConversation, AccountDeleted)

        /** The reason for [wire]; [Unknown] for a value this version does not know, or none. */
        public fun of(wire: String?): ChatKickReason = known.firstOrNull { it.wire == wire } ?: Unknown(wire.orEmpty())
    }
}

/**
 * What a refused send ([OutboxEntry.failure]) means for the UI. The REST code (`error.403.…`) and the
 * socket code of one refusal map to the same case. A refusal is never retried by the outbox; the person
 * may retry or discard it.
 */
public sealed interface SendRefusal {
    /** The code as stored in [OutboxEntry.failure]. */
    public val code: String

    /** The room is closed (`error.403.chat_room_closed`, socket `room_closed`). */
    public data class RoomClosed(override val code: String) : SendRefusal

    /** The viewer may read but not post here (`error.403.chat_write_forbidden`, socket `write_forbidden`). */
    public data class WriteForbidden(override val code: String) : SendRefusal

    /**
     * The message was not accepted, without a reason (`error.403.chat_send_refused`, socket `send_refused`):
     * a block in either direction or a rule of the app. The server says no more, and neither may a screen.
     */
    public data class Refused(override val code: String) : SendRefusal

    /** Any other refusal; its text comes from the error catalog by [catalogCode]. */
    public data class Other(override val code: String) : SendRefusal

    /** Classification. */
    public companion object {
        /** REST code of a send refused because the room is closed. */
        public const val REST_ROOM_CLOSED: String = "error.403.chat_room_closed"

        /** REST code of a send the access policy forbids. */
        public const val REST_WRITE_FORBIDDEN: String = "error.403.chat_write_forbidden"

        /** REST code of a send (or of opening a direct conversation) refused without a reason. */
        public const val REST_SEND_REFUSED: String = "error.403.chat_send_refused"

        /** REST code of a send refused because one of its attachments is not the sender's. */
        public const val REST_ATTACHMENT_NOT_OWNED: String = "error.403.chat_attachment_not_owned"

        /** The case of [code]. */
        public fun of(code: String): SendRefusal = when (code) {
            REST_ROOM_CLOSED, ChatWire.Errors.ROOM_CLOSED -> RoomClosed(code)
            REST_WRITE_FORBIDDEN, ChatWire.Errors.WRITE_FORBIDDEN -> WriteForbidden(code)
            REST_SEND_REFUSED, ChatWire.Errors.SEND_REFUSED -> Refused(code)
            else -> Other(code)
        }
    }
}

/** [failure][OutboxEntry.failure] classified; null while the entry is waiting. */
public val OutboxEntry.refusal: SendRefusal? get() = failure?.let(SendRefusal::of)

/**
 * The error-catalog code of this refusal's text: the REST code itself, or for a socket code the REST code of
 * the same refusal. A code this client version does not know is returned as it is and has no text.
 */
public val SendRefusal.catalogCode: String get() = SOCKET_TO_REST[code] ?: code

private val SOCKET_TO_REST: Map<String, String> = mapOf(
    ChatWire.Errors.ATTACHMENT_NOT_OWNED to SendRefusal.REST_ATTACHMENT_NOT_OWNED,
    ChatWire.Errors.ATTACHMENTS_DISABLED to "error.400.chat_attachments_disabled",
    ChatWire.Errors.EMPTY to "error.400.chat_empty_message",
    ChatWire.Errors.INVALID_ATTACHMENT to "error.400.chat_invalid_attachment",
    ChatWire.Errors.INVALID_REPLY to "error.400.chat_invalid_reply",
    ChatWire.Errors.NOT_FOUND to "error.404.chat_conversation_not_found",
    ChatWire.Errors.ROOM_CLOSED to SendRefusal.REST_ROOM_CLOSED,
    ChatWire.Errors.SEND_REFUSED to SendRefusal.REST_SEND_REFUSED,
    ChatWire.Errors.TOO_LONG to "error.400.chat_body_too_long",
    ChatWire.Errors.UNAUTHORIZED to "error.401.unauthorized",
    ChatWire.Errors.UNAVAILABLE to "error.503.chat_access_unavailable",
    ChatWire.Errors.UNKNOWN_ATTACHMENT_TYPE to "error.400.chat_unknown_attachment_type",
    ChatWire.Errors.WRITE_FORBIDDEN to SendRefusal.REST_WRITE_FORBIDDEN,
)
