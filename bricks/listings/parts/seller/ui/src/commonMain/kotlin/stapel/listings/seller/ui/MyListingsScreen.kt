package stapel.listings.seller.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiStrings
import stapel.i18n.StringKey
import stapel.listings.model.ListingStatus
import stapel.listings.seller.ModerationState
import stapel.listings.seller.MyListing
import stapel.listings.seller.MyListingsTab
import stapel.listings.seller.presentation.MyListingsIntent
import stapel.listings.seller.presentation.MyListingsState
import stapel.listings.ui.ListingsLook
import stapel.listings.ui.ListingsStrings
import stapel.listings.seller.ui.internal.RowGrid
import stapel.mvi.paging.AppendStatus
import stapel.result.state.Resource
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.PaneMeasure
import stapel.ui.StapelAsyncImage
import stapel.ui.StapelDialog
import stapel.ui.StapelIconIds
import stapel.ui.StapelListStatus
import stapel.ui.StapelOverflowMenu
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelPullToRefresh
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelSurface
import stapel.ui.StapelTabs
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ListStatusKind
import stapel.ui.skin.MenuItemSpec
import stapel.ui.skin.SurfaceTone
import stapel.ui.stapelString

/** One row a column on a phone, two and more in a wide window. */
private val RowCell = 320.dp
private val Thumb = 72.dp

/** Left free of the row's text for the menu that lies over it. */
private val MenuRoom = 40.dp

/**
 * The seller's own listings (`listings.mine`): a tab per state with how many it holds, and for each listing what
 * may be done to it now. Nothing is drawn as done before the server said so.
 *
 * @param onOpen opens the listing's page.
 * @param onEdit opens the listing in the form.
 * @param onCompose opens the form for a new listing; null offers none.
 * @param onSignIn opens the app's sign-in for a reader without an account; null offers none.
 * @param measure how wide the page may grow.
 */
@Composable
public fun MyListingsScreen(
    state: MyListingsState,
    onIntent: (MyListingsIntent) -> Unit,
    onOpen: (MyListing) -> Unit,
    onEdit: (MyListing) -> Unit,
    onCompose: (() -> Unit)?,
    onSignIn: (() -> Unit)?,
    modifier: Modifier = Modifier,
    measure: PaneMeasure = PaneMeasure.Wide,
) {
    StapelPage(modifier.testTag(SellerTestTags.MINE), measure = measure, scrollable = false) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            StapelScreenTitle(stapelString(SellerStrings.MineTitle))
            if (state.signInRequired) {
                EmptyState(
                    stapelString(SellerStrings.MineTitle),
                    Modifier.fillMaxWidth(),
                    description = stapelString(SellerStrings.MineSignIn),
                    icon = StapelIconIds.LogIn,
                    action = onSignIn?.let { ButtonSpec(stapelString(ListingsStrings.SignIn), it, event = SellerUiEvents.SignInOpened.with("screen" to "mine")) },
                    testTag = SellerTestTags.MINE_SIGN_IN,
                )
                return@Column
            }
            Tabs(state, onIntent)
            if (state.countersFailed) {
                StapelListStatus(
                    ListStatusKind.Stale,
                    stapelString(SellerStrings.CountersFailed),
                    actionLabel = stapelString(CoreUiStrings.Retry),
                    onAction = { onIntent(MyListingsIntent.Retry) },
                    event = retried("counters"),
                    testTag = SellerTestTags.COUNTERS_ERROR,
                )
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                val content = state.rows.content
                when {
                    content is Resource.Failed -> ErrorState(
                        content.error,
                        Modifier.fillMaxWidth(),
                        retry = TrackedAction({ onIntent(MyListingsIntent.Retry) }, retried("first")),
                        testTag = SellerTestTags.MINE_ERROR,
                    )
                    state.rows.isEmpty && state.rows.append !is AppendStatus.Failed -> EmptyState(
                        stapelString(emptyText(state.tab)),
                        Modifier.fillMaxWidth(),
                        action = onCompose?.takeIf { state.tab != MyListingsTab.Removed }
                            ?.let { ButtonSpec(stapelString(SellerStrings.NavCompose), it, leadingIcon = StapelIconIds.Plus, event = action(null, "compose")) },
                        testTag = SellerTestTags.MINE_EMPTY,
                    )
                    content is Resource.Ready -> Rows(state, content, onIntent, onOpen, onEdit)
                    else -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { StapelProgress(label = stapelString(CoreUiStrings.Loading)) }
                }
            }
        }
    }
    state.deleting?.let { listing ->
        fun answered(answer: String) = SellerUiEvents.MineDeleteAnswered.with("id" to listing.id.toString(), "answer" to answer)
        StapelDialog(
            onDismiss = { onIntent(MyListingsIntent.CancelDelete) },
            title = stapelString(SellerStrings.DeleteTitle),
            testTag = SellerTestTags.DELETE_DIALOG,
            actions = listOf(
                ButtonSpec(stapelString(CoreUiStrings.Cancel), { onIntent(MyListingsIntent.CancelDelete) }, ButtonVariant.Text, event = answered("cancel")),
                ButtonSpec(stapelString(SellerStrings.MineDelete), { onIntent(MyListingsIntent.ConfirmDelete) }, testTag = SellerTestTags.DELETE_CONFIRM, event = answered("confirm")),
            ),
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
                StapelText(listing.title ?: stapelString(ListingsStrings.Untitled), style = StapelTheme.type.label)
                StapelText(stapelString(SellerStrings.DeleteBody))
            }
        }
    }
}

