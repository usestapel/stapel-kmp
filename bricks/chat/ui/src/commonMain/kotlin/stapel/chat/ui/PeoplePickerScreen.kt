package stapel.chat.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.distinctUntilChanged
import stapel.chat.api.error.ChatApiError
import stapel.chat.people.ChatContact
import stapel.chat.presentation.DirectOpenIntent
import stapel.chat.presentation.DirectOpenState
import stapel.chat.presentation.PeoplePickerIntent
import stapel.chat.presentation.PeoplePickerState
import stapel.chat.presentation.isDirectRefusal
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.StapelAvatar
import stapel.ui.StapelBanner
import stapel.ui.StapelIconIds
import stapel.ui.StapelListItem
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.StapelTone
import stapel.ui.TrackedAction
import stapel.ui.skin.AvatarSize
import stapel.ui.skin.IconButtonSpec
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.skin.LocalStapelTopChromeInset
import stapel.ui.skin.TextFieldKind
import stapel.ui.stapelString

/**
 * The people picker: a search field over the people of the app's directory, each opening the direct
 * conversation with them. It says when nobody is there, nobody matches, the lookup failed (with a retry)
 * or is not allowed. A person who cannot be written to is told in one neutral line above the people: the
 * server gives no reason, so none is shown. Stateless over [PeoplePickerState].
 *
 * @param onBack back to the conversation list; null draws no back button.
 */
@Composable
public fun PeoplePickerScreen(
    state: PeoplePickerState,
    onIntent: (PeoplePickerIntent) -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val query = rememberTextFieldState(state.query)
    val latest by rememberUpdatedState(onIntent)
    val known by rememberUpdatedState(state.query)
    LaunchedEffect(query) {
        // The field restores its own text; a presenter that starts afresh is told what it says.
        snapshotFlow { query.text.toString() }.collect { if (it != known) latest(PeoplePickerIntent.QueryChanged(it)) }
    }
    val title = stapelString(ChatUiStrings.PeopleTitle)
    StapelPage(
        modifier = modifier.testTag(ChatTestTags.PEOPLE),
        title = title,
        navigation = onBack?.let { IconButtonSpec(StapelIconIds.ArrowBack, stapelString(ChatUiStrings.Back), it, event = ChatUiEvents.PeopleClosed) },
        scrollable = false,
        edgeToEdge = true,
    ) {
        val gutter = Modifier.padding(horizontal = StapelTheme.layout.pageGutter)
        Column(Modifier.fillMaxSize().padding(top = LocalStapelTopChromeInset.current)) {
            if (!state.noPermission) {
                StapelTextField(
                    query, stapelString(ChatUiStrings.PeopleSearch),
                    modifier = gutter.fillMaxWidth().padding(vertical = StapelTheme.spacing.s2),
                    kind = TextFieldKind.Search,
                    testTag = ChatTestTags.PEOPLE_SEARCH,
                )
            }
            state.openError?.let { OpenError(it, gutter.fillMaxWidth().padding(bottom = StapelTheme.spacing.s2)) }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val centered = Modifier.fillMaxSize().then(gutter)
                val failed = state.error
                when {
                    state.noPermission -> Box(centered, contentAlignment = Alignment.Center) { EmptyState(stapelString(ChatUiStrings.PeopleNoPermission), icon = StapelIconIds.Lock) }
                    state.people.isNotEmpty() -> People(state, onIntent)
                    state.loading -> Box(centered, contentAlignment = Alignment.Center) { StapelProgress() }
                    failed != null -> Box(centered) { ErrorState(failed, retry = retry(onIntent), testTag = ChatTestTags.PEOPLE_ERROR) }
                    else -> Box(centered, contentAlignment = Alignment.Center) {
                        EmptyState(stapelString(if (state.query.isBlank()) ChatUiStrings.PeopleEmpty else ChatUiStrings.PeopleNothingFound), icon = StapelIconIds.Users)
                    }
                }
            }
        }
    }
}

private fun retry(onIntent: (PeoplePickerIntent) -> Unit) = TrackedAction({ onIntent(PeoplePickerIntent.Retry) }, ChatUiEvents.PeopleRetried)

