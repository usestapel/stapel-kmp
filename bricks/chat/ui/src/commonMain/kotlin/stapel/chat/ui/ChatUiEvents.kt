package stapel.chat.ui

import stapel.runtime.EventCatalog
import stapel.runtime.Prop
import stapel.runtime.StapelEvent

/**
 * What the chat screens record when a person acts. Message text, names and ids of people or messages are
 * never props; the conversation kind, an attachment kind and the way an action was reached are.
 */
public object ChatUiEvents : EventCatalog("chat") {
    /** A conversation was opened from the list. */
    public val ConversationOpened: StapelEvent = event(
        "chat.conversation.opened",
        "A conversation was opened from the list",
        "conversation" to Prop.oneOf("direct or group", "direct", "group"),
    )

    /** The conversation list was refreshed. */
    public val ConversationsRefreshed: StapelEvent = event(
        "chat.conversations.refreshed",
        "The conversation list was refreshed by the person",
        "via" to Prop.oneOf("pull (the gesture) or retry (the failed-load action)", "pull", "retry"),
    )

    /** Reconnecting live updates was asked for. */
    public val Reconnected: StapelEvent = event(
        "chat.connection.reconnect_requested",
        "Reconnecting live updates was requested from the degradation line",
        "screen" to Prop.oneOf("thread or list", "thread", "list"),
    )

    /** The thread was left with its back button. */
    public val ThreadClosed: StapelEvent = event("chat.thread.closed", "The thread's back button was tapped")

    /** A message was sent from the composer. */
    public val MessageSent: StapelEvent = event(
        "chat.message.sent",
        "A message was sent from the composer",
        "content" to Prop.oneOf("text or pictures (staged pictures go with it)", "text", "pictures"),
        "reply" to Prop.boolean("true when it answers a message"),
    )

    /** An edited message was saved. */
    public val EditSaved: StapelEvent = event("chat.message.edit_saved", "The edited text of a message was saved")

    /** Editing a message was started from its menu. */
    public val EditStarted: StapelEvent = event("chat.message.edit_started", "Editing a message was started from its menu")

    /** Editing was cancelled from the strip above the composer. */
    public val EditCancelled: StapelEvent = event("chat.message.edit_cancelled", "Editing a message was cancelled")

    /** Answering a message was started. */
    public val ReplyStarted: StapelEvent = event(
        "chat.message.reply_started",
        "Answering a message was started",
        "via" to Prop.oneOf("menu, double_tap, swipe or accessibility", "menu", "double_tap", "swipe", "accessibility"),
    )

    /** Answering was cancelled from the strip above the composer. */
    public val ReplyCancelled: StapelEvent = event("chat.message.reply_cancelled", "Answering a message was cancelled")

    /** A message was deleted from its menu. */
    public val MessageDeleted: StapelEvent = event("chat.message.deleted", "A message was deleted from its menu")

    /** A message's text was copied. */
    public val MessageCopied: StapelEvent = event("chat.message.copied", "A message's text was copied from its menu")

    /** An action the app added to the message menu was chosen. */
    public val MessageActionChosen: StapelEvent = event(
        "chat.message.action_chosen",
        "An action the app added to a message's menu was chosen",
        "action" to Prop.qualifiedId("the action's id as the app named it"),
    )

    /** The menu of a message or of a failed send was opened. */
    public val MenuOpened: StapelEvent = event(
        "chat.message.menu_opened",
        "The menu of a message, or of a send that failed, was opened",
        "target" to Prop.oneOf("message or failed_send", "message", "failed_send"),
        "via" to Prop.oneOf("long_press, secondary_click, accessibility or tap", "long_press", "secondary_click", "accessibility", "tap"),
    )

    /** A failed send was tried again. */
    public val SendRetried: StapelEvent = event("chat.message.retried", "A send that failed was tried again")

    /** A failed send was discarded. */
    public val SendDiscarded: StapelEvent = event("chat.message.discarded", "A send that failed was discarded")

