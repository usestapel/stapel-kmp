package stapel.chat.ui

import stapel.chat.api.error.ChatErrorCatalog
import stapel.i18n.I18nBundle
import stapel.i18n.StringKey
import stapel.result.text.ErrorCatalog

/**
 * Typed keys of the copy this library shares with the web pair (`@stapel/chat-react`): the same key
 * names and the same English and Russian sentences (`WebParityTest` holds the names to the web list).
 */
public object ChatStrings {
    /** "Messages" — the destination's label. */
    public val NavConversations: StringKey = StringKey("chat.nav.conversations")

    /** "Messages" — the conversation list's title. */
    public val ListTitle: StringKey = StringKey("chat.list.title")

    /** "No conversations yet." */
    public val ListEmpty: StringKey = StringKey("chat.list.empty")

    /** "{count} unread" — a row's badge, spoken. */
    public val ListUnread: StringKey = StringKey("chat.list.unread")

    /** "You: {text}" — a row's preview of the viewer's own last line. */
    public val ListPreviewOwn: StringKey = StringKey("chat.list.preview_own")

    /** "Message deleted" — a withdrawn message (rows and quotes). */
    public val ListPreviewDeleted: StringKey = StringKey("chat.list.preview_deleted")

    /** "System message" — a system line nobody gave words to. */
    public val ListPreviewSystem: StringKey = StringKey("chat.list.preview_system")

    /** "Attachment" — a line with no drawable words. */
    public val ListPreviewAttachment: StringKey = StringKey("chat.list.preview_attachment")

    /** "Name unavailable" — where a name was promised and the people seam gave none. */
    public val PersonUnnamed: StringKey = StringKey("chat.person.unnamed")

    /** "The other person" — inside a sentence about someone the seam could not name. */
    public val PersonSomeone: StringKey = StringKey("chat.person.someone")

    /** "Loading messages…" */
    public val ThreadLoading: StringKey = StringKey("chat.thread.loading")

    /** "No messages yet. Say hello." */
    public val ThreadEmpty: StringKey = StringKey("chat.thread.empty")

    /** "Try again" — a thread that failed to load. */
    public val ThreadRetry: StringKey = StringKey("chat.thread.retry")

    /** "This is the beginning of the conversation." */
    public val ThreadBeginning: StringKey = StringKey("chat.thread.beginning")

    /** "Write a message…" */
    public val ComposerPlaceholder: StringKey = StringKey("chat.composer.placeholder")

    /** "Send" */
    public val ComposerSend: StringKey = StringKey("chat.composer.send")

    /** "Sending…" — a pending bubble, spoken. */
    public val ComposerSending: StringKey = StringKey("chat.composer.sending")

    /** "Online" */
    public val PresenceOnline: StringKey = StringKey("chat.presence.online")

    /** "Last seen {when}" */
    public val PresenceLastSeen: StringKey = StringKey("chat.presence.last_seen")

    /** "Offline" — presence not known. */
    public val PresenceUnknown: StringKey = StringKey("chat.presence.unknown")

    /** "Connecting…" */
    public val TransportConnecting: StringKey = StringKey("chat.transport.connecting")

    /** "Catching up…" */
    public val TransportCatchingUp: StringKey = StringKey("chat.transport.catching_up")

    /** "Reconnecting…" */
    public val TransportReconnecting: StringKey = StringKey("chat.transport.degraded.reconnecting")

    /** "Checking your session — live messages are waiting on the answer." */
    public val TransportRenewingCredential: StringKey = StringKey("chat.transport.degraded.renewing_credential")

    /** "Still reconnecting — showing messages from your last update." */
    public val TransportReconnectingLong: StringKey = StringKey("chat.transport.degraded.reconnecting_long")

    /** "Live messages stopped — sign in again to get them back." */
    public val TransportSignInRequired: StringKey = StringKey("chat.transport.degraded.sign_in_required")

    /** "Live messages are unavailable for this conversation." */
    public val TransportForbidden: StringKey = StringKey("chat.transport.degraded.forbidden")

    /** "You no longer have access to this conversation." */
    public val TransportRevoked: StringKey = StringKey("chat.transport.degraded.revoked")

    /** "Attached photo" — an image attachment's accessible name. */
    public val AttachmentImageAlt: StringKey = StringKey("chat.attachment.image_alt")
}

/**
 * Typed keys of copy that exists only on mobile (the web pair composes these screens differently).
 * They live under `chat.ui.*`.
 */
public object ChatUiStrings {
    /** "Back" — the thread's way back to the list. */
    public val Back: StringKey = StringKey("chat.ui.back")

    /** "You" — the author of a quoted own message. */
    public val You: StringKey = StringKey("chat.ui.you")

    /** "Today" — a day chip. */
    public val Today: StringKey = StringKey("chat.ui.day.today")

    /** "Yesterday" — a day chip. */
    public val Yesterday: StringKey = StringKey("chat.ui.day.yesterday")

    /** "{day} {month}" — a day chip in the current year. */
    public val DayMonth: StringKey = StringKey("chat.ui.day.date")

    /** "{day} {month} {year}" — a day chip in another year. */
    public val DayMonthYear: StringKey = StringKey("chat.ui.day.date_year")

