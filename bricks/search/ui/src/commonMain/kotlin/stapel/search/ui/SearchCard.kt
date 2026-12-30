package stapel.search.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import stapel.image.Fit
import stapel.search.model.SearchHit
import stapel.search.ui.internal.money
import stapel.search.ui.internal.plainNumber
import stapel.ui.StapelAsyncImage
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelSurface
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.skin.SurfaceTone
import stapel.ui.stapelString

private const val PICTURE = 4f / 3f

/**
 * A plain card over the usual fields of a listing: the first picture, the title, the price, the place and the
 * distance. A paid placement says so. A host with fields of its own passes its card ([SearchCardSlot]).
 *
 * @param onOpen opens the result; null draws a card that is not a button.
 */
@Composable
public fun SearchCard(hit: SearchHit, onOpen: (() -> Unit)?, modifier: Modifier = Modifier) {
    val images = LocalSearchImages.current
    val picture = hit.images.firstNotNullOfOrNull(images::image)
    StapelSurface(
        modifier.fillMaxWidth(),
        tone = SurfaceTone.Raised,
        bordered = true,
        onClick = onOpen,
        testTag = SearchTestTags.hit(hit.id),
        event = SearchUiEvents.ResultOpened.with("id" to hit.id, "promoted" to hit.promoted.toString()),
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (picture != null) StapelAsyncImage(picture, contentDescription = null, modifier = Modifier.fillMaxWidth(), fit = Fit.Cover, aspectRatio = PICTURE)
            else StapelSurface(Modifier.fillMaxWidth().aspectRatio(PICTURE), tone = SurfaceTone.Sunken) {
                Box(Modifier.fillMaxWidth().aspectRatio(PICTURE), contentAlignment = Alignment.Center) {
                    StapelIconView(StapelIconIds.Image, contentDescription = null, tint = StapelTheme.colors.textSubtle)
                }
            }
            Column(Modifier.fillMaxWidth().padding(StapelTheme.spacing.s2), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
                hit.price?.let { price ->
                    StapelText(money(price, hit.currency), style = StapelTheme.type.title)
                }
                StapelText(hit.title ?: stapelString(SearchStrings.Untitled), style = StapelTheme.type.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val distance = hit.distanceKm?.let { stapelString(SearchStrings.Distance, "km" to plainNumber(it).replace(".", stapelString(SearchStrings.DecimalPoint))) }
                for (line in listOfNotNull(hit.location, distance)) {
                    StapelText(line, style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (hit.promoted) StapelText(stapelString(SearchStrings.Promoted), style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted)
            }
        }
    }
}
