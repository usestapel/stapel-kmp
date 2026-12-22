package stapel.ui

import androidx.compose.ui.input.key.KeyEvent

// A desktop window receives key events from hardware keyboards only.
public actual fun KeyEvent.isFromHardwareKeyboard(): Boolean? = true

internal actual val platformTakesEnterDown: Boolean = false
