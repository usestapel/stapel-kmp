package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@JsFun("(q) => typeof matchMedia === 'function' && matchMedia(q).matches")
private external fun mediaMatches(query: String): Boolean

@JsFun(
    """(q, cb) => {
        if (typeof matchMedia !== 'function') return () => {};
        const list = matchMedia(q);
        const h = (e) => cb(!!e.matches);
        if (list.addEventListener) list.addEventListener('change', h); else list.addListener(h);
        return () => { if (list.removeEventListener) list.removeEventListener('change', h); else list.removeListener(h); };
    }""",
)
private external fun watchMedia(query: String, onChange: (Boolean) -> Unit): JsAny

@JsFun("(remove) => remove()")
private external fun callRemover(remove: JsAny)

@JsFun("(scheme) => { if (typeof document !== 'undefined') document.documentElement.style.colorScheme = scheme; }")
private external fun setColorScheme(scheme: String)

/** The primary pointer is a finger (phones, tablets) rather than a mouse or a pen. */
internal const val COARSE_POINTER: String = "(pointer: coarse)"

/** The person asked the OS for less motion. */
internal const val REDUCED_MOTION: String = "(prefers-reduced-motion: reduce)"

/** A media query's match as composition state, updated by the browser's `change` events. */
@Composable
internal fun mediaQuery(query: String): Boolean {
    val state = remember(query) { mutableStateOf(mediaMatches(query)) }
    DisposableEffect(query) {
        state.value = mediaMatches(query)
        val remover = watchMedia(query) { state.value = it }
        onDispose { callRemover(remover) }
    }
    val matches by state
    return matches
}

/** Touch when the primary pointer is coarse (`(pointer: coarse)`), read when asked. */
internal actual val platformInput: StapelInput
    get() = if (mediaMatches(COARSE_POINTER)) StapelInput.Touch else StapelInput.Pointer

// A tablet that gets a mouse, a laptop that folds into a tablet: the primary pointer can change.
@Composable
internal actual fun observedPlatformInput(): StapelInput =
    if (mediaQuery(COARSE_POINTER)) StapelInput.Touch else StapelInput.Pointer

// WCAG 2.5.5 (target size, enhanced): 44 CSS px, the same floor as iOS.
internal actual val platformMinTouchTarget: Dp = 44.dp

// `prefers-reduced-motion`, followed live: the OS setting can change while the page is open.
@Composable
internal actual fun platformReduceMotion(): Boolean = mediaQuery(REDUCED_MOTION)

// A page has no system bars; the nearest equivalent is the document's `color-scheme`, which the browser
// uses for its own chrome inside the page (scrollbars, form controls, the overscroll background).
// `<meta name="theme-color">` would need the surface colour, which this seam does not carry.
@Composable
internal actual fun platformSystemBars(darkBackground: Boolean) {
    SideEffect { setColorScheme(if (darkBackground) "dark" else "light") }
}

// No view resource ids outside Android: test tags reach the platform tree as they are.
internal actual fun androidx.compose.ui.Modifier.platformTagsWindowRoot(): androidx.compose.ui.Modifier = this
