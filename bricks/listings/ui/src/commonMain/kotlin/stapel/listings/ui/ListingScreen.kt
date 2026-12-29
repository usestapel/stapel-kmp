package stapel.listings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiStrings
import stapel.i18n.StringKey
import stapel.listings.model.Listing
import stapel.listings.model.ListingAbsence
import stapel.listings.model.ListingParameter
import stapel.listings.model.ParameterValue
import stapel.listings.presentation.ListingIntent
import stapel.listings.presentation.ListingState
import stapel.listings.ui.internal.Heart
import stapel.listings.ui.internal.WithGallery
import stapel.listings.ui.internal.day
import stapel.listings.ui.internal.line
import stapel.listings.ui.internal.listingsImages
import stapel.listings.ui.internal.money
import stapel.listings.ui.internal.words
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.PaneMeasure
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelChip
import stapel.ui.StapelDivider
import stapel.ui.StapelIconIds
import stapel.ui.StapelListStatus
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.StapelTone
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ListStatusKind
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.skin.PullToRefreshSpec
import stapel.ui.stapelString

/** From this width the photos and what is said about the listing stand side by side. */
private val SideBySide = 840.dp
private val SideWidth = 340.dp

/** Above this text size the ways to reach the seller stand under each other. */
private const val STACKED_FROM = 1.3f

/**
 * One listing (`listings.detail`): its photos, price, parameters and text with the host's blocks between them, or
 * why there is none.
 *
 * On a narrow screen the ways to reach the seller are a bar that stays at the bottom, above the system bars
 * ([insets]) and above the host's floating chrome ([LocalStapelBottomChromeInset]).
 *
 * @param insets what the window takes from the page.
 * @param measure how wide the page may grow.
 */