    /** The month names as a day chip uses them (`chat.ui.month.1` … `chat.ui.month.12`; genitive in Russian). */
    public val Months: List<StringKey> = (1..12).map { StringKey("chat.ui.month.$it") }

    /** "at {time}" — a last-seen moment today. */
    public val WhenToday: StringKey = StringKey("chat.ui.when.today")

    /** "yesterday at {time}" — a last-seen moment yesterday. */
    public val WhenYesterday: StringKey = StringKey("chat.ui.when.yesterday")

    /** "typing…" — the other person in a direct conversation. */
    public val Typing: StringKey = StringKey("chat.ui.typing")

    /** "{name} is typing…" — someone in a group. */
    public val TypingNamed: StringKey = StringKey("chat.ui.typing.named")

    /** "edited" — beside the time of an edited message. */
    public val Edited: StringKey = StringKey("chat.ui.edited")

    /** "Sent" — the single tick, spoken. */
    public val StatusSent: StringKey = StringKey("chat.ui.status.sent")

    /** "Read" — the double tick, spoken. */
    public val StatusRead: StringKey = StringKey("chat.ui.status.read")

    /** "Not sent" — a refused pending bubble, spoken. */
    public val StatusFailed: StringKey = StringKey("chat.ui.status.failed")

    /** "Waiting to send" — a pending bubble whose send will be retried, spoken. */
    public val StatusWaiting: StringKey = StringKey("chat.ui.status.waiting")

    /** "Message actions" — the message menu's title. */
    public val MenuLabel: StringKey = StringKey("chat.ui.menu.label")

    /** "Reply" */
    public val MenuReply: StringKey = StringKey("chat.ui.menu.reply")

    /** "Copy" */
    public val MenuCopy: StringKey = StringKey("chat.ui.menu.copy")

    /** "Edit" */
    public val MenuEdit: StringKey = StringKey("chat.ui.menu.edit")

    /** "Delete" */
    public val MenuDelete: StringKey = StringKey("chat.ui.menu.delete")

    /** "Try again" — a refused send. */
    public val PendingRetry: StringKey = StringKey("chat.ui.pending.retry")

    /** "Delete" — drop a refused send. */
    public val PendingDiscard: StringKey = StringKey("chat.ui.pending.discard")

    /** "Cancel reply" */
    public val ReplyCancel: StringKey = StringKey("chat.ui.reply.cancel")

    /** "Editing" — the strip above the composer while an edit is in progress. */
    public val EditTitle: StringKey = StringKey("chat.ui.edit.title")

    /** "Cancel editing" */
    public val EditCancel: StringKey = StringKey("chat.ui.edit.cancel")

    /** "Save" — the send button while editing. */
    public val EditSave: StringKey = StringKey("chat.ui.edit.save")

    /** "Earlier message" — a quote whose message is not loaded yet. */
    public val QuoteEarlier: StringKey = StringKey("chat.ui.quote.earlier")

    /** "Go to the latest message" — the scroll-to-latest button. */
    public val Latest: StringKey = StringKey("chat.ui.latest")

    /** "Live messages aren't reaching this app yet." — never connected (no polling fallback exists). */
    public val TransportNeverConnected: StringKey = StringKey("chat.ui.transport.never_connected")

    /** "Conversation" — the header of a thread whose conversation is not known yet. */
    public val ThreadUnknownTitle: StringKey = StringKey("chat.ui.thread.unknown_title")

    /** "{count} / {max}" — the composer's counter near the limit. */
    public val BodyCounter: StringKey = StringKey("chat.ui.composer.length")

    /** Why a text over the limit is not sent; `{count}` characters of `{max}`. */
    public val BodyTooLong: StringKey = StringKey("chat.ui.composer.too_long")

    /** "Reconnect" — the action beside a degraded line. */
    public val Reconnect: StringKey = StringKey("chat.ui.reconnect")

    /** "Attach photos" — the composer's attach button. */
    public val Attach: StringKey = StringKey("chat.ui.attach")

    /** "Remove photo" — a staged picture's remove button. */
    public val AttachRemove: StringKey = StringKey("chat.ui.attach.remove")

    /** "Upload again" — a failed staged picture's retry. */
    public val AttachRetry: StringKey = StringKey("chat.ui.attach.retry")

    /** "Edit photo" — a staged picture's click action (opens the preview with crop and drawing). */
    public val AttachEdit: StringKey = StringKey("chat.ui.attach.edit")

    /** Why no more pictures can be attached to the message; `{count}` is how many one message takes. */
    public val AttachLimit: StringKey = StringKey("chat.ui.attach.limit")

    /** "Preparing photo…" — a staged picture before its bytes go. */
    public val AttachPreparing: StringKey = StringKey("chat.ui.attach.preparing")

    /** "Uploading, {percent}%" — a staged picture's progress. */
    public val AttachUploading: StringKey = StringKey("chat.ui.attach.uploading")

    /** "Ready to send" — a staged picture that is stored. */
    public val AttachReady: StringKey = StringKey("chat.ui.attach.ready")

    /** "Photo not uploaded" — a failed staged picture. */
    public val AttachFailed: StringKey = StringKey("chat.ui.attach.failed")

