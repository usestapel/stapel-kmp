package stapel.ui.interaction

import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CoroutineScope
import stapel.runtime.InteractionKind
import stapel.runtime.Tracking
import stapel.runtime.track
import stapel.ui.LocalStapelAnalytics
import stapel.ui.stapelTag

/**
 * A raw clickable surface through the seam: a tap records [event] (`kind` `click`), a long press records
 * it with `kind` `long_press`, a double tap with `kind` `click` (the web's table has no double-tap kind:
 * its `onDoubleClick` counts as a click), then the handler runs; the element is tagged with the event's
 * identity while test tags are on. The only legal caller of `clickable` / `combinedClickable` outside the
 * skins.
 *
 * Keyboard activation (Enter, Space, the D-pad centre on a focused element) runs [onClick] and records
 * `click`, as on the web, where Enter and Space on a button dispatch a click; `key` is for a keyboard
 * shortcut handled as a key event.
 *
 * @param event what a tap records and who the element is (required: say what the interaction is).
 * @param enabled false: the element refuses taps.
 * @param role the semantics role (`Role.Button` for a button-like surface).
 * @param interactionSource the source the caller observes (pressed state), or null.
 * @param indication the press feedback; the theme's by default.
 * @param onLongClick the long-press handler, or null.
 * @param onDoubleClick the double-tap handler, or null (a single tap then waits out the double-tap timeout).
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
    onDoubleClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val analytics = LocalStapelAnalytics.current
    val what by rememberUpdatedState(event)
    val click by rememberUpdatedState(onClick)
    val longClick by rememberUpdatedState(onLongClick)
    val doubleClick by rememberUpdatedState(onDoubleClick)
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
        onDoubleClick = if (onDoubleClick == null) null else {
            {
                analytics.track(what, kind = InteractionKind.Click)
                doubleClick?.invoke()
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
 * (settle, snap, drop). A cancelled drag (the gesture was taken over, the element left composition)
 * records nothing and runs [onCancel] instead: no commit happened. Tagged with the event's identity while
 * test tags are on.
 *
 * A drag with a discrete equivalent (move one step, drop at the end, dismiss) passes it as
 * [accessibilityActionLabel] and [onAccessibilityAction]: a screen reader then offers it as a custom
 * action, which records [event] with `kind` `drag` and runs the action. A drag without one (a free
 * position, a crop rectangle) needs the element's own adjustable semantics (`progressBarRangeInfo` with
 * `setProgress`), which the seam cannot know.
 *
 * @param event what the committed drag records and who the element is.
 * @param state receives the drag deltas.
 * @param orientation the drag axis.
 * @param enabled false: the element is not draggable.
 * @param interactionSource the source the caller observes (dragged state), or null.
 * @param reverseDirection reverses the deltas' sign.
 * @param accessibilityActionLabel the label of the drag's discrete equivalent, or null.
 * @param onAccessibilityAction the discrete equivalent, or null.
 * @param onCancel runs when the drag is cancelled (restore the position), in the drag's coroutine.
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
    accessibilityActionLabel: String? = null,
    onAccessibilityAction: (() -> Unit)? = null,
    onCancel: suspend CoroutineScope.() -> Unit = {},
    onCommit: suspend CoroutineScope.(velocity: Float) -> Unit,
): Modifier {
    val analytics = LocalStapelAnalytics.current
    val what by rememberUpdatedState(event)
    val commit by rememberUpdatedState(onCommit)
    val cancel by rememberUpdatedState(onCancel)
    val action by rememberUpdatedState(onAccessibilityAction)
    val source = remember(interactionSource) { DragOutcomeSource(interactionSource ?: MutableInteractionSource()) }
    val dragged = draggable(
        state = state,
        orientation = orientation,
        enabled = enabled,
        interactionSource = source,
        reverseDirection = reverseDirection,
        onDragStopped = { velocity ->
            // The foundation calls this for a cancelled drag too (after emitting DragInteraction.Cancel).
            if (source.cancelled) {
                cancel()
            } else {
                analytics.track(what, kind = InteractionKind.Drag)
                commit(velocity)
            }
        },
    )
    val accessible = if (accessibilityActionLabel == null || onAccessibilityAction == null || !enabled) dragged else dragged.semantics {
        customActions = listOf(
            CustomAccessibilityAction(accessibilityActionLabel) {
                analytics.track(what, kind = InteractionKind.Drag)
                action?.invoke()
                true
            },
        )
    }
    return accessible.stapelTag(event.id)
}

/**
 * Forwards to [delegate] and remembers whether the last drag ended in [DragInteraction.Cancel], which the
 * foundation emits before it calls `onDragStopped` for a cancelled drag.
 */
private class DragOutcomeSource(private val delegate: MutableInteractionSource) : MutableInteractionSource by delegate {
    var cancelled: Boolean = false

    private fun note(interaction: Interaction) {
        when (interaction) {
            is DragInteraction.Start -> cancelled = false
            is DragInteraction.Cancel -> cancelled = true
            is DragInteraction.Stop -> cancelled = false
        }
    }

    override suspend fun emit(interaction: Interaction) {
        note(interaction)
        delegate.emit(interaction)
    }

    override fun tryEmit(interaction: Interaction): Boolean {
        note(interaction)
        return delegate.tryEmit(interaction)
    }
}

/**
 * Tags an element with [tracking]'s identity while test tags are on, and records nothing: a [stapel.runtime.Mark]
 * (a landmark a test reads), a control stepping a flow, an opt-out, or a custom `pointerInput` whose
 * commit records through `rememberTrack()`. Returns the receiver while test tags are off.
 */
@Composable
@ReadOnlyComposable
public fun Modifier.interactionTag(tracking: Tracking): Modifier = stapelTag(tracking.id)
