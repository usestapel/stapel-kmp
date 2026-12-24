package stapel.listings.ui.internal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.launch
import stapel.image.Fit
import stapel.image.StapelImage
import stapel.listings.ui.ListingsStrings
import stapel.listings.ui.ListingsTestTags
import stapel.listings.ui.ListingsUiEvents
import stapel.runtime.Untracked
import stapel.ui.LocalStapelReduceMotion
import stapel.ui.StapelAsyncImage
import stapel.ui.StapelIconButton
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelInput
import stapel.ui.StapelPagerIndicator
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.rememberTrack
import stapel.ui.stapelFocusRing
import stapel.ui.stapelString
import stapel.ui.tracked

internal const val PHOTO_ASPECT = 4f / 3f

/** Over a photo a label keeps a ground of its own. */
private const val GROUND = 0.85f

/**
 * A screen with the gallery of [photos] on it. The strip opens the photos full size, over the whole of [screen],
 * at the photo it stands on, and stands on the photo they were closed at.
 *
 * @param screen draws the screen; it places the gallery it is given.
 */
@Composable
internal fun WithGallery(photos: List<StapelImage>, pager: GalleryPager = GalleryPager.Foundation, screen: @Composable (gallery: @Composable () -> Unit) -> Unit) {
    val position = pager.rememberPosition(photos.size)
    val scope = rememberCoroutineScope()
    var full by rememberSaveable { mutableStateOf(false) }
    Box {
        screen { Gallery(photos, pager, position, covered = full) { full = true } }
        if (full && photos.isNotEmpty()) {
            GalleryViewer(
                photos = photos,
                start = position.current.coerceIn(photos.indices),
                onPhoto = { index -> scope.launch { position.turnTo(index, animated = false) } },
                onClose = { full = false },
            )
        }
    }
}

/**
 * The strip with its counter.
 *
 * @param covered the photos are open full size, which records what is looked at itself.
 */
@Composable
private fun Gallery(photos: List<StapelImage>, pager: GalleryPager, position: GalleryPosition, covered: Boolean, onOpen: () -> Unit) {
    if (photos.isEmpty()) {
        NoPhoto(Modifier.fillMaxWidth().aspectRatio(PHOTO_ASPECT).clip(StapelTheme.shapes.lg))
        return
    }
    val scope = rememberCoroutineScope()
    val animated = !LocalStapelReduceMotion.current
    val track = rememberTrack()
    val full by rememberUpdatedState(covered)
    val at = position.current.coerceIn(photos.indices)

    LaunchedEffect(position, photos.size) {
        var shown = position.settled
        snapshotFlow { position.settled }.collect { index ->
            if (index != shown && !full) {
                track(ListingsUiEvents.PhotoTurned.with("index" to index.toString(), "count" to photos.size.toString(), "in" to "page"))
            }
            shown = index
        }
    }
    fun turn(by: Int) {
        val next = position.target + by
        if (next in photos.indices) scope.launch { position.turnTo(next, animated) }
    }

    val open = stapelString(ListingsStrings.PhotosOpen)
    val counter = stapelString(ListingsStrings.Counter, "index" to at + 1, "total" to photos.size)
    val interaction = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        Box(Modifier.fillMaxWidth().aspectRatio(PHOTO_ASPECT).clip(StapelTheme.shapes.lg).background(StapelTheme.colors.surfaceSunken)) {
            pager.Strip(
                position,
                Modifier
                    .fillMaxSize()
                    .turnOnArrows(::turn)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = tracked(ListingsUiEvents.PhotosOpened.with("index" to at.toString()), onOpen),
                    )
                    .semantics {
                        contentDescription = open
                        stateDescription = counter
                    }
                    .testTag(ListingsTestTags.GALLERY)
                    .stapelFocusRing(interaction, StapelTheme.shapes.lg),
            ) { index ->
                StapelAsyncImage(
                    photos[index], contentDescription = photoName(index, photos.size), modifier = Modifier.fillMaxSize(),
                    fit = Fit.Contain, testTag = ListingsTestTags.photo(index),
                )
            }
            if (photos.size > 1) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(StapelTheme.spacing.s2)
                        .clip(CircleShape)
                        .background(StapelTheme.colors.surfaceRaised.copy(alpha = GROUND))
                        .padding(horizontal = StapelTheme.spacing.s2, vertical = StapelTheme.spacing.s1),
                ) {
                    StapelText(counter, Modifier.testTag(ListingsTestTags.COUNTER), style = StapelTheme.type.label)
                }
                Turners(at, photos.size, ::turn)
            }
        }
        if (photos.size > 1) {
            StapelPagerIndicator(photos.size, at, counter, Modifier.align(Alignment.CenterHorizontally))
        }
    }
}

@Composable
internal fun photoName(index: Int, count: Int): String = stapelString(ListingsStrings.PhotoName, "index" to index + 1, "total" to count)

/** The place of a photo that is not there. */
@Composable
internal fun NoPhoto(modifier: Modifier = Modifier, caption: Boolean = true) {
    Column(
        modifier.background(StapelTheme.colors.surfaceSunken),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1, Alignment.CenterVertically),
    ) {
        StapelIconView(StapelIconIds.Image, contentDescription = null, tint = StapelTheme.colors.textMuted)
        if (caption) StapelText(stapelString(ListingsStrings.NoPhoto), style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted)
    }
}

/** The arrow keys turn the photos, following the direction of reading. */
@Composable
internal fun Modifier.turnOnArrows(turn: (Int) -> Unit): Modifier {
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Ltr) Key.DirectionRight else Key.DirectionLeft
    val back = if (forward == Key.DirectionRight) Key.DirectionLeft else Key.DirectionRight
    return onKeyEvent { event ->
        val by = when (event.key) {
            forward -> 1
            back -> -1
            else -> 0
        }
        if (by != 0 && event.type == KeyEventType.KeyDown) turn(by)
        by != 0
    }
}

/** The buttons to the photos on either side, for a mouse: it cannot drag the strip. */
@Composable
internal fun Turners(at: Int, count: Int, turn: (Int) -> Unit, modifier: Modifier = Modifier) {
    if (StapelTheme.layout.input != StapelInput.Pointer) return
    val recorded = Untracked("the strip records the photo it settles on")
    Box(modifier.fillMaxSize().padding(StapelTheme.spacing.s2)) {
        val ground = Modifier.clip(CircleShape).background(StapelTheme.colors.surfaceRaised.copy(alpha = GROUND))
        if (at > 0) {
            Box(Modifier.align(Alignment.CenterStart).then(ground)) {
                StapelIconButton(
                    StapelIconIds.ArrowBack, stapelString(ListingsStrings.PhotoPrevious), { turn(-1) },
                    testTag = ListingsTestTags.PREVIOUS, event = recorded,
                )
            }
        }
        if (at < count - 1) {
            Box(Modifier.align(Alignment.CenterEnd).then(ground)) {
                StapelIconButton(
                    StapelIconIds.ChevronRight, stapelString(ListingsStrings.PhotoNext), { turn(1) },
                    testTag = ListingsTestTags.NEXT, event = recorded,
                )
            }
        }
    }
}