    /** "{index} of {count}" — the viewer's position. */
    public val ViewerPosition: StringKey = StringKey("chat.ui.viewer.position")

    /** "Close" — the viewer's back button. */
    public val ViewerClose: StringKey = StringKey("chat.ui.viewer.close")

    /** "Record a voice message" — the voice button. */
    public val VoiceRecord: StringKey = StringKey("chat.ui.voice.record")

    /** "Send voice message" — the voice button while recording, locked or holding a draft. */
    public val VoiceSend: StringKey = StringKey("chat.ui.voice.send")

    /** "Slide to cancel" — the hint while the button is held. */
    public val VoiceSlideToCancel: StringKey = StringKey("chat.ui.voice.slide_to_cancel")

    /** "Cancel" — discards a locked recording. */
    public val VoiceCancel: StringKey = StringKey("chat.ui.voice.cancel")

    /** "Slide up to record hands-free" — the lock badge. */
    public val VoiceLock: StringKey = StringKey("chat.ui.voice.lock")

    /** "Recording, {time}" — the recording pill, spoken. */
    public val VoiceRecording: StringKey = StringKey("chat.ui.voice.recording")

    /** "Hold to record" — after a press too short to be a message. */
    public val VoiceTooShort: StringKey = StringKey("chat.ui.voice.too_short")

    /** The explanation after the microphone was refused for good. */
    public val VoicePermission: StringKey = StringKey("chat.ui.voice.permission")

    /** "Open settings" — the action beside the permission explanation. */
    public val VoiceOpenSettings: StringKey = StringKey("chat.ui.voice.open_settings")

    /** The microphone could not be opened. */
    public val VoiceUnavailable: StringKey = StringKey("chat.ui.voice.unavailable")

    /** "Play voice message". */
    public val VoicePlay: StringKey = StringKey("chat.ui.voice.play")

    /** "Pause". */
    public val VoicePause: StringKey = StringKey("chat.ui.voice.pause")

    /** "Load again" — a voice message that failed to load. */
    public val VoiceRetry: StringKey = StringKey("chat.ui.voice.retry")

    /** "Could not load" — a voice message that failed to load. */
    public val VoiceFailed: StringKey = StringKey("chat.ui.voice.failed")

    /** A voice message in a format this device cannot play (the desktop and `.m4a`). */
    public val VoiceUnsupported: StringKey = StringKey("chat.ui.voice.unsupported")

    /** "Playback speed {speed}" — the speed button, spoken. */
    public val VoiceSpeed: StringKey = StringKey("chat.ui.voice.speed")

    /** "Delete recording" — discards the voice draft. */
    public val VoiceDiscardDraft: StringKey = StringKey("chat.ui.voice.discard")

    /** "Voice message" — a voice bubble, spoken. */
    public val VoiceMessage: StringKey = StringKey("chat.ui.voice.message")

    /** "Message hidden by a moderator" — a hidden message's placeholder (bubble and quote). */
    public val Hidden: StringKey = StringKey("chat.ui.hidden")

    /** "The room was closed" — the system line `chat.room.closed`. */
    public val SystemRoomClosed: StringKey = StringKey("chat.ui.system.room_closed")

    /** "The room was reopened" — the system line `chat.room.reopened`. */
    public val SystemRoomReopened: StringKey = StringKey("chat.ui.system.room_reopened")

    /** "A support agent joined" — the system line `chat.support.assigned`. */
    public val SystemSupportAssigned: StringKey = StringKey("chat.ui.system.support_assigned")

    /** "The request was resolved" — the system line `chat.support.resolved`. */
    public val SystemSupportResolved: StringKey = StringKey("chat.ui.system.support_resolved")

    /** "The request was reopened" — the system line `chat.support.reopened`. */
    public val SystemSupportReopened: StringKey = StringKey("chat.ui.system.support_reopened")

    /** "Someone left the conversation" — the system line `chat.participant.left`. */
    public val SystemParticipantLeft: StringKey = StringKey("chat.ui.system.participant_left")

    /** In the composer's place while the room is closed. */
    public val ReadOnlyClosed: StringKey = StringKey("chat.ui.read_only.closed")

    /** In the composer's place while the room lets the viewer read but not post. */
    public val ReadOnlyForbidden: StringKey = StringKey("chat.ui.read_only.forbidden")

    /** Under a send refused because the room is closed. */
    public val FailedRoomClosed: StringKey = StringKey("chat.ui.pending.room_closed")

    /** Under a send refused because the viewer may not post here. */
    public val FailedWriteForbidden: StringKey = StringKey("chat.ui.pending.write_forbidden")

    /** Under a send refused without a reason; it names none. */
    public val FailedRefused: StringKey = StringKey("chat.ui.pending.refused")

    /** Under a send refused for a reason nothing describes (a newer server's code, a recording that is gone). */
    public val FailedOther: StringKey = StringKey("chat.ui.pending.other")

    /** Under a send that failed for a reason that may pass and will be retried. */
    public val PendingWaiting: StringKey = StringKey("chat.ui.pending.waiting")

    /** "Photo" — the type of an attachment shown as a chip. */
    public val AttachmentPhoto: StringKey = StringKey("chat.ui.attachment.photo")

    /** "GIF" — the type of an attachment shown as a chip. */
    public val AttachmentGif: StringKey = StringKey("chat.ui.attachment.gif")

