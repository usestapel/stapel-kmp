package stapel.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState

/**
 * The window-level overlays of a host ([StapelOverlayHost]): full-window content screens put above
 * everything the host draws — both panes, the app's bars and rail — while they are composed
 * ([StapelOverlay]). Topmost last.
 */
@Stable
public class StapelOverlayHostState {
    internal val entries = mutableStateListOf<OverlayEntry>()

    /** True while at least one overlay is up (the host turns gestures under it off, e.g. swipe back). */
    public val active: Boolean get() = entries.isNotEmpty()

    /** Number of overlays up. */
    public val count: Int get() = entries.size

    /** Platform back: closes the topmost overlay that takes back; false when none does. */
    public fun back(): Boolean {
        val top = entries.lastOrNull { it.onBack.value != null } ?: return false
        top.onBack.value?.invoke()
        return true
    }
}

internal class OverlayEntry(
    val content: State<@Composable () -> Unit>,
    val onBack: State<(() -> Unit)?>,
    val locals: State<CompositionLocalContext>,
)

/** The overlay host of the current window; null = none (content is drawn in place). */
public val LocalStapelOverlayHost: ProvidableCompositionLocal<StapelOverlayHostState?> = staticCompositionLocalOf { null }

/**
 * A window-level overlay host: draws [content] and, above it, every [StapelOverlay] composed inside
 * it, each filling the host. Put it at the root of a window (the app shell does): an overlay then
 * covers every pane and every bar, and gets the window's insets unconsumed.
 *
 * Back: while an overlay is up, the platform back (Android back, the iOS edge swipe, Esc) reaches the
 * topmost overlay's `onBack` before any other handler (the host registers at the navigation event
 * dispatcher's overlay priority).
 */
@Composable
public fun StapelOverlayHost(
    modifier: Modifier = Modifier,
    state: StapelOverlayHostState = remember { StapelOverlayHostState() },
    content: @Composable () -> Unit,
) {
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    if (dispatcher != null) {
        val handler = remember(state) { OverlayBackHandler(state) }
        DisposableEffect(dispatcher, handler) {
            dispatcher.addHandler(handler, NavigationEventDispatcher.PRIORITY_OVERLAY)
            onDispose { handler.remove() }
        }
        val takesBack = state.entries.any { it.onBack.value != null }
        SideEffect { handler.isBackEnabled = takesBack }
    }
    Box(modifier) {
        CompositionLocalProvider(LocalStapelOverlayHost provides state) { content() }
        for (entry in state.entries) {
            key(entry) {
                CompositionLocalProvider(entry.locals.value) { entry.content.value() }
            }
        }
    }
}

private class OverlayBackHandler(private val state: StapelOverlayHostState) :
    NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, false) {
    override fun onBackCompleted() {
        state.back()
    }
}

/**
 * Full-window [content] while this is composed: drawn by the window's [StapelOverlayHost] above both
 * panes and the app's chrome, with the composition locals of the caller (theme, strings, images); it
 * leaves when the caller leaves the composition. Without a host in the tree (a screen hosted bare, a
 * test, a story) it is drawn here, in place — never nothing. [content] fills what it is given (the
 * window, or the caller's box in place).
 *
 * @param onBack called by the platform back while this is the topmost overlay (null: back passes).
 */
@Composable
public fun StapelOverlay(onBack: (() -> Unit)?, content: @Composable () -> Unit) {
    val host = LocalStapelOverlayHost.current
    if (host == null) {
        if (onBack != null && LocalNavigationEventDispatcherOwner.current != null) {
            val back = rememberNavigationEventState(NavigationEventInfo.None)
            NavigationBackHandler(state = back, isBackEnabled = true, onBackCompleted = onBack)
        }
        content()
        return
    }
    val latestContent = rememberUpdatedState(content)
    val latestBack = rememberUpdatedState(onBack)
    val locals = rememberUpdatedState(currentCompositionLocalContext)
    val entry = remember(host) { OverlayEntry(latestContent, latestBack, locals) }
    DisposableEffect(host, entry) {
        host.entries += entry
        onDispose { host.entries -= entry }
    }
}
