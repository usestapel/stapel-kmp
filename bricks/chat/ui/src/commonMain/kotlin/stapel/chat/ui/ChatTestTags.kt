package stapel.chat.ui

/** Test tags of the chat screens (stable: UI tests and the app's own tests address them). */
public object ChatTestTags {
    /** The conversation list. */
    public const val LIST: String = "chat.list"

    /** The thread's message list. */
    public const val THREAD: String = "chat.thread"

    /** The composer's text field. */
    public const val COMPOSER: String = "chat.composer"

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

    /** The menu of a refused send. */
    public const val PENDING_MENU: String = "chat.pending.menu"

    /** Refused send: retry. */
    public const val PENDING_RETRY: String = "chat.pending.retry"

    /** Refused send: discard. */
    public const val PENDING_DISCARD: String = "chat.pending.discard"

    /** A conversation row. */
    public fun row(conversationId: String): String = "chat.list.row.$conversationId"

    /** A committed message's bubble. */
    public fun bubble(messageId: String): String = "chat.bubble.$messageId"

    /** A bubble's quote. */
    public fun quote(messageId: String): String = "chat.quote.$messageId"

    /** A bubble's picture. */
    public fun picture(messageId: String): String = "chat.picture.$messageId"

    /** A pending send's bubble. */
    public fun pending(clientMsgId: String): String = "chat.pending.$clientMsgId"

    /** A refused send's error marker. */
    public fun pendingFailed(clientMsgId: String): String = "chat.pending.$clientMsgId.failed"
}