    /** "Video" — the type of an attachment shown as a chip. */
    public val AttachmentVideo: StringKey = StringKey("chat.ui.attachment.video")

    /** "File" — the type of an attachment shown as a chip. */
    public val AttachmentFile: StringKey = StringKey("chat.ui.attachment.file")

    /** "Location" — the type of an attachment shown as a chip. */
    public val AttachmentLocation: StringKey = StringKey("chat.ui.attachment.location")

    /** "Attachment unavailable" — for a file of any type that is gone or whose link the server withholds. */
    public val AttachmentUnavailable: StringKey = StringKey("chat.ui.attachment.unavailable")

    /** "Could not load" — in the place of a picture the server or the network did not give this time. */
    public val AttachmentFailed: StringKey = StringKey("chat.ui.attachment.failed")

    /** "Try again" — under [AttachmentFailed]. */
    public val AttachmentRetry: StringKey = StringKey("chat.ui.attachment.retry")

    /** The microphone was not allowed this time; the next press asks again. */
    public val VoiceNotAllowed: StringKey = StringKey("chat.ui.voice.not_allowed")

    /** The settings could not be opened from here (a browser): where to allow the microphone by hand. */
    public val VoiceSettingsByHand: StringKey = StringKey("chat.ui.voice.settings_by_hand")

    /** Under a voice message whose recording is no longer on this device. */
    public val FailedRecordingGone: StringKey = StringKey("chat.ui.pending.recording_gone")

    /** Under a voice message refused because of its recording's upload. */
    public val FailedRecording: StringKey = StringKey("chat.ui.pending.recording")

    /** Under what is left of a stored message this version could not read. */
    public val FailedUnreadable: StringKey = StringKey("chat.ui.pending.unreadable")

    /** Under a message whose pictures did not finish uploading before its screen or the app was closed. */
    public val FailedUpload: StringKey = StringKey("chat.ui.pending.upload_interrupted")

    /** "Choose again" — a refused send: its text back in the composer and another file. */
    public val PendingChooseAgain: StringKey = StringKey("chat.ui.pending.choose_again")

    /** "Upload again" — a refused voice message. */
    public val PendingUploadAgain: StringKey = StringKey("chat.ui.pending.upload_again")

    /** Under a send refused because of attachment {number}, counted from 1. */
    public val FailedAttachment: StringKey = StringKey("chat.ui.pending.attachment")

    /** Under a send refused because of an attachment the server did not say the number of. */
    public val FailedAnAttachment: StringKey = StringKey("chat.ui.pending.an_attachment")

    /** "Copy text" — a message not sent: keep its words before it is deleted. */
    public val PendingCopy: StringKey = StringKey("chat.ui.pending.copy")

    /** An edit refused without a reason; it names none. */
    public val EditRefused: StringKey = StringKey("chat.ui.edit.refused")

    /** A link named a message that could not be found. */
    public val MessageNotFound: StringKey = StringKey("chat.ui.message_not_found")

    /** "New message" — the people picker's title and the list's button that opens it. */
    public val PeopleTitle: StringKey = StringKey("chat.ui.people.title")

    /** "Search people" — the picker's field. */
    public val PeopleSearch: StringKey = StringKey("chat.ui.people.search")

    /** The directory has nobody to show before anything is typed. */
    public val PeopleEmpty: StringKey = StringKey("chat.ui.people.empty")

    /** Nobody matches what was typed. */
    public val PeopleNothingFound: StringKey = StringKey("chat.ui.people.nothing_found")

    /** The viewer may not look people up. */
    public val PeopleNoPermission: StringKey = StringKey("chat.ui.people.no_permission")

    /** "Opening the conversation…", spoken and under the indicator. */
    public val DirectOpening: StringKey = StringKey("chat.ui.direct.opening")

    /** The server refused to open a conversation with someone; it names no reason. */
    public val DirectRefused: StringKey = StringKey("chat.ui.direct.refused")

    /** The thread ended: the viewer left the conversation. */
    public val EndedLeft: StringKey = StringKey("chat.ui.ended.left")

    /** The thread ended: someone removed the viewer. */
    public val EndedRemoved: StringKey = StringKey("chat.ui.ended.removed")

    /** The thread ended for a reason this version does not name. */
    public val EndedOther: StringKey = StringKey("chat.ui.ended.other")
}