@Composable
public fun ListingScreen(
    state: ListingState,
    onIntent: (ListingIntent) -> Unit,
    slots: ListingSlots,
    modifier: Modifier = Modifier,
    insets: WindowInsets = WindowInsets.safeDrawing,
    measure: PaneMeasure = PaneMeasure.Wide,
) {
    val listing = state.listing
    val images = listingsImages()
    WithGallery(listing?.photos.orEmpty().mapNotNull(images::image)) { gallery ->
        BoxWithConstraints(modifier) {
            val wide = maxWidth >= SideBySide
            val contact = if (listing != null && listing.status.onBoard) slots.contact?.actions(listing).orEmpty() else emptyList()
            val bar = contact.isNotEmpty() && !wide
            val chrome = LocalStapelBottomChromeInset.current
            // The bar takes the room of the chrome under it, so the page does not take it again.
            CompositionLocalProvider(LocalStapelBottomChromeInset provides if (bar) 0.dp else chrome) {
                StapelPage(
                    Modifier.testTag(ListingsTestTags.DETAIL),
                    measure = measure,
                    insets = insets,
                    refresh = if (listing == null) null else PullToRefreshSpec(
                        state.refreshing, { onIntent(ListingIntent.Refresh) }, stapelString(CoreUiStrings.Refresh),
                        event = ListingsUiEvents.Refreshed.with("screen" to "detail"),
                    ),
                    bottomBar = if (!bar) null else {
                        {
                            Column(Modifier.fillMaxWidth().background(StapelTheme.colors.surface).padding(bottom = chrome)) {
                                StapelDivider()
                                Contact(contact, Modifier.padding(horizontal = StapelTheme.layout.pageGutter, vertical = StapelTheme.spacing.s2))
                            }
                        }
                    },
                ) {
                    if (listing == null) Nothing(state, onIntent) else {
                        Held(state, onIntent)
                        if (wide) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s6)) {
                                Block(Modifier.weight(1f)) {
                                    gallery()
                                    Parameters(listing)
                                    Description(listing)
                                }
                                Block(Modifier.width(SideWidth)) {
                                    Summary(state, listing, onIntent, slots)
                                    if (contact.isNotEmpty()) Contact(contact)
                                    slots.seller?.Content(listing)
                                }
                            }
                        } else {
                            gallery()
                            Summary(state, listing, onIntent, slots)
                            slots.seller?.Content(listing)
                            Parameters(listing)
                            Description(listing)
                        }
                        slots.similar?.let { similar ->
                            Section(ListingsStrings.Similar) { similar.Content(listing) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Block(modifier: Modifier, content: @Composable () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s4)) { content() }
}

@Composable
internal fun Section(title: StringKey, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        StapelText(stapelString(title), style = StapelTheme.type.title)
        content()
    }
}

/** No listing on screen: it is being read, could not be read, or is not there. */
@Composable
internal fun Nothing(state: ListingState, onIntent: (ListingIntent) -> Unit) {
    val absence = state.absence
    val error = state.error
    when {
        absence != null -> EmptyState(
            stapelString(
                when (absence) {
                    ListingAbsence.Removed -> ListingsStrings.Removed
                    ListingAbsence.Withdrawn -> ListingsStrings.Withdrawn
                    ListingAbsence.Unknown -> ListingsStrings.NotFound
                },
            ),
            Modifier.fillMaxWidth(),
            icon = StapelIconIds.Info,
            testTag = ListingsTestTags.ABSENT,
        )
        error != null -> ErrorState(
            error,
            Modifier.fillMaxWidth(),
            retry = TrackedAction({ onIntent(ListingIntent.Refresh) }, retried("first")),
            testTag = ListingsTestTags.ERROR,
        )
        else -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { StapelProgress(label = stapelString(ListingsStrings.Loading)) }
    }
}

private fun retried(part: String) = ListingsUiEvents.LoadRetried.with("screen" to "detail", "part" to part)

/** What there is to say about the listing on screen: it could not be read again, a heart was undone, it is off the board. */
@Composable
internal fun Held(state: ListingState, onIntent: (ListingIntent) -> Unit) {
    if (state.error != null && !state.refreshing) {
        StapelListStatus(
            ListStatusKind.Stale,
            stapelString(CoreUiStrings.ShowingSavedData),
            actionLabel = stapelString(CoreUiStrings.Retry),
            onAction = { onIntent(ListingIntent.Refresh) },
            event = retried("refresh"),
            testTag = ListingsTestTags.STALE,
        )
    }
    val status = state.listing?.status ?: return
    if (!status.onBoard) {
        StapelBanner(
            StapelTone.Warning,
            stapelString(ListingsStrings.Withdrawn),
            Modifier.fillMaxWidth(),
            title = ListingsStrings.status(status)?.let { stapelString(it) },
            testTag = ListingsTestTags.STATUS,
        )
    }
}

/** The path, the title, the price with the heart, and the facts beside them. */
@Composable
private fun Summary(state: ListingState, listing: Listing, onIntent: (ListingIntent) -> Unit, slots: ListingSlots) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        listing.categoryId?.let { id -> slots.trail?.trail(id) }?.let { Trail(it, slots.onCategory) }
        StapelScreenTitle(listing.title ?: stapelString(ListingsStrings.Untitled))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val price = listing.price
            StapelText(
                price?.let(::money) ?: stapelString(ListingsStrings.NoPrice),
                Modifier.weight(1f).testTag(ListingsTestTags.PRICE),
                style = if (price != null) StapelTheme.type.heading else StapelTheme.type.title,
                color = if (price != null) StapelTheme.colors.text else StapelTheme.colors.textMuted,
            )
            Heart(listing.id, state.favourite, { onIntent(ListingIntent.ToggleFavourite) }, ListingsTestTags.HEART)
        }
        // Beside the heart it is about: at the top of the page nobody would see it.
        state.favouriteError?.let { error ->
            ErrorState(error, Modifier.fillMaxWidth(), onDismiss = { onIntent(ListingIntent.DismissFavouriteError) }, testTag = ListingsTestTags.FAVOURITE_ERROR)
        }
        if (!listing.inStock) StapelText(stapelString(ListingsStrings.OutOfStock), style = StapelTheme.type.label)
        val facts = listOfNotNull(
            listing.place,
            listing.publishedAt?.let { stapelString(ListingsStrings.PublishedAt, "date" to day(it)) },
            listing.expiresAt?.takeIf { listing.status.onBoard }?.let { stapelString(ListingsStrings.ExpiresAt, "date" to day(it)) },
            "${stapelString(ListingsStrings.Views)}: ${listing.viewCount}",
        )
        for (fact in facts) StapelText(fact, style = StapelTheme.type.bodySmall, color = StapelTheme.colors.textMuted)
        if (listing.status.onBoard && (slots.onShare != null || slots.onReport != null)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
                slots.onShare?.let { share ->
                    StapelButton(
                        stapelString(ListingsStrings.Share), { share(listing) }, variant = ButtonVariant.Secondary,
                        testTag = ListingsTestTags.SHARE, event = ListingsUiEvents.Shared.with("id" to listing.id.toString()),
                    )
                }
                slots.onReport?.let { report ->
                    StapelButton(
                        stapelString(ListingsStrings.Report), { report(listing) }, variant = ButtonVariant.Text,
                        testTag = ListingsTestTags.REPORT, event = ListingsUiEvents.Reported.with("id" to listing.id.toString()),
                    )
                }
            }
        }
    }
}

