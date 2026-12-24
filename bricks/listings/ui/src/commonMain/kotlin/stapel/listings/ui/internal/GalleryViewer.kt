package stapel.listings.ui.internal

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import stapel.image.StapelImage
import stapel.listings.ui.ListingsStrings
import stapel.listings.ui.ListingsTestTags
import stapel.listings.ui.ListingsUiEvents
import stapel.ui.StapelMediaViewer
import stapel.ui.StapelOverlay
import stapel.ui.rememberTrack
import stapel.ui.stapelString
import kotlin.math.abs

/** Events of a wheel closer to each other than this are one roll of it, which turns one photo. */
private const val ONE_ROLL_MS = 150L

/** When a wheel was last heard, kept over the viewer's starts. */
private class Wheel {
    var heardAt: Long = Long.MIN_VALUE / 2
}

/**
 * The [photos] full size, beginning at [start], in the substrate's viewer: the same drag as the strip, a pinch and
 * a double tap to zoom, a vertical drag to close. The arrow keys, the wheel and the buttons turn a photo too: the
 * viewer takes its place only when it starts, so each of them starts it at the next one.
 *
 * @param onPhoto told every photo the viewer comes to.
 */
@Composable
internal fun GalleryViewer(photos: List<StapelImage>, start: Int, onPhoto: (Int) -> Unit, onClose: () -> Unit) {
    var at by remember { mutableIntStateOf(start) }
    var from by remember { mutableIntStateOf(start) }
    var starts by remember { mutableIntStateOf(0) }
    val wheel = remember { Wheel() }
    val track = rememberTrack()
    val told by rememberUpdatedState(onPhoto)
    fun turn(by: Int) {
        val next = at + by
        if (next !in photos.indices) return
        track(ListingsUiEvents.PhotoTurned.with("index" to next.toString(), "count" to photos.size.toString(), "in" to "viewer"))
        at = next
        from = next
        starts++
    }
    val names = photos.indices.map { photoName(it, photos.size) }
    key(starts) {
        val focus = remember { FocusRequester() }
        val focused = remember { mutableStateOf(false) }
        StapelMediaViewer(
            images = photos,
            initialIndex = from,
            onDismiss = onClose,
            modifier = Modifier
                .onGloballyPositioned {
                    if (!focused.value) {
                        focused.value = true
                        focus.requestFocus()
                    }
                }
                .turnOnArrows(::turn)
                .focusRequester(focus)
                .focusable()
                .turnOnWheel(wheel, ::turn),
            names = names,
            closeLabel = stapelString(ListingsStrings.PhotosClose),
            onPageChange = { index ->
                at = index
                told(index)
            },
            testTag = ListingsTestTags.VIEWER,
        )
        if (photos.size > 1) {
            // Above the viewer, which keeps no place for them; only the buttons themselves take the pointer.
            StapelOverlay(onBack = null) { Box(Modifier.fillMaxSize()) { Turners(at, photos.size, ::turn) } }
        }
    }
}

/** The vertical wheel of an ordinary mouse: nothing scrolls under the viewer. A sideways one moves the strip itself. */
private fun Modifier.turnOnWheel(wheel: Wheel, turn: (Int) -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type != PointerEventType.Scroll) continue
            val change = event.changes.first()
            val by = change.scrollDelta
            if (abs(by.y) <= abs(by.x)) continue
            change.consume()
            if (change.uptimeMillis - wheel.heardAt > ONE_ROLL_MS) turn(if (by.y > 0) 1 else -1)
            wheel.heardAt = change.uptimeMillis
        }
    }
}