private val SHARED_EN: Map<String, String> = mapOf(
    "chat.nav.conversations" to "Messages",
    "chat.list.title" to "Messages",
    "chat.list.empty" to "No conversations yet.",
    "chat.list.unread" to "{count} unread",
    "chat.list.preview_own" to "You: {text}",
    "chat.list.preview_deleted" to "Message deleted",
    "chat.list.preview_system" to "System message",
    "chat.list.preview_attachment" to "Attachment",
    "chat.person.unnamed" to "Name unavailable",
    "chat.person.someone" to "The other person",
    "chat.thread.loading" to "Loading messages…",
    "chat.thread.empty" to "No messages yet. Say hello.",
    "chat.thread.retry" to "Try again",
    "chat.thread.beginning" to "This is the beginning of the conversation.",
    "chat.composer.placeholder" to "Write a message…",
    "chat.composer.send" to "Send",
    "chat.composer.sending" to "Sending…",
    "chat.presence.online" to "Online",
    "chat.presence.last_seen" to "Last seen {when}",
    "chat.presence.unknown" to "Offline",
    "chat.transport.connecting" to "Connecting…",
    "chat.transport.catching_up" to "Catching up…",
    "chat.transport.degraded.reconnecting" to "Reconnecting…",
    "chat.transport.degraded.renewing_credential" to "Checking your session — live messages are waiting on the answer.",
    "chat.transport.degraded.reconnecting_long" to "Still reconnecting — showing messages from your last update.",
    "chat.transport.degraded.sign_in_required" to "Live messages stopped — sign in again to get them back.",
    "chat.transport.degraded.forbidden" to "Live messages are unavailable for this conversation.",
    "chat.transport.degraded.revoked" to "You no longer have access to this conversation.",
    "chat.attachment.image_alt" to "Attached photo",
)

private val SHARED_RU: Map<String, String> = mapOf(
    "chat.nav.conversations" to "Сообщения",
    "chat.list.title" to "Сообщения",
    "chat.list.empty" to "Диалогов пока нет.",
    "chat.list.unread" to "Непрочитанных: {count}",
    "chat.list.preview_own" to "Вы: {text}",
    "chat.list.preview_deleted" to "Сообщение удалено",
    "chat.list.preview_system" to "Системное сообщение",
    "chat.list.preview_attachment" to "Вложение",
    "chat.person.unnamed" to "Имя недоступно",
    "chat.person.someone" to "Собеседник",
    "chat.thread.loading" to "Загрузка сообщений…",
    "chat.thread.empty" to "Сообщений пока нет. Напишите первым.",
    "chat.thread.retry" to "Повторить",
    "chat.thread.beginning" to "Это начало переписки.",
    "chat.composer.placeholder" to "Напишите сообщение…",
    "chat.composer.send" to "Отправить",
    "chat.composer.sending" to "Отправка…",
    "chat.presence.online" to "в сети",
    "chat.presence.last_seen" to "был(а) в сети {when}",
    "chat.presence.unknown" to "не в сети",
    "chat.transport.connecting" to "Подключаемся…",
    "chat.transport.catching_up" to "Догоняем…",
    "chat.transport.degraded.reconnecting" to "Переподключение…",
    "chat.transport.degraded.renewing_credential" to "Проверяем вашу сессию — живые сообщения ждут ответа.",
    "chat.transport.degraded.reconnecting_long" to "Всё ещё переподключаемся — показываем сообщения на момент последнего обновления.",
    "chat.transport.degraded.sign_in_required" to "Живые сообщения остановлены — войдите снова, чтобы их вернуть.",
    "chat.transport.degraded.forbidden" to "Живые сообщения недоступны в этом разговоре.",
    "chat.transport.degraded.revoked" to "У вас больше нет доступа к этому разговору.",
    "chat.attachment.image_alt" to "Прикреплённое фото",
)

private val MONTHS_EN = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
private val MONTHS_RU = listOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря")