private fun retried(part: String) = SellerUiEvents.LoadRetried.with("screen" to "mine", "part" to part)

private fun action(id: Int?, action: String) = SellerUiEvents.MineAction.with("id" to id?.toString().orEmpty(), "action" to action)

private fun tabName(tab: MyListingsTab): StringKey = when (tab) {
    MyListingsTab.Active -> SellerStrings.TabActive
    MyListingsTab.Drafts -> SellerStrings.TabDrafts
    MyListingsTab.Archived -> SellerStrings.TabArchived
    MyListingsTab.Removed -> SellerStrings.TabRemoved
}

private fun emptyText(tab: MyListingsTab): StringKey = when (tab) {
    MyListingsTab.Active -> SellerStrings.EmptyActive
    MyListingsTab.Drafts -> SellerStrings.EmptyDrafts
    MyListingsTab.Archived -> SellerStrings.EmptyArchived
    MyListingsTab.Removed -> SellerStrings.EmptyRemoved
}

@Composable
private fun Tabs(state: MyListingsState, onIntent: (MyListingsIntent) -> Unit) {
    val tabs = MyListingsTab.entries.filter { it != MyListingsTab.Removed || state.removedShown }
    StapelTabs(
        tabs.map { tab -> listOfNotNull(stapelString(tabName(tab)), state.count(tab)?.toString()).joinToString(" ") },
        selectedIndex = tabs.indexOf(state.tab).coerceAtLeast(0),
        onSelect = { index -> tabs.getOrNull(index)?.let { onIntent(MyListingsIntent.Select(it)) } },
        modifier = Modifier.fillMaxWidth(),
        testTag = SellerTestTags.TABS,
        scrollable = true,
        event = SellerUiEvents.MineTabOpened,
    )
}

@Composable
private fun Rows(
    state: MyListingsState,
    content: Resource.Ready<List<MyListing>>,
    onIntent: (MyListingsIntent) -> Unit,
    onOpen: (MyListing) -> Unit,
    onEdit: (MyListing) -> Unit,
) {
    StapelPullToRefresh(
        refreshing = content.freshness.refreshing,
        onRefresh = { onIntent(MyListingsIntent.Refresh) },
        modifier = Modifier.fillMaxSize(),
        event = SellerUiEvents.Refreshed,
    ) {
        RowGrid(
            rows = content.data,
            minCell = RowCell,
            canLoadMore = state.rows.canLoadMore,
            onLoadMore = { onIntent(MyListingsIntent.LoadMore) },
            modifier = Modifier.fillMaxSize().testTag(SellerTestTags.ROWS),
            footer = { Append(state.rows.append, onIntent) },
        ) { listing -> ListingRow(listing, state, onIntent, onOpen, onEdit) }
    }
}

@Composable
private fun Append(append: AppendStatus, onIntent: (MyListingsIntent) -> Unit) {
    when (append) {
        AppendStatus.Idle, AppendStatus.EndReached -> Unit
        AppendStatus.Loading -> StapelListStatus(ListStatusKind.Appending, stapelString(CoreUiStrings.LoadingMore), testTag = SellerTestTags.MINE_APPEND)
        is AppendStatus.Failed -> StapelListStatus(
            ListStatusKind.AppendFailed,
            stapelString(CoreUiStrings.LoadMoreFailed),
            actionLabel = stapelString(CoreUiStrings.Retry),
            onAction = { onIntent(MyListingsIntent.Retry) },
            event = retried("next"),
            testTag = SellerTestTags.MINE_APPEND,
        )
    }
}

/**
 * The moves of [moves] a seller is offered, the ways off the board last. Taking down and archiving both end in the archive,
 * and only what was taken down comes back without a new review: while it can be taken down, that is the one offered.
 */
internal fun offered(moves: List<ListingStatus>): List<ListingStatus> = moves.filterNot { it == ListingStatus.Archived && ListingStatus.Paused in moves }.sortedBy(ORDER::indexOf)

private val ORDER = listOf(ListingStatus.Published, ListingStatus.Pending, ListingStatus.Draft, ListingStatus.Paused, ListingStatus.Sold, ListingStatus.Archived)