    /** The quoted message of a reply was tapped. */
    public val QuoteTapped: StapelEvent = event("chat.quote.tapped", "The quote of a reply was tapped to jump to the message")

    /** The scroll-to-latest button was tapped. */
    public val LatestTapped: StapelEvent = event(
        "chat.thread.latest_tapped",
        "The scroll-to-latest button was tapped",
        "unread" to Prop.number("How many unread messages the button showed"),
    )

    /** A picture was opened in the viewer. */
    public val PhotoOpened: StapelEvent = event(
        "chat.photo.opened",
        "A picture of the thread was opened in the viewer",
        "pending" to Prop.boolean("true for a picture of a send not yet confirmed"),
    )

    /** The picture picker was opened from the composer. */
    public val AttachOpened: StapelEvent = event("chat.attachment.picker_opened", "The attach button opened the picture picker")

    /** Pictures were dropped on the window or pasted into it while a thread was open. */
    public val PicturesArrived: StapelEvent = event(
        "chat.attachment.arrived",
        "Pictures were dropped on the window or pasted while a thread was open",
        "via" to Prop.oneOf("dropped or pasted", "dropped", "pasted"),
        "count" to Prop.number("How many pictures were taken (at most the picker's limit)"),
    )

    /** A staged picture was opened to crop or draw. */
    public val StagedOpened: StapelEvent = event("chat.attachment.edit_opened", "A staged picture was opened to be cropped or drawn on")

    /** A staged picture was taken out. */
    public val StagedRemoved: StapelEvent = event("chat.attachment.removed", "A staged picture was removed from the composer")

    /** A staged picture that failed to upload was retried. */
    public val StagedRetried: StapelEvent = event("chat.attachment.retried", "A staged picture that failed was retried")

    /** A voice recording was started. */
    public val VoiceRecordStarted: StapelEvent = event(
        "chat.voice.record_started",
        "A voice recording started",
        "mode" to Prop.oneOf("hold (the finger is down) or locked (hands-free)", "hold", "locked"),
    )

    /** A held recording was locked. */
    public val VoiceRecordLocked: StapelEvent = event("chat.voice.record_locked", "A held voice recording was locked hands-free")

    /** A recording was cancelled. */
    public val VoiceRecordCancelled: StapelEvent = event(
        "chat.voice.record_cancelled",
        "A voice recording was cancelled and thrown away",
        "via" to Prop.oneOf("slide (a slide toward the start) or button (Cancel of a locked recording)", "slide", "button"),
    )

    /** A voice message was sent. */
    public val VoiceSent: StapelEvent = event(
        "chat.voice.sent",
        "A voice message was sent",
        "via" to Prop.oneOf("hold (released), locked (the send button) or draft (a kept recording)", "hold", "locked", "draft"),
    )

    /** A voice draft was thrown away. */
    public val VoiceDraftDiscarded: StapelEvent = event("chat.voice.draft_discarded", "A kept voice recording was discarded")

    /** The system settings were opened from the voice hint. */
    public val VoiceSettingsOpened: StapelEvent = event("chat.voice.settings_opened", "The settings were opened from the microphone explanation")

    /** A voice message was played. */
    public val VoicePlayed: StapelEvent = event(
        "chat.voice.played",
        "A voice message was played, resumed or retried",
        "retry" to Prop.boolean("true when it tried again after a failure"),
    )

    /** A voice message was paused. */
    public val VoicePaused: StapelEvent = event("chat.voice.paused", "A playing voice message was paused")

    /** A voice message was sought. */
    public val VoiceSought: StapelEvent = event(
        "chat.voice.sought",
        "The position of a voice message was moved",
        "via" to Prop.oneOf("gesture or accessibility", "gesture", "accessibility"),
    )

    /** The playback speed was changed. */
    public val VoiceSpeedChanged: StapelEvent = event(
        "chat.voice.speed_changed",
        "The playback speed of voice messages was stepped",
        "speed" to Prop.oneOf("1, 1.5 or 2", "1", "1.5", "2"),
    )
}