private val MOBILE_EN: Map<String, String> = mapOf(
    "chat.ui.back" to "Back",
    "chat.ui.you" to "You",
    "chat.ui.day.today" to "Today",
    "chat.ui.day.yesterday" to "Yesterday",
    "chat.ui.day.date" to "{month} {day}",
    "chat.ui.day.date_year" to "{month} {day}, {year}",
    "chat.ui.when.today" to "at {time}",
    "chat.ui.when.yesterday" to "yesterday at {time}",
    "chat.ui.typing" to "typing…",
    "chat.ui.typing.named" to "{name} is typing…",
    "chat.ui.edited" to "edited",
    "chat.ui.status.sent" to "Sent",
    "chat.ui.status.read" to "Read",
    "chat.ui.status.failed" to "Not sent",
    "chat.ui.status.waiting" to "Waiting to send",
    "chat.ui.menu.label" to "Message actions",
    "chat.ui.menu.reply" to "Reply",
    "chat.ui.menu.copy" to "Copy",
    "chat.ui.menu.edit" to "Edit",
    "chat.ui.menu.delete" to "Delete",
    "chat.ui.pending.retry" to "Try again",
    "chat.ui.pending.discard" to "Delete",
    "chat.ui.reply.cancel" to "Cancel reply",
    "chat.ui.edit.title" to "Editing",
    "chat.ui.edit.cancel" to "Cancel editing",
    "chat.ui.edit.save" to "Save",
    "chat.ui.quote.earlier" to "Earlier message",
    "chat.ui.latest" to "Go to the latest message",
    "chat.ui.transport.never_connected" to "Live messages aren't reaching this app yet.",
    "chat.ui.reconnect" to "Reconnect",
    "chat.ui.thread.unknown_title" to "Conversation",
    "chat.ui.composer.length" to "{count} / {max}",
    "chat.ui.composer.too_long" to "Too long to send: {count} of {max} characters",
    "chat.ui.attach" to "Attach photos",
    "chat.ui.attach.remove" to "Remove photo",
    "chat.ui.attach.retry" to "Upload again",
    "chat.ui.attach.edit" to "Edit photo",
    "chat.ui.attach.limit" to "Photos in one message: {count} at most",
    "chat.ui.attach.preparing" to "Preparing photo…",
    "chat.ui.attach.uploading" to "Uploading, {percent}%",
    "chat.ui.attach.ready" to "Ready to send",
    "chat.ui.attach.failed" to "Photo not uploaded",
    "chat.ui.viewer.position" to "{index} of {count}",
    "chat.ui.viewer.close" to "Close",
    "chat.ui.voice.record" to "Record a voice message",
    "chat.ui.voice.send" to "Send voice message",
    "chat.ui.voice.slide_to_cancel" to "Slide to cancel",
    "chat.ui.voice.cancel" to "Cancel",
    "chat.ui.voice.lock" to "Slide up to record hands-free",
    "chat.ui.voice.recording" to "Recording, {time}",
    "chat.ui.voice.too_short" to "Hold to record",
    "chat.ui.voice.permission" to "Allow microphone access in Settings to record voice messages.",
    "chat.ui.voice.open_settings" to "Open settings",
    "chat.ui.voice.unavailable" to "The microphone is not available right now.",
    "chat.ui.voice.play" to "Play voice message",
    "chat.ui.voice.pause" to "Pause",
    "chat.ui.voice.retry" to "Load again",
    "chat.ui.voice.failed" to "Could not load",
    "chat.ui.voice.unsupported" to "This device cannot play this format",
    "chat.ui.voice.speed" to "Playback speed {speed}",
    "chat.ui.voice.discard" to "Delete recording",
    "chat.ui.voice.message" to "Voice message",
    "chat.ui.hidden" to "Message hidden by a moderator",
    "chat.ui.system.room_closed" to "The room was closed",
    "chat.ui.system.room_reopened" to "The room was reopened",
    "chat.ui.system.support_assigned" to "A support agent joined",
    "chat.ui.system.support_resolved" to "The request was resolved",
    "chat.ui.system.support_reopened" to "The request was reopened",
    "chat.ui.system.participant_left" to "Someone left the conversation",
    "chat.ui.read_only.closed" to "This topic is closed. You can read it, but nobody can write here.",
    "chat.ui.read_only.forbidden" to "You can read this conversation but cannot write in it.",
    "chat.ui.pending.room_closed" to "Not sent: the topic is closed.",
    "chat.ui.pending.write_forbidden" to "Not sent: you cannot write in this conversation.",
    "chat.ui.pending.refused" to "Not sent: the message was not accepted.",
    "chat.ui.pending.other" to "Not sent. Try again or delete the message.",
    "chat.ui.pending.waiting" to "Not sent yet. It will be retried.",
    "chat.ui.attachment.photo" to "Photo",
    "chat.ui.attachment.gif" to "GIF",
    "chat.ui.attachment.video" to "Video",
    "chat.ui.attachment.file" to "File",
    "chat.ui.attachment.location" to "Location",
    "chat.ui.attachment.unavailable" to "Attachment unavailable",
    "chat.ui.attachment.failed" to "Could not load",
    "chat.ui.attachment.retry" to "Try again",
    "chat.ui.pending.attachment" to "Not sent: attachment {number} can't be used any more. Upload the file again.",
    "chat.ui.pending.an_attachment" to "Not sent: an attachment can't be used any more. Upload the file again.",
    "chat.ui.pending.copy" to "Copy text",
    "chat.ui.pending.choose_again" to "Choose again",
    "chat.ui.pending.upload_again" to "Upload again",
    "chat.ui.pending.recording" to "Not sent: the recording has to be uploaded again.",
    "chat.ui.pending.recording_gone" to "Not sent: the recording is no longer on this device. Record it again.",
    "chat.ui.pending.unreadable" to "Not sent: the message could not be read after an update. Copy its text and send it again.",
    "chat.ui.pending.upload_interrupted" to "Not sent: the picture was not uploaded. Choose it again.",
    "chat.ui.voice.not_allowed" to "The microphone was not allowed. Press the button again to allow it.",
    "chat.ui.voice.settings_by_hand" to "The settings can't be opened from here. Allow the microphone for this site or app in the browser or system settings.",
    "chat.ui.edit.refused" to "Not saved: the change was not accepted.",
    "chat.ui.message_not_found" to "Message not found",
    "chat.ui.people.title" to "New message",
    "chat.ui.people.search" to "Search people",
    "chat.ui.people.empty" to "No people to show yet.",
    "chat.ui.people.nothing_found" to "Nobody found.",
    "chat.ui.people.no_permission" to "You can't look people up here.",
    "chat.ui.direct.opening" to "Opening the conversation…",
    "chat.ui.direct.refused" to "This conversation can't be started.",
    "chat.ui.ended.left" to "You left this conversation.",
    "chat.ui.ended.removed" to "You were removed from this conversation.",
    "chat.ui.ended.other" to "This conversation is no longer available to you.",
) + MONTHS_EN.mapIndexed { i, m -> "chat.ui.month.${i + 1}" to m }

