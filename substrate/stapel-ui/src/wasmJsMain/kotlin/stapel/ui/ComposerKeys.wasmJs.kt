package stapel.ui

import androidx.compose.ui.input.key.KeyEvent

// The DOM event is wrapped in Compose's internal key event and cannot be read here, so the layout's
// pointer kind decides. Key-downs that belong to an IME composition (`isComposing`) are dropped by
// Compose before they reach the focused node.
public actual fun KeyEvent.isFromHardwareKeyboard(): Boolean? = null

internal actual val platformTakesEnterDown: Boolean = false
