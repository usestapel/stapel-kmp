package stapel.chat.ui

import stapel.ui.stapelTagOf

/**
 * Test tags of the chat screens (stable: UI tests and the app's own tests address them). A repeated element
 * is keyed: `<base>#<key>` ([stapelTagOf]) with the message, conversation or client message id as the key
 * (opaque server or client ids, not a person's data).
 */
public object ChatTestTags {
    /** The conversation list screen (in every state: loading, empty, failed, rows). */
    public const val LIST: String = "chat.list"

    /** The conversation list's scrolling rows (present while there are conversations). */
    public const val LIST_ROWS: String = "chat.list.rows"

    /** The conversation's avatar in the thread's top bar (the skin's, or the app chrome's). */
    public const val HEADER_AVATAR: String = "chat.thread.header.avatar"

    /** The thread's message list. */
    public const val THREAD: String = "chat.thread"

    /** The composer's text field. */
    public const val COMPOSER: String = "chat.composer"

    /** The composer's pill: the island around the text field (the attach and send buttons are islands of their own). */
    public const val COMPOSER_PILL: String = "chat.composer.pill"

    /** The send button. */
    public const val SEND: String = "chat.composer.send"

    /** The strip above the composer while replying. */
    public const val REPLY_STRIP: String = "chat.composer.reply"

    /** The strip above the composer while editing. */
    public const val EDIT_STRIP: String = "chat.composer.edit"

    /** The strip's cancel button (reply or edit). */
    public const val STRIP_CANCEL: String = "chat.composer.strip.cancel"

    /** The scroll-to-latest button. */
    public const val LATEST: String = "chat.thread.latest"

    /** The line in the composer's place while the thread is read-only (a closed room, no right to post, ended). */
    public const val READ_ONLY: String = "chat.thread.read_only"

    /** The thread's terminal state after its access was revoked (nothing of it is shown any more). */
    public const val ENDED: String = "chat.thread.ended"

    /** The degradation line with its reconnect action. */
    public const val DEGRADED: String = "chat.degraded"

    /** The message menu pane. */
    public const val MENU: String = "chat.menu"

    /** Menu item: reply. */
    public const val MENU_REPLY: String = "chat.menu.reply"

    /** Menu item: copy. */
    public const val MENU_COPY: String = "chat.menu.copy"

    /** Menu item: edit. */
    public const val MENU_EDIT: String = "chat.menu.edit"

    /** Menu item: delete. */
    public const val MENU_DELETE: String = "chat.menu.delete"

    /** The box of [messageId]'s bubble that is pulled to reply; carries the "Reply" semantics custom action. */
    public fun swipeReply(messageId: String): String = stapelTagOf(SWIPE_REPLY, messageId)

    /** Menu item of an app-added message action ([ChatMessageAction.id]). */
    public fun menuAction(id: String): String = stapelTagOf(MENU_ACTION, id)

    /** The menu of a refused send. */
    public const val PENDING_MENU: String = "chat.pending.menu"

    /** Refused send: retry. */
    public const val PENDING_RETRY: String = "chat.pending.retry"

    /** Refused send: discard. */
    public const val PENDING_DISCARD: String = "chat.pending.discard"

    /** The composer's attach button (only with a picker). */
    public const val ATTACH: String = "chat.composer.attach"

    /** The staged pictures above the composer. */
    public const val STAGED: String = "chat.composer.staged"

    /** The full-screen viewer of the thread's pictures. */
    public const val VIEWER: String = "chat.viewer"

    /** The picture preview before sending (crop, draw, send) or of a staged picture. */
    public const val PICTURE_CONFIRM: String = "chat.picture_confirm"

    /** The composer's row: the pill (or what covers it while recording) and the voice button. */
    public const val COMPOSER_ROW: String = "chat.composer.row"

    /** The voice button (record; send while recording, locked or holding a draft). */
    public const val MIC: String = "chat.composer.mic"

    /** The lock badge above the held voice button. */
    public const val LOCK_BADGE: String = "chat.composer.mic.lock"

    /** The recording pill that covers the composer while recording. */
    public const val RECORDING: String = "chat.composer.recording"

    /** The recording's timer. */
    public const val RECORDING_TIMER: String = "chat.composer.recording.timer"

    /** "Slide to cancel" while held. */
    public const val RECORDING_HINT: String = "chat.composer.recording.hint"

    /** "Cancel" of a locked recording. */
    public const val RECORDING_CANCEL: String = "chat.composer.recording.cancel"

    /** The line about the voice button (too short, permission, unavailable). */
    public const val VOICE_HINT: String = "chat.composer.voice.hint"

    /** "Open settings" beside the permission explanation. */
    public const val VOICE_SETTINGS: String = "chat.composer.voice.settings"

    /** The voice draft that covers the composer. */
    public const val VOICE_DRAFT: String = "chat.composer.voice.draft"

    /** The voice draft's delete button. */
    public const val VOICE_DRAFT_DISCARD: String = "chat.composer.voice.draft.discard"

    /** A staged picture. */
    public fun staged(id: Long): String = stapelTagOf(STAGED_PICTURE, "$id")

    /** A failed staged picture's retry. */
    public fun stagedRetry(id: Long): String = stapelTagOf(STAGED_RETRY, "$id")

