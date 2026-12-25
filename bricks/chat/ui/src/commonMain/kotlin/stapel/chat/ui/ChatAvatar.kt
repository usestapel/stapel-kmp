package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import stapel.chat.api.model.ConversationResponse
import stapel.image.Fit
import stapel.image.requestFor
import stapel.ui.StapelIconIds
import stapel.ui.avatarInitials
import stapel.ui.skin.AvatarSize
import stapel.ui.skin.AvatarSpec

/**
 * A conversation's avatar, as rows and the thread header draw it. The fallback ladder: the
 * counterpart's picture from [ChatPeople] (the ladder variant for [size], as `StapelAvatar` requests
 * it), else initials of a known name or of the room's title, else the person glyph. An id is never
 * shown: an unknown person has no initials, only the glyph. With [roomGlyph] (the header of a conversation
 * that is not direct) it is the room's glyph, never a person.
 */
@Composable
internal fun conversationAvatar(
    conversation: ConversationResponse?,
    viewer: String?,
    size: AvatarSize,
    testTag: String? = null,
    roomGlyph: Boolean = false,
): AvatarSpec {
    val title = conversationTitle(conversation, viewer)
    if (roomGlyph) return AvatarSpec(initials = null, contentDescription = title, size = size, icon = StapelIconIds.Users, testTag = testTag)
    val peer = conversation?.counterpart(viewer)?.let { LocalChatPeople.current.person(it.userId) }
    val named = conversation?.title?.isNotBlank() == true || peer != null
    val density = LocalDensity.current.density
    val side = size.dp.toFloat()
    return AvatarSpec(
        initials = if (named) avatarInitials(peer?.name ?: title) else null,
        contentDescription = title,
        size = size,
        icon = StapelIconIds.User,
        image = peer?.avatar?.requestFor(side, side, density, Fit.Cover)?.url?.takeIf { it.isNotBlank() },
        testTag = testTag,
    )
}
