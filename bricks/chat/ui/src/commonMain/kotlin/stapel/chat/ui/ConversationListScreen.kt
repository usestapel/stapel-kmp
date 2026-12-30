package stapel.chat.ui

import stapel.chat.api.model.LastMessageResponseKind
import stapel.ui.skin.LocalStapelTopChromeInset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.LastMessageResponsePreviewReason
import stapel.chat.presentation.ConversationListIntent
import stapel.chat.presentation.ConversationListState
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.StapelAvatar
import stapel.ui.StapelIconIds
import stapel.ui.StapelListItem
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelTone
import stapel.ui.TrackedAction
import stapel.ui.TopBarBehavior
import stapel.ui.skin.AvatarSize
import stapel.ui.skin.BadgeSpec
import stapel.ui.skin.IconButtonSpec
import stapel.ui.skin.ListItemAccessory
import stapel.ui.skin.ListItemValue
import stapel.ui.skin.PullToRefreshSpec
import stapel.ui.stapelCollapsingBar
import stapel.ui.stapelPageBarInset
import stapel.ui.stapelString

/**
 * The conversation list: a row per conversation (avatar, title, last line, time, unread badge), newest
 * activity first, with pull to refresh and the degradation line when live updates are not working (the
 * list never polls). Where the server has direct conversations and the app a people directory
 * ([LocalChatPeopleDirectory]), the top bar offers "New message". The top bar hides as the list scrolls. Stateless over [ConversationListState].
 *
 * @param selected the conversation open beside the list (two panes), highlighted; null on a phone.
 */
@Composable
public fun ConversationListScreen(
    state: ConversationListState,
    onIntent: (ConversationListIntent) -> Unit,
    modifier: Modifier = Modifier,
    selected: String? = null,
) {
    val listState = rememberLazyListState()
    val more by rememberUpdatedState(state.hasMore && !state.loadingMore)
    // The end of the held rows is near: ask for the next page (once per change of what is held).
    LaunchedEffect(listState, state.conversations.size) {
        snapshotFlow { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= listState.layoutInfo.totalItemsCount - 4 }
            .distinctUntilChanged()
            .collect { near -> if (near && more) onIntent(ConversationListIntent.LoadMore) }
    }
    StapelPage(
        modifier = modifier.testTag(ChatTestTags.LIST),
        title = stapelString(ChatStrings.ListTitle),
        scrollable = false,
        edgeToEdge = true,
        topBarBehavior = TopBarBehavior.HideOnScroll,
        actions = if (state.canStartDirect && LocalChatPeopleDirectory.current != null) {
            listOf(
                IconButtonSpec(
                    StapelIconIds.Pencil, stapelString(ChatUiStrings.PeopleTitle), { onIntent(ConversationListIntent.ChoosePerson) },
                    testTag = ChatTestTags.NEW_MESSAGE, event = ChatUiEvents.PeopleOpened,
                ),
            )
        } else {
            emptyList()
        },
        refresh = PullToRefreshSpec(
            false, { onIntent(ConversationListIntent.Refresh) }, stapelString(stapel.i18n.CoreUiStrings.Refresh),
            event = ChatUiEvents.ConversationsRefreshed.with("via" to "pull"),
        ),
    ) {
        val empty = state.conversations.isEmpty()
        // The hiding bar (or floating chrome) lies over the content: the arms without the list start under it.
        val topRoom = stapelPageBarInset() + LocalStapelTopChromeInset.current
        val underBar = Modifier.padding(top = topRoom)
        when {
            empty && state.loading -> Box(Modifier.fillMaxSize().then(underBar), contentAlignment = Alignment.Center) { StapelProgress() }
            empty && state.error != null -> Box(Modifier.fillMaxSize().then(underBar).padding(horizontal = stapel.ui.StapelTheme.layout.pageGutter)) {
                ErrorState(
                    state.error!!,
                    retry = TrackedAction({ onIntent(ConversationListIntent.Refresh) }, ChatUiEvents.ConversationsRefreshed.with("via" to "retry")),
                )
            }
            empty -> Box(Modifier.fillMaxSize().then(underBar), contentAlignment = Alignment.Center) { EmptyState(stapelString(ChatStrings.ListEmpty)) }
            else -> LazyColumn(
                Modifier
                    .fillMaxSize()
                    .stapelCollapsingBar({ listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }) { listState.scrollBy(it) }
                    .testTag(ChatTestTags.LIST_ROWS),
                state = listState,
                contentPadding = PaddingValues(top = topRoom, bottom = LocalStapelBottomChromeInset.current),
            ) {
                item(key = "degraded") {
                    DegradationLine(null, state.realtime, "list") {
                        onIntent(ConversationListIntent.Reconnect)
                    }
                }
                items(state.conversations, key = { it.id }) { row ->
                    ConversationRow(row, state.viewer, row.id == selected) { onIntent(ConversationListIntent.Open(row.id)) }
                }
            }
        }
    }
}

/** Between the parts of a row's spoken name. */
private const val SPOKEN_SEPARATOR = ", "

@Composable
private fun ConversationRow(conversation: ConversationResponse, viewer: String?, selected: Boolean, onClick: () -> Unit) {
    val clock = LocalChatClock.current
    val title = conversationTitle(conversation, viewer)
    val last = conversation.lastMessage
    val preview = last?.let {
        val text = when {
            it.kind == LastMessageResponseKind.System -> it.bodyPreview?.takeIf(String::isNotBlank) ?: stapelString(ChatStrings.ListPreviewSystem)
            it.previewReason == LastMessageResponsePreviewReason.Hidden -> stapelString(ChatUiStrings.Hidden)
            it.previewReason == LastMessageResponsePreviewReason.Deleted -> stapelString(ChatStrings.ListPreviewDeleted)
            !it.bodyPreview.isNullOrBlank() -> it.bodyPreview!!
            else -> stapelString(ChatStrings.ListPreviewAttachment)
        }
        if (viewer != null && it.senderId == viewer && it.kind != LastMessageResponseKind.System) stapelString(ChatStrings.ListPreviewOwn, "text" to text) else text
    }
    val at = last?.createdAt ?: conversation.updatedAt
    val today = clock.now?.let { dayOf(it, clock.zone) }
    val time = if (today != null && dayOf(at, clock.zone) == today) timeOfDay(at, clock.zone) else dayLabel(dayOf(at, clock.zone), clock)
    val unread = conversation.unreadCount
    val spoken = listOfNotNull(title, preview, if (unread > 0) stapelString(ChatStrings.ListUnread, "count" to unread) else null, time)
        .filter { it.isNotBlank() }.joinToString(SPOKEN_SEPARATOR)
    StapelListItem(
        headline = title,
        // The row's whole name: a screen reader says it in place of the texts, and nothing in the row has one of its own.
        modifier = Modifier.semantics { contentDescription = spoken },
        supporting = preview,
        leading = { Box(Modifier.clearAndSetSemantics {}) { StapelAvatar(conversationAvatar(conversation, viewer, AvatarSize.Large)) } },
        value = ListItemValue(time),
        accessory = if (unread > 0) {
            ListItemAccessory.Badge(BadgeSpec(count = unread, tone = StapelTone.Info))
        } else {
            null
        },
        onClick = onClick,
        event = ChatUiEvents.ConversationOpened.with("kind" to conversation.kind.wire),
        selected = selected,
        headlineMaxLines = 1,
        supportingMaxLines = 1,
        testTag = ChatTestTags.row(conversation.id),
    )
}
