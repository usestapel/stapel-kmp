package stapel.listings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import stapel.image.Fit
import stapel.listings.model.ListingCard
import stapel.listings.ui.internal.Heart
import stapel.listings.ui.internal.NoPhoto
import stapel.listings.ui.internal.PHOTO_ASPECT
import stapel.listings.ui.internal.day
import stapel.listings.ui.internal.listingsImages
import stapel.listings.ui.internal.decimalPoint
import stapel.listings.ui.internal.money
import stapel.ui.StapelAsyncImage
import stapel.ui.StapelSurface
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.skin.SurfaceTone
import stapel.ui.stapelString

/**
 * The card of a listing, as wide as it is given: the first photo with the heart over it, the price, the title,
 * the place and the date. One that is not on the board says so.
 *
 * @param saved whether the heart is full; `HeartsState.saved` or [ListingHearts.saved] know.
 * @param onFavourite the heart was pressed; null draws none.
 * @param onOpen opens the listing; null draws a card that is not a button.
 */
@Composable
public fun ListingCardView(
    card: ListingCard,
    saved: Boolean,
    onFavourite: (() -> Unit)?,
    onOpen: (() -> Unit)?,
    modifier: Modifier = Modifier,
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
                    val price = card.price
                    if (price != null) StapelText(money(price, decimalPoint()), style = StapelTheme.type.title)
                    else StapelText(stapelString(ListingsStrings.NoPrice), style = StapelTheme.type.label, color = StapelTheme.colors.textMuted)
                    StapelText(card.title ?: stapelString(ListingsStrings.Untitled), style = StapelTheme.type.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    for (line in listOfNotNull(card.place, card.date?.let { day(it) })) {
                        StapelText(line, style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (onFavourite != null) Heart(card.id, saved, onFavourite, ListingsTestTags.heart(card.id), Modifier.align(Alignment.TopEnd))
    }
}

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
