package stapel.listings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import stapel.image.Fit
import stapel.listings.model.ListingCard
import stapel.listings.ui.internal.Heart
import stapel.listings.ui.internal.NoPhoto
import stapel.listings.ui.internal.PHOTO_ASPECT
import stapel.listings.ui.internal.day
import stapel.listings.ui.internal.listingsImages
import stapel.listings.ui.internal.money
import stapel.listings.ui.internal.shortDay
import stapel.ui.StapelAsyncImage
import stapel.ui.StapelProgress
import stapel.ui.StapelSurface
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.skin.ProgressKind
import stapel.ui.skin.SkeletonShape
import stapel.ui.skin.SurfaceTone
import stapel.ui.stapelString

/**
 * The card of a listing, as wide as it is given: the first photo with the heart over it, the price, the title,
 * the place and the date. One that is not on the board says so.
 *
 * @param saved whether the heart is full; `HeartsState.saved` or [ListingHearts.saved] know.
 * @param onFavourite the heart was pressed; null draws none.
 * @param onOpen opens the listing; null draws a card that is not a button.
 * @param even the card is as tall as every other even card of its width: the title keeps the room of two lines, the
 *   place and a short date ("today", "4 March") take one line each. For rows of cards; [ListingCardPlaceholder] is as tall.
 */
@Composable
public fun ListingCardView(
    card: ListingCard,
    saved: Boolean,
    onFavourite: (() -> Unit)?,
    onOpen: (() -> Unit)?,
    modifier: Modifier = Modifier,
    even: Boolean = false,
) {
    val photo = card.photo?.let(listingsImages()::image)
    // The heart lies over the card, not in it: a button inside a button cannot be reached apart.
    Box(modifier.fillMaxWidth()) {
        StapelSurface(
            Modifier.fillMaxWidth(),
            tone = SurfaceTone.Raised,
            bordered = true,
            onClick = onOpen,
            testTag = ListingsTestTags.card(card.id),
            event = ListingsUiEvents.CardOpened.with("id" to card.id.toString()),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth()) {
                    if (photo != null) StapelAsyncImage(photo, contentDescription = null, modifier = Modifier.fillMaxWidth(), fit = Fit.Cover, aspectRatio = PHOTO_ASPECT)
                    else NoPhoto(Modifier.fillMaxWidth().aspectRatio(PHOTO_ASPECT))
                    val status = ListingsStrings.status(card.status)
                    if (!card.status.onBoard && status != null) Status(stapelString(status), Modifier.align(Alignment.BottomStart))
                }
                Column(Modifier.fillMaxWidth().padding(StapelTheme.spacing.s2), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
                    val type = StapelTheme.type
                    val price = card.price
                    Box(if (even) Modifier.lines(1, type.title) else Modifier, contentAlignment = Alignment.CenterStart) {
                        if (price != null) StapelText(money(price), style = type.title, maxLines = if (even) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                        else StapelText(
                            stapelString(ListingsStrings.NoPrice), style = type.label, color = StapelTheme.colors.textMuted,
                            maxLines = if (even) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    StapelText(
                        card.title ?: stapelString(ListingsStrings.Untitled), if (even) Modifier.lines(2, type.body) else Modifier,
                        style = type.body, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (even) {
                        for (line in listOf(card.place, card.date?.let { shortDay(it) })) {
                            StapelText(
                                line.orEmpty(), Modifier.lines(1, type.caption),
                                style = type.caption, color = StapelTheme.colors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        for (line in listOfNotNull(card.place, card.date?.let { day(it) })) {
                            StapelText(line, style = type.caption, color = StapelTheme.colors.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (onFavourite != null) Heart(card.id, saved, onFavourite, ListingsTestTags.heart(card.id), Modifier.align(Alignment.TopEnd))
    }
}

/** The place of an even [ListingCardView] that is being read, exactly as tall as the card will be. */
@Composable
public fun ListingCardPlaceholder(modifier: Modifier = Modifier) {
    val type = StapelTheme.type
    StapelSurface(modifier.fillMaxWidth(), tone = SurfaceTone.Raised, bordered = true) {
        Column(Modifier.fillMaxWidth()) {
            StapelProgress(ProgressKind.Skeleton, Modifier.fillMaxWidth().aspectRatio(PHOTO_ASPECT), skeleton = SkeletonShape.Block)
            Column(Modifier.fillMaxWidth().padding(StapelTheme.spacing.s2), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
                Bone(type.title, 1, 0.5f)
                Bone(type.body, 2, 0.9f)
                Bone(type.caption, 1, 0.6f)
                Bone(type.caption, 1, 0.4f)
            }
        }
    }
}

/** The place of a text of [count] lines in [style], exactly as tall as the text will be. */
@Composable
internal fun Bone(style: TextStyle, count: Int, share: Float) {
    val line = with(LocalDensity.current) { style.lineHeight.toDp() }
    Column(Modifier.fillMaxWidth()) {
        repeat(count) { index ->
            Box(Modifier.fillMaxWidth().height(line), contentAlignment = Alignment.CenterStart) {
                StapelProgress(
                    ProgressKind.Skeleton,
                    Modifier.fillMaxWidth(if (index > 0) share * LAST_LINE else share).height(line * BONE), skeleton = SkeletonShape.Block,
                )
            }
        }
    }
}

/** How much of a line's height its place takes, and how much shorter the last of several lines is. */
private const val BONE = 0.7f
private const val LAST_LINE = 0.6f

/** At least as tall as [count] lines of [style]. */
@Composable
private fun Modifier.lines(count: Int, style: TextStyle): Modifier = heightIn(min = with(LocalDensity.current) { style.lineHeight.toDp() * count })

@Composable
private fun Status(text: String, modifier: Modifier) {
    Box(
        modifier
            .padding(StapelTheme.spacing.s2)
            .clip(StapelTheme.shapes.sm)
            .background(StapelTheme.colors.surfaceRaised)
            .padding(horizontal = StapelTheme.spacing.s2, vertical = StapelTheme.spacing.s1),
    ) { StapelText(text, style = StapelTheme.type.caption) }
}
