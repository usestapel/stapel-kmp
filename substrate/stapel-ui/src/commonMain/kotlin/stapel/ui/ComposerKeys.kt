package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * What Enter does in a text composer that sends (a chat, a comment box): the keyboard canon of every
 * Stapel composer, on every target.
 *
 * With a hardware keyboard Enter and NumPadEnter send; Shift+Enter, Ctrl+Enter and Cmd (Meta)+Enter put a
 * line break at the caret. An on-screen keyboard's Enter is the field's own new line (sending is the
 * button's). Nothing happens on Enter during an IME composition, and Alt+Enter is left to the field.
 */
public enum class ComposerKeyAction {
    /** Send the draft (when the composer says it can be sent: never an empty or whitespace-only draft). */
    Send,

    /** Replace the selection with a line break and put the caret after it ([withLineBreak]). */
    NewLine,

    /** Not the composer's key: the field handles it as it would anyway. */
    Native,
}

/**
 * The composer keymap ([ComposerKeyAction]) as a pure decision over the facts of one key event.
 *
 * @param key the key ([Key.Enter] and [Key.NumPadEnter] are the composer's; every other key is [ComposerKeyAction.Native]).
 * @param shift Shift is held.
 * @param ctrl Ctrl is held.
 * @param meta Cmd / Meta is held.
 * @param alt Alt / Option is held (left to the field).
 * @param composing an IME composition is in progress in the field.
 * @param hardware the event came from a hardware keyboard; null = the platform cannot tell
 *   ([isFromHardwareKeyboard]), then [pointerLayout] decides.
 * @param pointerLayout the layout is a pointer one ([StapelInput.Pointer]): the fallback guess for a
 *   keyboard the platform cannot classify.
 */
public fun composerKeyAction(
    key: Key,
    shift: Boolean,
    ctrl: Boolean,
    meta: Boolean,
    alt: Boolean,
    composing: Boolean,
    hardware: Boolean?,
    pointerLayout: Boolean,
): ComposerKeyAction = when {
    key != Key.Enter && key != Key.NumPadEnter -> ComposerKeyAction.Native
    composing || alt -> ComposerKeyAction.Native
    !(hardware ?: pointerLayout) -> ComposerKeyAction.Native
    shift || ctrl || meta -> ComposerKeyAction.NewLine
    else -> ComposerKeyAction.Send
}

/** This value with its selection replaced by a line break, the caret right after it and no composition. */
public fun TextFieldValue.withLineBreak(): TextFieldValue {
    val start = selection.min
    val text = text.substring(0, start) + "\n" + text.substring(selection.max)
    return TextFieldValue(text, TextRange(start + 1))
}

/**
 * Whether this key event came from a hardware keyboard, as far as the platform tells.
 *
 * - Android: the device is not the virtual keyboard and the event has no `FLAG_SOFT_KEYBOARD`.
 * - iOS: true. Compose builds key events only from `UIPress` (hardware); the on-screen keyboard reaches
 *   the field as text, never as a key event.
 * - Desktop JVM: true.
 * - Web: null (Compose does not expose the DOM event, so the layout's pointer kind decides).
 */
public expect fun KeyEvent.isFromHardwareKeyboard(): Boolean?

/**
 * Classifies key events as hardware or on-screen for the composer keymap. [Platform] by default; a host
 * that knows better (a remote or embedded input surface) or a test provides its own through
 * [LocalStapelKeySource].
 */
public fun interface StapelKeySource {
    /** Whether [event] came from a hardware keyboard; null = unknown. */
    public fun isHardware(event: KeyEvent): Boolean?

    /** The platform's classification. */
    public companion object {
        /** [isFromHardwareKeyboard]. */
        public val Platform: StapelKeySource = StapelKeySource { it.isFromHardwareKeyboard() }
    }
}

/** The key source of the subtree ([StapelKeySource.Platform] unless provided). */
public val LocalStapelKeySource: ProvidableCompositionLocal<StapelKeySource> = staticCompositionLocalOf { StapelKeySource.Platform }

/**
 * Applies the composer keymap ([ComposerKeyAction]) to a value-based text field: put it on the
 * `BasicTextField` the composer draws. A send is offered only while [canSend] is true (the caller's rule;
 * it must be false for an empty or whitespace-only draft); a line break is written through [onValueChange].
 *
 * @param value the field's current value (read when a key arrives, so it is never a stale frame's).
 * @param onValueChange the field's own change handler.
 * @param canSend whether the draft can be sent now.
 * @param onSend sends the draft.
 */
@Composable
public fun Modifier.composerKeys(
    value: () -> TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    canSend: Boolean,
    onSend: () -> Unit,
): Modifier {
    val handler = remember { ComposerKeyHandler(platformTakesEnterDown) }
    val source = LocalStapelKeySource.current
    val pointer = StapelTheme.layout.input == StapelInput.Pointer
    val currentValue by rememberUpdatedState(value)
    val currentChange by rememberUpdatedState(onValueChange)
    val currentCanSend by rememberUpdatedState(canSend)
    val currentSend by rememberUpdatedState(onSend)
    return onPreviewKeyEvent { e ->
        val now = currentValue()
        val action = composerKeyAction(
            e.key, e.isShiftPressed, e.isCtrlPressed, e.isMetaPressed, e.isAltPressed,
            composing = now.composition != null,
            hardware = source.isHardware(e),
            pointerLayout = pointer,
        )
        val phase = when (e.type) {
            KeyEventType.KeyDown -> ComposerKeyPhase.Down
            KeyEventType.KeyUp -> ComposerKeyPhase.Up
            else -> ComposerKeyPhase.Other
        }
        handler.onKey(phase, e.key == Key.Enter || e.key == Key.NumPadEnter, action, now, currentCanSend, currentChange, currentSend)
    }
}

/**
 * The platform's text input takes a hardware Enter's key-down before the focused field sees it and then
 * applies its own Enter (a line break) as text: true on iOS (Compose's UIKit text input service), false
 * elsewhere.
 */
internal expect val platformTakesEnterDown: Boolean

internal enum class ComposerKeyPhase { Down, Up, Other }

/**
 * Runs the keymap's verdicts on a field. The verdict acts on key-down; the key-up (and any other event)
 * of a press it acted on is consumed so the field never sees half a press.
 *
 * Where the platform takes Enter's key-down ([takesEnterDown]), a press whose key-down never reached the
 * field is seen only at key-up, after the platform has written its line break: a send takes that line
 * break back (only when it is exactly what the press wrote, so a held key or a press that began elsewhere
 * never sends), and a line break the platform did not write is written then. A press whose key-down did
 * reach the field (as the field's own key, during a composition) is never acted on at key-up.
 */
internal class ComposerKeyHandler(private val takesEnterDown: Boolean) {
    private var acting = false
    private var enterDownSeen = false
    private var lastSeen: TextFieldValue? = null

    fun onKey(
        phase: ComposerKeyPhase,
        enter: Boolean,
        action: ComposerKeyAction,
        value: TextFieldValue,
        canSend: Boolean,
        onValueChange: (TextFieldValue) -> Unit,
        onSend: () -> Unit,
    ): Boolean {
        val before = lastSeen
        lastSeen = value
        val downSeen = enterDownSeen
        if (enter) {
            if (phase == ComposerKeyPhase.Down) enterDownSeen = true
            if (phase == ComposerKeyPhase.Up) enterDownSeen = false
        }
        if (action == ComposerKeyAction.Native) {
            if (phase == ComposerKeyPhase.Up) acting = false
            return false
        }
        when (phase) {
            ComposerKeyPhase.Down -> {
                acting = true
                act(action, value, canSend, onValueChange, onSend)
            }
            ComposerKeyPhase.Up -> {
                if (acting) {
                    acting = false
                } else if (takesEnterDown && !downSeen && before != null) {
                    afterPlatformEnter(action, before, value, canSend, onValueChange, onSend)
                }
            }
            ComposerKeyPhase.Other -> {}
        }
        return true
    }

    private fun act(action: ComposerKeyAction, value: TextFieldValue, canSend: Boolean, onValueChange: (TextFieldValue) -> Unit, onSend: () -> Unit) {
        when (action) {
            ComposerKeyAction.Send -> if (canSend) onSend()
            ComposerKeyAction.NewLine -> {
                val next = value.withLineBreak()
                lastSeen = next
                onValueChange(next)
            }
            ComposerKeyAction.Native -> {}
        }
    }

    private fun afterPlatformEnter(
        action: ComposerKeyAction,
        before: TextFieldValue,
        value: TextFieldValue,
        canSend: Boolean,
        onValueChange: (TextFieldValue) -> Unit,
        onSend: () -> Unit,
    ) {
        val wroteBreak = value.text == before.withLineBreak().text
        when (action) {
            ComposerKeyAction.Send -> if (wroteBreak && canSend) {
                lastSeen = before
                onValueChange(before)
                onSend()
            }
            ComposerKeyAction.NewLine -> if (value.text == before.text) act(action, value, canSend, onValueChange, onSend)
            ComposerKeyAction.Native -> {}
        }
    }
}
