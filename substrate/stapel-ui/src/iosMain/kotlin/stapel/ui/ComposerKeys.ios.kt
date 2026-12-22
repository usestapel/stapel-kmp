package stapel.ui

import androidx.compose.ui.input.key.KeyEvent

// Compose builds key events from UIPress only; the on-screen keyboard reaches the field as text.
public actual fun KeyEvent.isFromHardwareKeyboard(): Boolean? = true

// Compose's UIKit text input service consumes a hardware Enter's key-down before the focused node sees it
// and lets UIKit insert the line break as text; the key-up reaches the node.
internal actual val platformTakesEnterDown: Boolean = true
