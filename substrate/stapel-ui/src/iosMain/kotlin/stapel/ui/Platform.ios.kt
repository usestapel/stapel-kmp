package stapel.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal actual val platformInput: StapelInput = StapelInput.Touch

// Human Interface Guidelines: 44 pt minimum hit target.
// The input kind does not change while the app runs.
@androidx.compose.runtime.Composable
internal actual fun observedPlatformInput(): StapelInput = platformInput

internal actual val platformMinTouchTarget: Dp = 44.dp

// Settings › Accessibility › Motion › Reduce Motion.
@androidx.compose.runtime.Composable
internal actual fun platformReduceMotion(): Boolean = platform.UIKit.UIAccessibilityIsReduceMotionEnabled()

// The bars are not styled from Compose here (the window's host decides).
@androidx.compose.runtime.Composable
internal actual fun platformSystemBars(darkBackground: Boolean) {
}

// No view resource ids outside Android: test tags reach the platform tree as they are.
internal actual fun androidx.compose.ui.Modifier.platformTagsWindowRoot(): androidx.compose.ui.Modifier = this