@Composable
private fun People(state: PeoplePickerState, onIntent: (PeoplePickerIntent) -> Unit) {
    val listState = rememberLazyListState()
    val more by rememberUpdatedState(state.hasMore && !state.loadingMore && !state.loading && state.error == null)
    LaunchedEffect(listState, state.people.size) {
        snapshotFlow { more && (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= listState.layoutInfo.totalItemsCount - 4 }
            .distinctUntilChanged()
            .collect { near -> if (near) onIntent(PeoplePickerIntent.LoadMore) }
    }
    LazyColumn(
        Modifier.fillMaxSize().testTag(ChatTestTags.PEOPLE_ROWS),
        state = listState,
        contentPadding = PaddingValues(bottom = LocalStapelBottomChromeInset.current),
    ) {
        items(state.people, key = { it.userId }) { person -> PersonRow(person, state.opening) { onIntent(PeoplePickerIntent.Pick(person.userId)) } }
        val failed = state.error
        if (failed != null) {
            item(key = "\u0000error") {
                ErrorState(failed, Modifier.padding(horizontal = StapelTheme.layout.pageGutter), retry = retry(onIntent), testTag = ChatTestTags.PEOPLE_ERROR)
            }
        } else if (state.loadingMore) {
            item(key = "\u0000more") {
                Box(Modifier.fillMaxWidth().padding(StapelTheme.spacing.s2), contentAlignment = Alignment.Center) { StapelProgress() }
            }
        }
    }
}

@Composable
private fun PersonRow(person: ChatContact, opening: String?, onClick: () -> Unit) {
    val name = person.name.ifBlank { stapelString(ChatStrings.PersonUnnamed) }
    StapelListItem(
        headline = name,
        supporting = person.subtitle?.takeIf { it.isNotBlank() },
        leading = { StapelAvatar(contentDescription = name, image = person.avatar, size = AvatarSize.Medium) },
        trailing = if (opening == person.userId) ({ StapelProgress(label = stapelString(ChatUiStrings.DirectOpening)) }) else null,
        onClick = onClick,
        enabled = opening == null || opening == person.userId,
        headlineMaxLines = 1,
        supportingMaxLines = 1,
        testTag = ChatTestTags.person(person.userId),
        event = ChatUiEvents.PersonChosen,
    )
}

/** Why a conversation did not open: the neutral line for a refusal, the error's own text for anything else. */
@Composable
private fun OpenError(error: ChatApiError, modifier: Modifier = Modifier, retry: TrackedAction? = null) {
    if (isDirectRefusal(error)) {
        StapelBanner(StapelTone.Neutral, stapelString(ChatUiStrings.DirectRefused), modifier, testTag = ChatTestTags.DIRECT_REFUSED)
    } else {
        ErrorState(error, modifier, retry = retry, testTag = ChatTestTags.DIRECT_ERROR)
    }
}

/**
 * Shown while the direct conversation with a person is being opened from a link to them, and when it did
 * not open: the neutral line for a refusal, else the error with a retry where one can help. Stateless
 * over [DirectOpenState].
 *
 * @param onBack back to the conversation list; null draws no back button.
 */
@Composable
public fun DirectOpenScreen(
    state: DirectOpenState,
    onIntent: (DirectOpenIntent) -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    StapelPage(
        modifier = modifier.testTag(ChatTestTags.DIRECT),
        title = LocalChatPeople.current.person(state.userId)?.name ?: stapelString(ChatStrings.ListTitle),
        navigation = onBack?.let { IconButtonSpec(StapelIconIds.ArrowBack, stapelString(ChatUiStrings.Back), it, event = ChatUiEvents.ThreadClosed) },
        scrollable = false,
    ) {
        val error = state.error
        Box(Modifier.fillMaxSize(), contentAlignment = if (error == null) Alignment.Center else Alignment.TopCenter) {
            if (error == null) {
                StapelProgress(label = stapelString(ChatUiStrings.DirectOpening))
            } else {
                val again = TrackedAction({ onIntent(DirectOpenIntent.Retry) }, ChatUiEvents.DirectRetried)
                OpenError(error, Modifier.fillMaxWidth(), again.takeIf { state.canRetry })
            }
        }
    }
}