    /** A staged picture's picture (tappable when it can be re-edited). */
    public fun stagedOpen(id: Long): String = stapelTagOf(STAGED_OPEN, "$id")

    /** A staged picture's remove button. */
    public fun stagedRemove(id: Long): String = stapelTagOf(STAGED_REMOVE, "$id")

    /** Picture [index] of a pending send's bubble. */
    public fun pendingPicture(clientMsgId: String, index: Int): String = stapelTagOf(PENDING_PICTURE, "$clientMsgId-$index")

    /** A conversation row. */
    public fun row(conversationId: String): String = stapelTagOf(ROW, conversationId)

    /** A committed message's bubble. */
    public fun bubble(messageId: String): String = stapelTagOf(BUBBLE, messageId)

    /** A system line of the thread (every one; a tappable one is also a button). */
    public fun systemLine(messageId: String): String = stapelTagOf(SYSTEM_LINE, messageId)

    /** The author line above a group bubble (the name, then the person's subtitle when there is one). */
    public fun author(messageId: String): String = stapelTagOf(AUTHOR, messageId)

    /** A bubble's quote. */
    public fun quote(messageId: String): String = stapelTagOf(QUOTE, messageId)

    /** A bubble's picture. */
    public fun picture(messageId: String): String = stapelTagOf(PICTURE, messageId)

    /** Picture [index] of a message's bubble (the first one is [picture]). */
    public fun picture(messageId: String, index: Int): String = if (index == 0) picture(messageId) else stapelTagOf(PICTURE, "$messageId-$index")

    /** A pending send's bubble. */
    public fun pending(clientMsgId: String): String = stapelTagOf(PENDING, clientMsgId)

    /** A refused send's error marker. */
    public fun pendingFailed(clientMsgId: String): String = stapelTagOf(PENDING_FAILED, clientMsgId)

    /** The reason line under a refused send whose refusal has its own words (a closed room, no right to post). */
    public fun pendingReason(clientMsgId: String): String = stapelTagOf(PENDING_REASON, clientMsgId)

    /** A voice message's player (`m:<message id>#<index>`, `p:<client_msg_id>` pending, `draft`; see [voiceKey]). */
    public fun voice(id: String): String = stapelTagOf(VOICE, voiceKey(id))

    /** A voice message's play / pause disc. */
    public fun voicePlay(id: String): String = stapelTagOf(VOICE_PLAY, voiceKey(id))

    /** A voice message's waveform (tap or drag to seek). */
    public fun voiceWave(id: String): String = stapelTagOf(VOICE_WAVE, voiceKey(id))

    /** A voice message's duration (elapsed while playing). */
    public fun voiceTime(id: String): String = stapelTagOf(VOICE_TIME, voiceKey(id))

    /** A voice message's speed button. */
    public fun voiceSpeed(id: String): String = stapelTagOf(VOICE_SPEED, voiceKey(id))

    /** The instance key of a voice player id: `m:42#1` → `m_42-1`, `p:<id>` → `p_<id>`. */
    public fun voiceKey(id: String): String = id.replace(':', '_').replace('#', '-')

    // The bases of the keyed tags above: an instance is `<base>#<key>` (stapelTagOf).

    /** Base of [swipeReply]. */
    public const val SWIPE_REPLY: String = "chat.swipe.reply"

    /** Base of [menuAction]. */
    public const val MENU_ACTION: String = "chat.menu.action"

    /** Base of [staged]. */
    public const val STAGED_PICTURE: String = "chat.composer.staged.picture"

    /** Base of [stagedRetry]. */
    public const val STAGED_RETRY: String = "chat.composer.staged.retry"

    /** Base of [stagedOpen]. */
    public const val STAGED_OPEN: String = "chat.composer.staged.open"

    /** Base of [stagedRemove]. */
    public const val STAGED_REMOVE: String = "chat.composer.staged.remove"

    /** Base of [pendingPicture]. */
    public const val PENDING_PICTURE: String = "chat.pending.picture"

    /** Base of [row]. */
    public const val ROW: String = "chat.list.row"

    /** Base of [bubble]. */
    public const val BUBBLE: String = "chat.bubble"

    /** Base of [systemLine]. */
    public const val SYSTEM_LINE: String = "chat.system"

    /** Base of [author]. */
    public const val AUTHOR: String = "chat.bubble.author"

    /** Base of [quote]. */
    public const val QUOTE: String = "chat.quote"

    /** Base of [picture]. */
    public const val PICTURE: String = "chat.picture"

    /** Base of [pending]. */
    public const val PENDING: String = "chat.pending"

    /** Base of [pendingFailed]. */
    public const val PENDING_FAILED: String = "chat.pending.failed"

    /** Base of [pendingReason]. */
    public const val PENDING_REASON: String = "chat.pending.reason"

    /** Base of [voice]. */
    public const val VOICE: String = "chat.voice"

    /** Base of [voicePlay]. */
    public const val VOICE_PLAY: String = "chat.voice.play"

    /** Base of [voiceWave]. */
    public const val VOICE_WAVE: String = "chat.voice.wave"

    /** Base of [voiceTime]. */
    public const val VOICE_TIME: String = "chat.voice.time"

    /** Base of [voiceSpeed]. */
    public const val VOICE_SPEED: String = "chat.voice.speed"
}
