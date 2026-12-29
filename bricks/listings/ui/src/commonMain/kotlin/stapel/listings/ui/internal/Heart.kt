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
import stapel.listings.ui.ListingsTestTags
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
 *
 * @param ground whether the button keeps a ground of its own, for over a photo.
 */
@Composable
internal fun Heart(id: Int, saved: Boolean, onToggle: () -> Unit, testTag: String, modifier: Modifier = Modifier, ground: Boolean = true) {
    val icons = StapelTheme.icons
    RoundButton(
        glyph = if (saved) icons.resolve("heart-filled") ?: Filled else icons.resolve("heart") ?: Outline,
        name = stapelString(if (saved) ListingsStrings.Unsave else ListingsStrings.Save),
        tint = if (saved) StapelTheme.colors.error else StapelTheme.colors.text,
        ground = ground,
        onClick = tracked(ListingsUiEvents.FavouriteToggled.with("id" to id.toString(), "saved" to (!saved).toString()), onToggle),
        testTag = testTag,
        modifier = modifier.semantics { selected = saved },
    )
}

/** The button that shares the listing [id], beside its heart; an app whose set draws `share` gets its own glyph. */
@Composable
internal fun Share(id: Int, onShare: () -> Unit, modifier: Modifier = Modifier) {
    RoundButton(
        glyph = StapelTheme.icons.resolve("share") ?: ShareGlyph,
        name = stapelString(ListingsStrings.Share),
        tint = StapelTheme.colors.text,
        ground = false,
        onClick = tracked(ListingsUiEvents.Shared.with("id" to id.toString()), onShare),
        testTag = ListingsTestTags.SHARE,
        modifier = modifier,
    )
}

/** A round button with [glyph]; [onClick] records itself. */
@Composable
private fun RoundButton(glyph: ImageVector, name: String, tint: Color, ground: Boolean, onClick: () -> Unit, testTag: String, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(StapelTheme.layout.minTouchTarget.coerceAtLeast(Disc)) // zero under a pointer
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = name }
            .testTag(testTag)
            .stapelFocusRing(interaction, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val under = if (ground) Modifier.background(StapelTheme.colors.surfaceRaised.copy(alpha = GROUND)) else Modifier
        Box(Modifier.size(Disc).clip(CircleShape).then(under), contentAlignment = Alignment.Center) {
            Image(rememberVectorPainter(glyph), contentDescription = null, modifier = Modifier.size(22.dp), colorFilter = ColorFilter.tint(tint))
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

/** Three points joined by two lines, in the set's style. */
private val ShareGlyph: ImageVector = ImageVector.Builder("share", 24.dp, 24.dp, 24f, 24f).path(
    stroke = Ink,
    strokeLineWidth = 1.75f,
    strokeLineCap = StrokeCap.Round,
    strokeLineJoin = StrokeJoin.Round,
) {
    for ((x, y) in listOf(18f to 5.5f, 6f to 12f, 18f to 18.5f)) {
        moveTo(x - 2.5f, y)
        arcToRelative(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 5f, 0f)
        arcToRelative(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, -5f, 0f)
        close()
    }
    moveTo(8.2f, 10.8f)
    lineTo(15.8f, 6.7f)
    moveTo(8.2f, 13.2f)
    lineTo(15.8f, 17.3f)
}.build()
