package stapel.listings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiStrings
import stapel.listings.model.ListingCard
import stapel.listings.presentation.FavouritesIntent
import stapel.listings.presentation.FavouritesState
import stapel.listings.ui.internal.PagedGrid
import stapel.mvi.paging.AppendStatus
import stapel.result.state.Resource
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.PaneMeasure
import stapel.ui.StapelIconIds
import stapel.ui.StapelListStatus
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelPullToRefresh
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelSizeClass
import stapel.ui.StapelTheme
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ListStatusKind
import stapel.ui.stapelString

/** Two columns on the narrowest phone. */
private val PhoneCell = 150.dp
private val WideCell = 208.dp

/**
 * The listings the reader saved (`listings.favorites`): a grid of cards, each taken out by its heart.
 *
 * @param onOpen opens a listing.
 * @param onSignIn opens the app's sign-in for a reader without an account; null offers none.
 * @param measure how wide the page may grow.
 */
@Composable
public fun FavouritesScreen(
    state: FavouritesState,
    onIntent: (FavouritesIntent) -> Unit,
    onOpen: (ListingCard) -> Unit,
    onSignIn: (() -> Unit)?,
    modifier: Modifier = Modifier,
    measure: PaneMeasure = PaneMeasure.Wide,
) {
    StapelPage(modifier.testTag(ListingsTestTags.FAVOURITES), measure = measure, scrollable = false) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            StapelScreenTitle(stapelString(ListingsStrings.Favourites))
            state.favouriteError?.let { error ->
                ErrorState(error, Modifier.fillMaxWidth(), onDismiss = { onIntent(FavouritesIntent.DismissFavouriteError) }, testTag = ListingsTestTags.FAVOURITE_ERROR)
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                val content = state.rows.content
                when {
                    state.signInRequired -> SignIn(onSignIn)
                    content is Resource.Failed -> ErrorState(
                        content.error,
                        Modifier.fillMaxWidth(),
                        retry = TrackedAction({ onIntent(FavouritesIntent.Retry) }, retried("first")),
                        testTag = ListingsTestTags.ERROR,
                    )
                    state.empty -> EmptyState(
                        stapelString(ListingsStrings.FavouritesEmpty),
                        Modifier.fillMaxWidth(),
                        description = stapelString(ListingsStrings.FavouritesEmptyHint),
                        testTag = ListingsTestTags.EMPTY,
                    )
                    content is Resource.Ready && (content.data.isNotEmpty() || state.rows.append is AppendStatus.Failed) -> Rows(state, content, onIntent, onOpen)
                    else -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { StapelProgress(label = stapelString(CoreUiStrings.Loading)) }
                }
            }
        }
    }
}

private fun retried(part: String) = ListingsUiEvents.LoadRetried.with("screen" to "favorites", "part" to part)

@Composable
private fun SignIn(onSignIn: (() -> Unit)?) {
    EmptyState(
        stapelString(ListingsStrings.Favourites),
        Modifier.fillMaxWidth(),
        description = stapelString(ListingsStrings.FavouritesSignInHint),
        icon = StapelIconIds.LogIn,
        action = onSignIn?.let { ButtonSpec(stapelString(ListingsStrings.SignIn), it, event = ListingsUiEvents.SignInOpened) },
        testTag = ListingsTestTags.SIGN_IN,
    )
}

@Composable
private fun Rows(
    state: FavouritesState,
    content: Resource.Ready<List<ListingCard>>,
    onIntent: (FavouritesIntent) -> Unit,
    onOpen: (ListingCard) -> Unit,
) {
    val refreshing = content.freshness.refreshing
    StapelPullToRefresh(
        refreshing = refreshing,
        onRefresh = { onIntent(FavouritesIntent.Refresh) },
        modifier = Modifier.fillMaxSize(),
        event = ListingsUiEvents.Refreshed.with("screen" to "favorites"),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            if (content.freshness.refreshError != null && !refreshing) {
                StapelListStatus(
                    ListStatusKind.Stale,
                    stapelString(CoreUiStrings.ShowingSavedData),
                    actionLabel = stapelString(CoreUiStrings.Retry),
                    onAction = { onIntent(FavouritesIntent.Retry) },
                    event = retried("refresh"),
                    testTag = ListingsTestTags.STALE,
                )
            }
            PagedGrid.Foundation.Grid(
                items = content.data,
                key = { it.id },
                minCell = if (StapelTheme.layout.sizeClass == StapelSizeClass.Phone) PhoneCell else WideCell,
                canLoadMore = state.rows.canLoadMore,
                onLoadMore = { onIntent(FavouritesIntent.LoadMore) },
                modifier = Modifier.fillMaxWidth().weight(1f).testTag(ListingsTestTags.GRID),
                footer = { Append(state.rows.append, onIntent) },
            ) { card ->
                ListingCardView(card, saved = true, onFavourite = { onIntent(FavouritesIntent.Remove(card.id)) }, onOpen = { onOpen(card) })
            }
        }
    }
}

/** The row after the last card. */
@Composable
private fun Append(append: AppendStatus, onIntent: (FavouritesIntent) -> Unit) {
    when (append) {
        AppendStatus.Idle -> Unit
        AppendStatus.Loading -> StapelListStatus(ListStatusKind.Appending, stapelString(CoreUiStrings.LoadingMore), testTag = ListingsTestTags.APPEND)
        AppendStatus.EndReached -> StapelListStatus(ListStatusKind.End, stapelString(CoreUiStrings.EndOfList), testTag = ListingsTestTags.APPEND)
        is AppendStatus.Failed -> StapelListStatus(
            ListStatusKind.AppendFailed,
            stapelString(CoreUiStrings.LoadMoreFailed),
            actionLabel = stapelString(CoreUiStrings.Retry),
            onAction = { onIntent(FavouritesIntent.Retry) },
            event = retried("next"),
            testTag = ListingsTestTags.APPEND,
        )
    }
}
