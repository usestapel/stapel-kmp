package stapel.listings.ui.internal

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import stapel.listings.ui.ListingsStrings
import stapel.listings.ui.ListingsUiEvents
import stapel.ui.StapelTheme
import stapel.ui.stapelFocusRing
import stapel.ui.stapelString
import stapel.ui.tracked

/** Over a photo the button keeps a ground of its own. */
private const val GROUND = 0.85f
private val Disc = 36.dp

/**
 * The button that saves the listing [id] or takes it out. The default icon set has no heart, so an app whose
 * set draws `heart` and `heart-filled` gets its own and every other app gets this one.
 */
@Composable
internal fun Heart(id: Int, saved: Boolean, onToggle: () -> Unit, testTag: String, modifier: Modifier = Modifier) {
    val name = stapelString(if (saved) ListingsStrings.Unsave else ListingsStrings.Save)
    val interaction = remember { MutableInteractionSource() }
    val icons = StapelTheme.icons
    val glyph = if (saved) icons.resolve("heart-filled") ?: Filled else icons.resolve("heart") ?: Outline
    Box(
        modifier
            .size(StapelTheme.layout.minTouchTarget.coerceAtLeast(Disc)) // zero under a pointer
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = tracked(ListingsUiEvents.FavouriteToggled.with("id" to id.toString(), "saved" to (!saved).toString()), onToggle),
            )
            .semantics {
                contentDescription = name
                selected = saved
            }
            .testTag(testTag)
            .stapelFocusRing(interaction, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(Disc).clip(CircleShape).background(StapelTheme.colors.surfaceRaised.copy(alpha = GROUND)), contentAlignment = Alignment.Center) {
            Image(
                rememberVectorPainter(glyph),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                colorFilter = ColorFilter.tint(if (saved) StapelTheme.colors.error else StapelTheme.colors.text),
            )
        }
    }
}

/** The ink the glyph is built with; it is always drawn through a theme-role tint, so only its opacity matters. */
@Suppress("StapelRawColor") // a vector path needs some paint outside composition; the draw replaces it with a theme role
private val Ink = SolidColor(Color.Black)

private val Outline: ImageVector = heart(filled = false)
private val Filled: ImageVector = heart(filled = true)

private fun heart(filled: Boolean): ImageVector = ImageVector.Builder(if (filled) "heart-filled" else "heart", 24.dp, 24.dp, 24f, 24f).path(
    fill = if (filled) Ink else null,
    stroke = Ink,
    strokeLineWidth = 1.75f,
    strokeLineCap = StrokeCap.Round,
    strokeLineJoin = StrokeJoin.Round,
) {
    moveTo(12f, 20f)
    curveTo(12f, 20f, 3.5f, 15f, 3.5f, 9f)
    curveTo(3.5f, 6.2f, 5.6f, 4.5f, 7.9f, 4.5f)
    curveTo(9.7f, 4.5f, 11.2f, 5.4f, 12f, 7f)
    curveTo(12.8f, 5.4f, 14.3f, 4.5f, 16.1f, 4.5f)
    curveTo(18.4f, 4.5f, 20.5f, 6.2f, 20.5f, 9f)
    curveTo(20.5f, 15f, 12f, 20f, 12f, 20f)
    close()
}.build()
