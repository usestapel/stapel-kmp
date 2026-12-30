package stapel.chat.ui

/** Test tags of the chat screens (stable: UI tests and the app's own tests address them). */
public object ChatTestTags {
    /** The conversation list screen (in every state: loading, empty, failed, rows). */
    public const val LIST: String = "chat.list"

    /** The conversation list's scrolling rows (present while there are conversations). */
    public const val LIST_ROWS: String = "chat.list.rows"

    /** The list's "New message" button, which opens the people picker. */
    public const val NEW_MESSAGE: String = "chat.list.new_message"

    /** The people picker (in every state). */
    public const val PEOPLE: String = "chat.people"

    /** The picker's search field. */
    public const val PEOPLE_SEARCH: String = "chat.people.search"

    /** The picker's scrolling rows (present while there are people). */
    public const val PEOPLE_ROWS: String = "chat.people.rows"

    /** The picker's failed lookup, with its retry. */
    public const val PEOPLE_ERROR: String = "chat.people.error"

    /** The screen of a link to a person while the conversation opens, and when it did not. */
    public const val DIRECT: String = "chat.direct"

    /** The line saying that a direct conversation was refused (in the picker and on [DIRECT]). */
    public const val DIRECT_REFUSED: String = "chat.direct.refused"

    /** The error of a direct conversation that did not open for another reason. */
    public const val DIRECT_ERROR: String = "chat.direct.error"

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

    /** A thread whose first load failed: the error with its retry. */
    public const val THREAD_ERROR: String = "chat.thread.error"

    /** The composer's character counter, shown near the limit. */
    public const val LENGTH_COUNTER: String = "chat.composer.length"

    /** The composer's line saying that the text is over the limit and why nothing is sent. */
    public const val TOO_LONG: String = "chat.composer.too_long"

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
    public fun swipeReply(messageId: String): String = "chat.swipe.reply.$messageId"

    /** Menu item of an app-added message action ([ChatMessageAction.id]). */
    public fun menuAction(id: String): String = "chat.menu.action.$id"

    /** The menu of a refused or waiting send. */
    public const val PENDING_MENU: String = "chat.pending.menu"

    /** Refused or waiting send: retry now. */
    public const val PENDING_RETRY: String = "chat.pending.retry"

    /** Send refused because of its attachment: take it back into the composer. */
    public const val PENDING_CHOOSE_AGAIN: String = "chat.pending.choose_again"

    /** Refused or waiting send: copy its text. */
    public const val PENDING_COPY: String = "chat.pending.copy"

    /** Refused or waiting send: discard. */
    public const val PENDING_DISCARD: String = "chat.pending.discard"

    /** The composer's attach button (only with a picker). */
    public const val ATTACH: String = "chat.composer.attach"

    /** The line saying that the message holds as many pictures as it can (the attach button is off then). */
    public const val ATTACH_LIMIT: String = "chat.composer.attach.limit"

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

    /** The region above the composer the line about the voice button appears in; always there, so a screen reader hears it. */
    public const val VOICE_NOTICE: String = "chat.composer.voice.notice"

    /** "Open settings" beside the permission explanation. */
    public const val VOICE_SETTINGS: String = "chat.composer.voice.settings"

    /** The voice draft that covers the composer. */
    public const val VOICE_DRAFT: String = "chat.composer.voice.draft"

    /** The voice draft's delete button. */
    public const val VOICE_DRAFT_DISCARD: String = "chat.composer.voice.draft.discard"

    /** A staged picture. */
    public fun staged(id: Long): String = "chat.composer.staged.$id"

    /** A failed staged picture's retry. */
    public fun stagedRetry(id: Long): String = "chat.composer.staged.$id.retry"

    /** A staged picture's picture (tappable when it can be re-edited). */
    public fun stagedOpen(id: Long): String = "chat.composer.staged.$id.open"

    /** A staged picture's remove button. */
    public fun stagedRemove(id: Long): String = "chat.composer.staged.$id.remove"

    /** Picture [index] of a pending send's bubble. */
    public fun pendingPicture(clientMsgId: String, index: Int): String = "chat.pending.$clientMsgId.picture.$index"

    /** A conversation row. */
    public fun row(conversationId: String): String = "chat.list.row.$conversationId"

    /** A person's row in the people picker. */
    public fun person(userId: String): String = "chat.people.person.$userId"

    /** A committed message's bubble. */
    public fun bubble(messageId: String): String = "chat.bubble.$messageId"

    /** A system line of the thread (every one; a tappable one is also a button). */
    public fun systemLine(messageId: String): String = "chat.system.$messageId"

    /** The author line above a group bubble (the name, then the person's subtitle when there is one). */
    public fun author(messageId: String): String = "chat.bubble.$messageId.author"

    /** A bubble's quote. */
    public fun quote(messageId: String): String = "chat.quote.$messageId"

    /** A bubble's picture. */
    public fun picture(messageId: String): String = "chat.picture.$messageId"

    /** Picture [index] of a message's bubble (the first one is [picture]). */
    public fun picture(messageId: String, index: Int): String = if (index == 0) picture(messageId) else "chat.picture.$messageId.$index"

    /** "Try again" in the place of picture [index] that did not load. */
    public fun pictureRetry(messageId: String, index: Int): String = "${picture(messageId, index)}.retry"

    /** A pending send's bubble. */
    public fun pending(clientMsgId: String): String = "chat.pending.$clientMsgId"

    /** A refused send's error marker. */
    public fun pendingFailed(clientMsgId: String): String = "chat.pending.$clientMsgId.failed"

    /** A waiting send's marker (it is retried by itself; tapping offers retry now and discard). */
    public fun pendingWaiting(clientMsgId: String): String = "chat.pending.$clientMsgId.waiting"

    /** The line under a refused send (why) or a waiting one (that it will be retried). */
    public fun pendingReason(clientMsgId: String): String = "chat.pending.$clientMsgId.reason"

    /** Attachment [index] of a message (among all of them) drawn as a chip: its name and type. */
    public fun attachment(messageId: String, index: Int): String = "chat.attachment.$messageId.$index"

    /** A voice message's player (`m:<message id>#<index>`, `p:<client_msg_id>` pending, `draft`). */
    public fun voice(id: String): String = "chat.voice.$id"

    /** A voice message's play / pause disc. */
    public fun voicePlay(id: String): String = "chat.voice.$id.play"

    /** A voice message's waveform (tap or drag to seek). */
    public fun voiceWave(id: String): String = "chat.voice.$id.wave"

    /** A voice message's duration (elapsed while playing). */
    public fun voiceTime(id: String): String = "chat.voice.$id.time"

    /** Why a voice message has nothing to play. */
    public fun voiceReason(id: String): String = "chat.voice.$id.reason"

    /** A voice message's speed button. */
    public fun voiceSpeed(id: String): String = "chat.voice.$id.speed"
}