private val MOBILE_RU: Map<String, String> = mapOf(
    "chat.ui.back" to "Назад",
    "chat.ui.you" to "Вы",
    "chat.ui.day.today" to "Сегодня",
    "chat.ui.day.yesterday" to "Вчера",
    "chat.ui.day.date" to "{day} {month}",
    "chat.ui.day.date_year" to "{day} {month} {year}",
    "chat.ui.when.today" to "в {time}",
    "chat.ui.when.yesterday" to "вчера в {time}",
    "chat.ui.typing" to "печатает…",
    "chat.ui.typing.named" to "{name} печатает…",
    "chat.ui.edited" to "изменено",
    "chat.ui.status.sent" to "Отправлено",
    "chat.ui.status.read" to "Прочитано",
    "chat.ui.status.failed" to "Не отправлено",
    "chat.ui.status.waiting" to "Ожидает отправки",
    "chat.ui.menu.label" to "Действия с сообщением",
    "chat.ui.menu.reply" to "Ответить",
    "chat.ui.menu.copy" to "Копировать",
    "chat.ui.menu.edit" to "Изменить",
    "chat.ui.menu.delete" to "Удалить",
    "chat.ui.pending.retry" to "Повторить",
    "chat.ui.pending.discard" to "Удалить",
    "chat.ui.reply.cancel" to "Отменить ответ",
    "chat.ui.edit.title" to "Редактирование",
    "chat.ui.edit.cancel" to "Отменить редактирование",
    "chat.ui.edit.save" to "Сохранить",
    "chat.ui.quote.earlier" to "Более раннее сообщение",
    "chat.ui.latest" to "К последнему сообщению",
    "chat.ui.transport.never_connected" to "Живые сообщения пока не доходят до приложения.",
    "chat.ui.reconnect" to "Переподключиться",
    "chat.ui.thread.unknown_title" to "Переписка",
    "chat.ui.composer.length" to "{count} / {max}",
    "chat.ui.composer.too_long" to "Сообщение слишком длинное: {count} из {max} символов",
    "chat.ui.attach" to "Прикрепить фото",
    "chat.ui.attach.remove" to "Убрать фото",
    "chat.ui.attach.retry" to "Загрузить снова",
    "chat.ui.attach.edit" to "Редактировать фото",
    "chat.ui.attach.limit" to "Фото в одном сообщении: не больше {count}",
    "chat.ui.attach.preparing" to "Готовим фото…",
    "chat.ui.attach.uploading" to "Загрузка, {percent}%",
    "chat.ui.attach.ready" to "Готово к отправке",
    "chat.ui.attach.failed" to "Фото не загрузилось",
    "chat.ui.viewer.position" to "{index} из {count}",
    "chat.ui.viewer.close" to "Закрыть",
    "chat.ui.voice.record" to "Записать голосовое сообщение",
    "chat.ui.voice.send" to "Отправить голосовое сообщение",
    "chat.ui.voice.slide_to_cancel" to "Сдвиньте для отмены",
    "chat.ui.voice.cancel" to "Отмена",
    "chat.ui.voice.lock" to "Сдвиньте вверх, чтобы не держать",
    "chat.ui.voice.recording" to "Идёт запись, {time}",
    "chat.ui.voice.too_short" to "Удерживайте, чтобы записать",
    "chat.ui.voice.permission" to "Чтобы записывать голосовые, разрешите доступ к микрофону в настройках.",
    "chat.ui.voice.open_settings" to "Открыть настройки",
    "chat.ui.voice.unavailable" to "Микрофон сейчас недоступен.",
    "chat.ui.voice.play" to "Воспроизвести голосовое сообщение",
    "chat.ui.voice.pause" to "Пауза",
    "chat.ui.voice.retry" to "Загрузить снова",
    "chat.ui.voice.failed" to "Не загрузилось",
    "chat.ui.voice.unsupported" to "Этот формат не воспроизводится на этом устройстве",
    "chat.ui.voice.speed" to "Скорость {speed}",
    "chat.ui.voice.discard" to "Удалить запись",
    "chat.ui.voice.message" to "Голосовое сообщение",
    "chat.ui.hidden" to "Сообщение скрыто модератором",
    "chat.ui.system.room_closed" to "Комната закрыта",
    "chat.ui.system.room_reopened" to "Комната снова открыта",
    "chat.ui.system.support_assigned" to "К диалогу подключился оператор",
    "chat.ui.system.support_resolved" to "Обращение решено",
    "chat.ui.system.support_reopened" to "Обращение открыто снова",
    "chat.ui.system.participant_left" to "Участник вышел из диалога",
    "chat.ui.read_only.closed" to "Тема закрыта. Её можно читать, но писать сюда нельзя.",
    "chat.ui.read_only.forbidden" to "Вы можете читать этот разговор, но не можете в нём писать.",
    "chat.ui.pending.room_closed" to "Не отправлено: тема закрыта.",
    "chat.ui.pending.write_forbidden" to "Не отправлено: вы не можете писать в этом разговоре.",
    "chat.ui.pending.refused" to "Не отправлено: сообщение не принято.",
    "chat.ui.pending.other" to "Не отправлено. Попробуйте ещё раз или удалите сообщение.",
    "chat.ui.pending.waiting" to "Пока не отправлено. Отправим ещё раз.",
    "chat.ui.attachment.photo" to "Фото",
    "chat.ui.attachment.gif" to "GIF",
    "chat.ui.attachment.video" to "Видео",
    "chat.ui.attachment.file" to "Файл",
    "chat.ui.attachment.location" to "Место на карте",
    "chat.ui.attachment.unavailable" to "Вложение недоступно",
    "chat.ui.attachment.failed" to "Не удалось загрузить",
    "chat.ui.attachment.retry" to "Повторить",
    "chat.ui.pending.attachment" to "Не отправлено: вложение {number} больше нельзя использовать. Загрузите файл ещё раз.",
    "chat.ui.pending.an_attachment" to "Не отправлено: вложение больше нельзя использовать. Загрузите файл ещё раз.",
    "chat.ui.pending.copy" to "Скопировать текст",
    "chat.ui.pending.choose_again" to "Выбрать заново",
    "chat.ui.pending.upload_again" to "Загрузить ещё раз",
    "chat.ui.pending.recording" to "Не отправлено: запись нужно загрузить ещё раз.",
    "chat.ui.pending.recording_gone" to "Не отправлено: записи больше нет на устройстве. Запишите её заново.",
    "chat.ui.pending.unreadable" to "Не отправлено: после обновления сообщение не удалось прочитать. Скопируйте текст и отправьте заново.",
    "chat.ui.pending.upload_interrupted" to "Не отправлено: картинка не загрузилась. Выберите её заново.",
    "chat.ui.voice.not_allowed" to "Доступ к микрофону не разрешён. Нажмите кнопку ещё раз, чтобы разрешить.",
    "chat.ui.voice.settings_by_hand" to "Открыть настройки отсюда нельзя. Разрешите микрофон для этого сайта или приложения в настройках браузера или системы.",
    "chat.ui.edit.refused" to "Не сохранено: изменение не принято.",
    "chat.ui.message_not_found" to "Сообщение не найдено",
    "chat.ui.people.title" to "Новое сообщение",
    "chat.ui.people.search" to "Поиск людей",
    "chat.ui.people.empty" to "Пока некого показать.",
    "chat.ui.people.nothing_found" to "Никого не нашли.",
    "chat.ui.people.no_permission" to "Здесь нельзя искать людей.",
    "chat.ui.direct.opening" to "Открываем разговор…",
    "chat.ui.direct.refused" to "Этот разговор нельзя начать.",
    "chat.ui.ended.left" to "Вы покинули этот разговор.",
    "chat.ui.ended.removed" to "Вас удалили из этого разговора.",
    "chat.ui.ended.other" to "Этот разговор вам больше недоступен.",
) + MONTHS_RU.mapIndexed { i, m -> "chat.ui.month.${i + 1}" to m }

