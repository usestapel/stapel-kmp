package stapel.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal actual val platformInput: StapelInput = StapelInput.Touch

// Android accessibility guidance: 48 dp minimum touch target.
// The input kind does not change while the app runs.
@androidx.compose.runtime.Composable
internal actual fun observedPlatformInput(): StapelInput = platformInput

internal actual val platformMinTouchTarget: Dp = 48.dp

// "Remove animations" in the accessibility settings sets the animator duration scale to 0.
@androidx.compose.runtime.Composable
internal actual fun platformReduceMotion(): Boolean {
    val resolver = androidx.compose.ui.platform.LocalContext.current.contentResolver
    return android.provider.Settings.Global.getFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}

// The bar icons of the activity's window: light icons over a dark background, dark ones over a light one.
@androidx.compose.runtime.Composable
internal actual fun platformSystemBars(darkBackground: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    if (view.isInEditMode) return
    androidx.compose.runtime.SideEffect {
        val window = view.context.activity()?.window ?: return@SideEffect
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (darkBackground) 0 else light, light)
        } else {
            @Suppress("DEPRECATION")
            val light = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            val decor = window.decorView
            @Suppress("DEPRECATION")
            decor.systemUiVisibility = if (darkBackground) decor.systemUiVisibility and light.inv() else decor.systemUiVisibility or light
        }
    }
}

private tailrec fun android.content.Context.activity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.activity()
    else -> null
}

// Test tags as view resource ids in this window (UI Automator, Appium).
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal actual fun Modifier.platformTagsWindowRoot(): Modifier = semantics { testTagsAsResourceId = true }
