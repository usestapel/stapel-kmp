package stapel.chat.ui

import androidx.compose.runtime.Composable
import stapel.ui.stapelString

/** The system markers this module's own backend posts; an argument rides after a colon. */
private val KnownMarkers = mapOf(
    "chat.room.closed" to ChatUiStrings.SystemRoomClosed,
    "chat.room.reopened" to ChatUiStrings.SystemRoomReopened,
    "chat.support.assigned" to ChatUiStrings.SystemSupportAssigned,
    "chat.support.resolved" to ChatUiStrings.SystemSupportResolved,
    "chat.support.reopened" to ChatUiStrings.SystemSupportReopened,
    "chat.participant.left" to ChatUiStrings.SystemParticipantLeft,
)

/**
 * The words of a system line from its marker: the host's `systemText` slot first, then the copy for
 * the markers the chat backend posts, else the generic "System message".
 */
@Composable
internal fun systemLineText(marker: String): String {
    LocalChatThreadSlots.current.systemText?.invoke(marker)?.let { return it }
    val key = KnownMarkers[marker.substringBefore(':')]
    return stapelString(key ?: ChatStrings.ListPreviewSystem)
}
