package stapel.ui

import android.view.KeyCharacterMap
import androidx.compose.ui.input.key.KeyEvent

// A soft keyboard's key events come from the virtual keyboard device or carry FLAG_SOFT_KEYBOARD.
public actual fun KeyEvent.isFromHardwareKeyboard(): Boolean? {
    val native = nativeKeyEvent
    return native.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD &&
        (native.flags and android.view.KeyEvent.FLAG_SOFT_KEYBOARD) == 0
}

internal actual val platformTakesEnterDown: Boolean = false