/** What moving a listing to [to] is called. */
private fun moveName(to: ListingStatus): StringKey? = when (to) {
    ListingStatus.Paused -> SellerStrings.MoveTakeDown
    ListingStatus.Published, ListingStatus.Pending -> SellerStrings.MovePublish
    ListingStatus.Sold -> SellerStrings.MoveSold
    ListingStatus.Archived -> SellerStrings.MoveArchive
    ListingStatus.Draft -> SellerStrings.MoveDraft
    ListingStatus.Expired, ListingStatus.Rejected, ListingStatus.Blocked, ListingStatus.Other -> null
}

/** What a moderator's word adds to the status, if anything. */
private fun moderationNote(listing: MyListing): StringKey? = when {
    listing.liveUnderReview -> SellerStrings.LiveUnderReview
    listing.moderation == ModerationState.Rejected && listing.status != ListingStatus.Rejected -> SellerStrings.ModerationRejected
    listing.moderation == ModerationState.NeedsReview -> SellerStrings.ModerationNeedsReview
    listing.moderation == ModerationState.Pending && listing.status != ListingStatus.Pending -> SellerStrings.ModerationPending
    else -> null
}

@Composable
private fun ListingRow(
    listing: MyListing,
    state: MyListingsState,
    onIntent: (MyListingsIntent) -> Unit,
    onOpen: (MyListing) -> Unit,
    onEdit: (MyListing) -> Unit,
) {
    val title = listing.title ?: stapelString(ListingsStrings.Untitled)
    val id = listing.id
    val viewable = listing.status == ListingStatus.Published || listing.status == ListingStatus.Pending
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
        // The menu lies over the row, not in it: a button inside a button cannot be reached apart.
        Box(Modifier.fillMaxWidth()) {
            StapelSurface(
                Modifier.fillMaxWidth(),
                tone = SurfaceTone.Raised,
                bordered = true,
                // A draft opens where it is written; a listing on the board opens its page; a blocked one opens nothing.
                onClick = { if (viewable) onOpen(listing) else if (listing.status != ListingStatus.Blocked) onEdit(listing) },
                testTag = SellerTestTags.row(id),
                event = action(id, if (viewable) "view" else "edit"),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(StapelTheme.spacing.s2).padding(end = MenuRoom),
                    horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2),
                    verticalAlignment = Alignment.Top,
                ) {
                    val photo = listing.photo?.let(ListingsLook.images()::image)
                    Box(Modifier.size(Thumb).clip(StapelTheme.shapes.sm).background(StapelTheme.colors.surfaceSunken)) {
                        if (photo != null) StapelAsyncImage(photo, contentDescription = null, modifier = Modifier.fillMaxSize(), aspectRatio = 1f)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
                        StapelText(title, style = StapelTheme.type.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val price = listing.price
                        if (price != null) StapelText(ListingsLook.price(price), style = StapelTheme.type.body)
                        else StapelText(stapelString(ListingsStrings.NoPrice), style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted)
                        // A moderator's word says the status and more, where there is one.
                        val status = moderationNote(listing) ?: ListingsStrings.status(listing.status)
                        if (status != null) StapelText(stapelString(status), style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted)
                    }
                }
            }
            Box(Modifier.align(Alignment.TopEnd).padding(StapelTheme.spacing.s1)) {
                if (id in state.busy) {
                    StapelProgress(modifier = Modifier.padding(StapelTheme.spacing.s2).size(24.dp))
                } else {
                    StapelOverflowMenu(
                        buildList {
                            if (viewable) add(MenuItemSpec(stapelString(SellerStrings.MineView), { onOpen(listing) }, event = action(id, "view")))
                            if (listing.status != ListingStatus.Blocked) {
                                add(MenuItemSpec(stapelString(SellerStrings.MineEdit), { onEdit(listing) }, icon = StapelIconIds.Pencil, event = action(id, "edit")))
                            }
                            for (to in offered(listing.moves)) {
                                val name = moveName(to) ?: continue
                                add(MenuItemSpec(stapelString(name), { onIntent(MyListingsIntent.Move(id, to)) }, event = action(id, to.name.lowercase())))
                            }
                            if (listing.deletable) {
                                add(
                                    MenuItemSpec(
                                        stapelString(SellerStrings.MineDelete), { onIntent(MyListingsIntent.AskDelete(listing)) },
                                        icon = StapelIconIds.Delete, destructive = true, event = action(id, "delete"),
                                    ),
                                )
                            }
                        },
                        label = stapelString(SellerStrings.MineActions, "title" to title),
                        buttonTestTag = SellerTestTags.rowMenu(id),
                    )
                }
            }
        }
        state.errors[id]?.let { error ->
            ErrorState(error, Modifier.fillMaxWidth(), onDismiss = { onIntent(MyListingsIntent.DismissError(id)) }, testTag = SellerTestTags.rowError(id))
        }
    }
}