/**
 * The voice scenario's prompt copy ([ChatVoicePermission]) under the permissions layer's key scheme
 * (`stapel.permissions.chat.voice.<step>.<part>`): titles and rationales of the ask and refusal steps;
 * the buttons fall back to the layer's microphone copy.
 */
private val PERMISSION_EN: Map<String, String> = mapOf(
    "stapel.permissions.chat.voice.ask.title" to "Record voice messages?",
    "stapel.permissions.chat.voice.ask.rationale" to "To record a voice message, allow the microphone. It is used only while you hold the button or record hands-free.",
    "stapel.permissions.chat.voice.denied_soft.title" to "The microphone is off",
    "stapel.permissions.chat.voice.denied_soft.rationale" to "To record voice messages, allow the microphone for this app in the system settings.",
)

private val PERMISSION_RU: Map<String, String> = mapOf(
    "stapel.permissions.chat.voice.ask.title" to "Записывать голосовые?",
    "stapel.permissions.chat.voice.ask.rationale" to "Чтобы записать голосовое сообщение, разрешите доступ к микрофону. Он работает, только пока вы держите кнопку или записываете без рук.",
    "stapel.permissions.chat.voice.denied_soft.title" to "Микрофон выключен",
    "stapel.permissions.chat.voice.denied_soft.rationale" to "Чтобы записывать голосовые, разрешите доступ к микрофону для этого приложения в настройках системы.",
)

/** The voice scenario's prompt keys this library overrides (en and ru), under `stapel.permissions.chat.voice.*`. */
public val ChatPermissionKeys: Set<String> get() = PERMISSION_EN.keys

/** Keys this library shares with the web pair (their names are the web pair's). */
public val ChatSharedKeys: Set<String> get() = SHARED_EN.keys

/** Keys this library has that the web pair does not (all under `chat.ui.*`). */
public val ChatUiMobileOnlyKeys: Set<String> get() = MOBILE_EN.keys

/**
 * This library's copy in English and Russian: the web pair's keys, the mobile-only ones and the voice
 * scenario's permission prompt ([ChatPermissionKeys]).
 */
public val ChatUiBundle: I18nBundle = I18nBundle(
    namespace = "chat",
    locales = mapOf("en" to { SHARED_EN + MOBILE_EN + PERMISSION_EN }, "ru" to { SHARED_RU + MOBILE_RU + PERMISSION_RU }),
)

/**
 * The error catalogs of this library: the English contract texts of the domain library
 * ([ChatErrorCatalog]) and the Russian texts ([ChatErrorTextsRu]).
 */
public fun chatErrorCatalogs(): List<ErrorCatalog> = listOf(ChatErrorCatalog, ChatErrorTextsRu)
