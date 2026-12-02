package stapel.chat.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import stapel.chat.api.model.ConversationResponse
import stapel.chat.presentation.ConversationListIntent
import stapel.chat.presentation.ConversationListState
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.StapelListItem
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelTone
import stapel.ui.TopBarBehavior
import stapel.ui.avatarInitials
import stapel.ui.skin.AvatarSize
import stapel.ui.skin.AvatarSpec
import stapel.ui.skin.BadgeSpec
import stapel.ui.skin.ListItemAccessory
import stapel.ui.skin.ListItemMedia
import stapel.ui.skin.ListItemValue
import stapel.ui.skin.PullToRefreshSpec
import stapel.ui.stapelCollapsingBar
import stapel.ui.stapelPageBarInset
import stapel.ui.stapelString

/**
 * The conversation list: a row per conversation (avatar, title, last line, time, unread badge), newest
 * activity first, with pull to refresh and the degradation line when live updates are not working (the
 * list never polls). The top bar hides as the list scrolls. Stateless over [ConversationListState].
 */
@Composable
public fun ConversationListScreen(state: ConversationListState, onIntent: (ConversationListIntent) -> Unit, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    StapelPage(
        modifier = modifier,
        title = stapelString(ChatStrings.ListTitle),
        scrollable = false,
        edgeToEdge = true,
        topBarBehavior = TopBarBehavior.HideOnScroll,
        refresh = PullToRefreshSpec(false, { onIntent(ConversationListIntent.Refresh) }, stapelString(stapel.i18n.CoreUiStrings.Refresh)),
    ) {
        val empty = state.conversations.isEmpty()
        // The hiding bar lies over the content: the arms without the list start under it.
        val underBar = Modifier.padding(top = stapelPageBarInset())
        when {
            empty && state.loading -> Box(Modifier.fillMaxSize().then(underBar), contentAlignment = Alignment.Center) { StapelProgress() }
            empty && state.error != null -> Box(Modifier.fillMaxSize().then(underBar).padding(horizontal = stapel.ui.StapelTheme.layout.pageGutter)) {
                ErrorState(state.error!!, onRetry = { onIntent(ConversationListIntent.Refresh) })
            }
            empty -> Box(Modifier.fillMaxSize().then(underBar), contentAlignment = Alignment.Center) { EmptyState(stapelString(ChatStrings.ListEmpty)) }
            else -> LazyColumn(
                Modifier
                    .fillMaxSize()
                    .stapelCollapsingBar({ listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }) { listState.scrollBy(it) }
                    .testTag(ChatTestTags.LIST),
                state = listState,
                contentPadding = PaddingValues(top = stapelPageBarInset(), bottom = LocalStapelBottomChromeInset.current),
            ) {
                item(key = "degraded") {
                    DegradationLine(null, state.realtime) {
                        onIntent(ConversationListIntent.Reconnect)
                    }
                }
                items(state.conversations, key = { it.id }) { row -> ConversationRow(row, state.viewer) { onIntent(ConversationListIntent.Open(row.id)) } }
            }
        }
    }
}

@Composable
private fun ConversationRow(conversation: ConversationResponse, viewer: String?, onClick: () -> Unit) {
    val clock = LocalChatClock.current
    val people = LocalChatPeople.current
    val title = conversationTitle(conversation, viewer)
    val peer = conversation.counterpart(viewer)?.let { people.person(it.userId) }
    val last = conversation.lastMessage
    val preview = last?.let {
        val text = when {
            it.kind == "system" -> stapelString(ChatStrings.ListPreviewSystem)
            !it.bodyPreview.isNullOrBlank() -> it.bodyPreview!!
            else -> stapelString(ChatStrings.ListPreviewAttachment)
        }
        if (viewer != null && it.senderId == viewer && it.kind != "system") stapelString(ChatStrings.ListPreviewOwn, "text" to text) else text
    }
    val at = last?.createdAt ?: conversation.updatedAt
    val today = clock.now?.let { dayOf(it, clock.zone) }
    val time = if (today != null && dayOf(at, clock.zone) == today) timeOfDay(at, clock.zone) else dayLabel(dayOf(at, clock.zone), clock)
    val unread = conversation.unreadCount
    StapelListItem(
        headline = title,
        supporting = preview,
        media = ListItemMedia.Avatar(avatarOf(conversation, peer, title)),
        value = ListItemValue(time),
        accessory = if (unread > 0) {
            ListItemAccessory.Badge(BadgeSpec(count = unread, contentDescription = stapelString(ChatStrings.ListUnread, "count" to unread), tone = StapelTone.Info))
        } else {
            null
        },
        onClick = onClick,
        headlineMaxLines = 1,
        supportingMaxLines = 1,
        testTag = ChatTestTags.row(conversation.id),
    )
}

/** The row's avatar: the counterpart's picture or initials, the room title's initials, or the person glyph when nobody is named. */
@Composable
private fun avatarOf(conversation: ConversationResponse, peer: ChatPerson?, title: String): AvatarSpec {
    val named = conversation.title?.isNotBlank() == true || peer != null
    return AvatarSpec(
        initials = if (named) avatarInitials(peer?.name ?: title) else null,
        contentDescription = title,
        size = AvatarSize.Large,
        icon = stapel.ui.StapelIconIds.User,
        image = peer?.avatar?.url?.takeIf { it.isNotBlank() },
    )
}
