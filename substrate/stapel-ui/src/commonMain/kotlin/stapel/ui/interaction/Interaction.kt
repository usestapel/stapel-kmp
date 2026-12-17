package stapel.ui.interaction

import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.CoroutineScope
import stapel.runtime.InteractionKind
import stapel.runtime.Tracking
import stapel.runtime.track
import stapel.ui.LocalStapelAnalytics
import stapel.ui.stapelTag

/**
 * A raw clickable surface through the seam: a tap records [event] (`kind` `click`), a long press records
 * it with `kind` `long_press`, then the handler runs; the element is tagged with the event's identity
 * while test tags are on. The only legal caller of `clickable` / `combinedClickable` outside the skins.
 *
 * @param event what a tap records and who the element is (required: say what the interaction is).
 * @param enabled false: the element refuses taps.
 * @param role the semantics role (`Role.Button` for a button-like surface).
 * @param interactionSource the source the caller observes (pressed state), or null.
 * @param indication the press feedback; the theme's by default.
 * @param onLongClick the long-press handler, or null.
 * @param onClick the tap handler.
 */
@Composable
public fun Modifier.interaction(
    event: Tracking,
    enabled: Boolean = true,
    role: Role? = null,
    interactionSource: MutableInteractionSource? = null,
    indication: Indication? = LocalIndication.current,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val analytics = LocalStapelAnalytics.current
    val what by rememberUpdatedState(event)
    val click by rememberUpdatedState(onClick)
    val longClick by rememberUpdatedState(onLongClick)
    return combinedClickable(
        interactionSource = interactionSource,
        indication = indication,
        enabled = enabled,
        role = role,
        onLongClick = if (onLongClick == null) null else {
            {
                analytics.track(what, kind = InteractionKind.LongPress)
                longClick?.invoke()
            }
        },
        onClick = {
            analytics.track(what, kind = InteractionKind.Click)
            click()
        },
    ).stapelTag(event.id)
}

/**
 * A raw two-state control through the seam: a flip records [event] with `checked` (the new state) and
 * `kind` `toggle`, then [onValueChange] runs; tagged with the event's identity while test tags are on.
 *
 * @param event what a flip records and who the element is.
 * @param value the current state.
 * @param enabled false: the control refuses flips.
 * @param role the semantics role (`Role.Switch` by default; `Role.Checkbox` for a checkbox).
 * @param onValueChange called with the new state.
 */
@Composable
public fun Modifier.interactionToggle(
    event: Tracking,
    value: Boolean,
    enabled: Boolean = true,
    role: Role? = Role.Switch,
    onValueChange: (Boolean) -> Unit,
): Modifier {
    val analytics = LocalStapelAnalytics.current
    val what by rememberUpdatedState(event)
    val change by rememberUpdatedState(onValueChange)
    return toggleable(value = value, enabled = enabled, role = role) { next ->
        analytics.track(what, mapOf("checked" to next.toString()), InteractionKind.Toggle)
        change(next)
    }.stapelTag(event.id)
}

/**
 * A raw drag through the seam: the deltas go to [state] unrecorded (a delta is not a decision); the
 * release records [event] once with `kind` `drag` and then runs [onCommit] with the release velocity
 * (settle, snap, drop). Tagged with the event's identity while test tags are on.
 *
 * @param event what the committed drag records and who the element is.
 * @param state receives the drag deltas.
 * @param orientation the drag axis.
 * @param enabled false: the element is not draggable.
 * @param interactionSource the source the caller observes (dragged state), or null.
 * @param reverseDirection reverses the deltas' sign.
 * @param onCommit the commit, in the drag's coroutine, with the release velocity in px/s.
 */
@Composable
public fun Modifier.interactionDrag(
    event: Tracking,
    state: DraggableState,
    orientation: Orientation,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    reverseDirection: Boolean = false,
    onCommit: suspend CoroutineScope.(velocity: Float) -> Unit,
): Modifier {
    val analytics = LocalStapelAnalytics.current
    val what by rememberUpdatedState(event)
    val commit by rememberUpdatedState(onCommit)
    return draggable(
        state = state,
        orientation = orientation,
        enabled = enabled,
        interactionSource = interactionSource,
        reverseDirection = reverseDirection,
        onDragStopped = { velocity ->
            analytics.track(what, kind = InteractionKind.Drag)
            commit(velocity)
        },
    ).stapelTag(event.id)
}

/**
 * Tags an element with [tracking]'s identity while test tags are on, and records nothing: a [stapel.runtime.Mark]
 * (a landmark a test reads), a control stepping a flow, an opt-out, or a custom `pointerInput` whose
 * commit records through `rememberTrack()`. Returns the receiver while test tags are off.
 */
@Composable
@ReadOnlyComposable
public fun Modifier.interactionTag(tracking: Tracking): Modifier = stapelTag(tracking.id)