@Composable
private fun Trail(trail: List<ListingCrumb>, onCategory: ((ListingCrumb) -> Unit)?) {
    if (trail.isEmpty()) return
    if (onCategory == null) {
        StapelText(trail.joinToString(" / ") { it.name }, style = StapelTheme.type.bodySmall, color = StapelTheme.colors.textMuted)
        return
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
        for (crumb in trail) {
            StapelChip(
                crumb.name,
                onClick = { onCategory(crumb) },
                testTag = ListingsTestTags.crumb(crumb.id),
                event = ListingsUiEvents.CategoryOpened.with("id" to crumb.id),
            )
        }
    }
}

/** The host's buttons, sharing the width; under each other where the text is large. */
@Composable
internal fun Contact(actions: List<ButtonSpec>, modifier: Modifier = Modifier, narrowest: Dp = 0.dp) {
    val gap = StapelTheme.spacing.s2
    BoxWithConstraints(modifier.fillMaxWidth().testTag(ListingsTestTags.CONTACT)) {
        val each = (maxWidth - gap * (actions.size - 1)) / actions.size.coerceAtLeast(1)
        if (actions.size > 1 && LocalDensity.current.fontScale <= STACKED_FROM && each >= narrowest) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                for (action in actions) Action(action, Modifier.weight(1f))
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                for (action in actions) Action(action, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Action(spec: ButtonSpec, modifier: Modifier) = with(spec) {
    StapelButton(label, onClick, modifier, variant, size, enabled, loading, gatedReason, leadingIcon, fillWidth = true, testTag, event)
}

@Composable
internal fun Description(listing: Listing) {
    val text = listing.description ?: return
    Section(ListingsStrings.Description) { StapelText(text, Modifier.fillMaxWidth()) }
}

@Composable
private fun Parameters(listing: Listing) {
    if (listing.parameters.isEmpty()) return
    Section(ListingsStrings.Parameters) { Parameters(listing.parameters) }
}

@Composable
internal fun Parameters(parameters: List<ListingParameter>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        for (parameter in parameters) Parameter(parameter)
    }
}

@Composable
private fun Parameter(parameter: ListingParameter) {
    val name = parameter.name?.let { words(it) }
    val tag = Modifier.fillMaxWidth().testTag(ListingsTestTags.parameter(parameter.slug))
    when (val value = parameter.value) {
        ParameterValue.Heading -> if (name != null) StapelText(name, tag, style = StapelTheme.type.label)
        is ParameterValue.Group -> Column(tag, verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            if (name != null) StapelText(name, style = StapelTheme.type.label)
            value.rows.forEachIndexed { index, row ->
                if (index > 0) StapelDivider()
                Parameters(row)
            }
        }
        else -> Row(tag, horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            if (name != null) StapelText(name, Modifier.weight(1f), color = StapelTheme.colors.textMuted)
            Row(Modifier.weight(1f), Arrangement.spacedBy(StapelTheme.spacing.s2), Alignment.CenterVertically) {
                (value as? ParameterValue.Colour)?.hex?.let { Swatch(it) }
                StapelText(line(value).orEmpty(), color = if (value == ParameterValue.Withheld) StapelTheme.colors.textMuted else StapelTheme.colors.text)
            }
        }
    }
}

/** The very shade the seller named. */
@Composable
private fun Swatch(hex: String) {
    @Suppress("StapelRawColor") // the colour is the content here, not a role
    val colour = Color(0xFF000000 or hex.removePrefix("#").toLong(16))
    Box(Modifier.size(16.dp).clip(CircleShape).background(colour).border(1.dp, StapelTheme.colors.textMuted, CircleShape))
}
