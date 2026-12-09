package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * What the window's system bars (status and navigation bar icons) are drawn against: the outermost
 * [StapelTheme]'s mode, unless a surface composed under it asks otherwise with [StapelSystemBars]; the
 * latest request still composed wins, and the theme's mode returns when it leaves.
 */
internal class SystemBarRequests {
    private class Request(var darkBackground: Boolean)

    private val requests = mutableStateListOf<Request>()

    /** The newest request's background, or null when none is composed. */
    val darkBackground: Boolean? get() = requests.lastOrNull()?.darkBackground

    fun add(darkBackground: Boolean): Any = Request(darkBackground).also { requests += it }

    fun update(handle: Any, darkBackground: Boolean) {
        val index = requests.indexOfFirst { it === handle }
        if (index < 0 || requests[index].darkBackground == darkBackground) return
        // Set in place (the handle keeps its identity and its turn); the write is what tells readers.
        requests[index] = (handle as Request).also { it.darkBackground = darkBackground }
    }

    fun remove(handle: Any) {
        requests.removeAll { it === handle }
    }
}

internal val LocalSystemBarRequests = staticCompositionLocalOf<SystemBarRequests?> { null }

/**
 * While composed, the window's system bar icons are drawn for a [darkBackground] (light icons) or a light
 * one (dark icons) instead of the app theme's mode: a full-window surface whose own background does not
 * follow the theme, such as [StapelMediaViewer]'s backdrop, calls it. Outside a [StapelTheme], and on
 * platforms whose bars the app does not style from Compose (desktop, iOS for now), it does nothing.
 */
@Composable
public fun StapelSystemBars(darkBackground: Boolean) {
    val requests = LocalSystemBarRequests.current ?: return
    val handle = remember(requests) { requests.add(darkBackground) }
    SideEffect { requests.update(handle, darkBackground) }
    DisposableEffect(requests, handle) { onDispose { requests.remove(handle) } }
}

/** Applies the newest request, else the theme's mode, to the window's bars (the outermost theme only). */
@Composable
internal fun RootSystemBars(requests: SystemBarRequests, themeDark: Boolean) {
    platformSystemBars(requests.darkBackground ?: themeDark)
}

/** Draws the window's system bar icons for a dark (light icons) or light (dark icons) background. */
@Composable
internal expect fun platformSystemBars(darkBackground: Boolean)
