package stapel.ui.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.isPrimaryPressed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Test tags of the island's oval behind the selected destination and of its magnifier (there while it shows). */
internal const val HIGHLIGHT_TAG: String = "stapel.glass.nav.highlight"
internal const val MAGNIFIER_TAG: String = "stapel.glass.nav.magnifier"

/**
 * The navigation island's magnifier: where it is (in destinations along the reading direction, whole at a
 * destination's centre) and how visible. One motion runs at a time; a finger takes over whatever runs.
 */
@Stable
internal class IslandMagnifier(private val scope: CoroutineScope, private val still: Boolean) {
    /** The position; past an end while the pointer is past it, so the island parks the magnifier there. */
    var at: Float by mutableFloatStateOf(0f)
        private set

    private val alpha = Animatable(0f)
    private var motion: Job? = null
    private var last = 0
    private var start = 0f
    private var offCentre = 0f

    val visibility: Float get() = alpha.value
    val shown: Boolean by derivedStateOf { alpha.value > VISIBLE }

    /** The destination under the magnifier. */
    val nearest: Int get() = at.coerceIn(0f, last.toFloat()).roundToInt()

    /** The pointer takes the magnifier at [units]; [held] (a long press): on the centre of the destination under it. */
    fun grab(units: Float, held: Boolean, last: Int) {
        this.last = last
        start = units
        offCentre = if (held) units - units.coerceIn(0f, last.toFloat()).roundToInt() else 0f
        follow(units)
        move { if (still) alpha.snapTo(1f) else alpha.animateTo(1f, spring(stiffness = Spring.StiffnessMedium)) }
    }

    /** Follows the pointer; the off-centre start of a long press is made up over the first half destination. */
    fun follow(units: Float) {
        at = units - offCentre * (1f - abs(units - start) / CATCH_UP).coerceAtLeast(0f)
    }

    /** Fades out while gliding to destination [index]. */
    fun settle(index: Int) = move {
        if (still) {
            at = index.toFloat()
            alpha.snapTo(0f)
        } else {
            launch { glide(at, index) }
            alpha.animateTo(0f, tween(OUT_MS))
        }
    }

    /** Pops up on destination [from], rides to [to] and fades out there. */
    fun ride(from: Int, to: Int) {
        if (still) return
        move {
            at = from.toFloat()
            launch { alpha.animateTo(1f, spring(stiffness = Spring.StiffnessHigh)) }
            glide(from.toFloat(), to)
            alpha.animateTo(0f, tween(OUT_MS))
        }
    }

    private suspend fun glide(from: Float, to: Int) =
        animate(from, to.toFloat(), animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) { v, _ -> at = v }

    private fun move(block: suspend CoroutineScope.() -> Unit) {
        motion?.cancel()
        motion = scope.launch(block = block)
    }
}

/**
 * A drag along the island by touch, stylus or the primary mouse button. It starts once the pointer moves
 * along the row past the touch slop, or rests on it for a long press ([onStart] with `held` true); from
 * then on the row takes every pointer on it from its destinations, so neither a release nor a second finger
 * is their click. A press that does neither stays theirs. Ends in exactly one of [onRelease] and [onCancel].
 */
internal suspend fun PointerInputScope.detectIslandDrag(
    onStart: (x: Float, held: Boolean) -> Unit,
    onMove: (x: Float) -> Unit,
    onRelease: (position: Offset) -> Unit,
    onCancel: () -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
    var x = down.position.x
    // True: moved along the row; false: the press ended or left; null: held in place.
    val moved = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        var decided: Boolean? = null
        while (decided == null) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
            if (change == null || !change.pressed || change.isConsumed || change.isOutOfBounds(size, extendedTouchPadding)) {
                decided = false
            } else {
                x = change.position.x
                if (abs(x - down.position.x) > viewConfiguration.touchSlop) {
                    change.consume()
                    decided = true
                }
            }
        }
        decided
    }
    if (moved == false) return@awaitEachGesture
    var released: Offset? = null
    try {
        onStart(x, moved == null)
        while (true) {
            val changes = awaitPointerEvent(PointerEventPass.Initial).changes
            val change = changes.firstOrNull { it.id == down.id }
            // A cancelled gesture arrives as a consumed release.
            if (change == null || change.isConsumed) break
            changes.forEach { it.consume() }
            onMove(change.position.x)
            if (!change.pressed) {
                released = change.position
                break
            }
        }
    } finally {
        released?.let(onRelease) ?: onCancel()
    }
}

private const val OUT_MS = 130
private const val VISIBLE = 0.001f
private const val CATCH_UP = 0.5f
