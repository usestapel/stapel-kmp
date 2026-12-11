package stapel.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput

/**
 * How the user last drove the UI: [Keyboard] (Tab, arrows, D-pad, Enter, Space) or [Pointer] (mouse, touch,
 * stylus). Focus shown to the user follows the web `:focus-visible` rule: a focus ring is drawn only while
 * the last input was the keyboard.
 */
public enum class StapelInputModality {
    /** The last input was a navigation key; a focused element shows its ring. */
    Keyboard,

    /** The last input was a pointer press, touch or stylus; a focused element shows no ring. */
    Pointer,
}

/**
 * The last input modality of one window, tracked in one place by the outermost `StapelTheme`. The platform's
 * own input mode is not used: desktop and web report the keyboard mode permanently, so a click would keep
 * the ring on.
 */
@Stable
public class StapelInputModalityState internal constructor(initial: StapelInputModality) {
    /** The modality of the most recent keyboard-navigation key or pointer press. */
    public var current: StapelInputModality by mutableStateOf(initial)
        internal set
}

private val DefaultInputModality = StapelInputModalityState(StapelInputModality.Keyboard)

/**
 * The window's [StapelInputModalityState]. Outside a `StapelTheme` it is a constant keyboard state: focus
 * is then always visible.
 */
public val LocalStapelInputModality: ProvidableCompositionLocal<StapelInputModalityState> =
    compositionLocalOf { DefaultInputModality }

/** Set by the outermost theme only, so a nested theme does not observe (and wrap) twice. */
internal val LocalStapelInputModalityOwner: ProvidableCompositionLocal<StapelInputModalityState?> =
    compositionLocalOf { null }

private val NavigationKeys: Set<Key> = setOf(
    Key.Tab, Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter,
    Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.PageUp, Key.PageDown, Key.MoveHome, Key.MoveEnd,
)

/** Wraps [content] in the observer that feeds [state]; it consumes nothing and adds no layout. */
@Composable
internal fun InputModalityObserver(state: StapelInputModalityState, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .pointerInput(state) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Press) state.current = StapelInputModality.Pointer
                    }
                }
            }
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key in NavigationKeys) state.current = StapelInputModality.Keyboard
                false
            },
        propagateMinConstraints = true,
    ) { content() }
}

/** True while [this] source is focused and the focus came from the keyboard (the web `:focus-visible` rule). */
@Composable
internal fun MutableInteractionSource.collectIsFocusVisibleAsState(): Boolean {
    val focused by collectIsFocusedAsState()
    return focused && LocalStapelInputModality.current.current == StapelInputModality.Keyboard
}
