package stapel.navigation.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import stapel.navigation.CapabilityKey
import stapel.navigation.DeepLinkConfig
import stapel.navigation.DeepLinkResolver
import stapel.navigation.ExternalUris
import stapel.navigation.NavAuthSource
import stapel.navigation.NavOverrides
import stapel.navigation.NavPolicy
import stapel.navigation.NavStateCodec
import stapel.navigation.PaneMetrics
import stapel.navigation.PaneRole
import stapel.navigation.Presentation
import stapel.navigation.ResolvedDestination
import stapel.navigation.StackEntry
import stapel.navigation.StapelNavigator
import stapel.navigation.WidthClass
import stapel.navigation.compose.engine.NavEngine
import stapel.navigation.resolveNav
import stapel.runtime.LogLevel
import stapel.runtime.StapelLogger
import stapel.runtime.platformLogger

/**
 * Draws a modal overlay ([Presentation.Sheet]) around `content`; `onDismiss` pops it. The shell
 * supplies a skinned one; [DefaultOverlay] is a Material-free fallback.
 */
public typealias OverlayHost = @Composable (presentation: Presentation, onDismiss: () -> Unit, content: @Composable () -> Unit) -> Unit

// The unskinned fallback's scrim: this layer sees no theme (stapel-navigation-compose has no tokens); the shell's is themed.
@Suppress("StapelRawColor")
private val FallbackScrim: Color = Color.Black.copy(alpha = 0.32f)

/** A scrim and the content aligned to the bottom: the unskinned sheet. Tapping the scrim dismisses it. */
public val DefaultOverlay: OverlayHost = { _, onDismiss, content ->
    Box(
        Modifier.fillMaxSize()
            .background(FallbackScrim)
            // A scrim tap dismisses the layer: closing it is not a decision, and this unskinned fallback has no analytics seam.
            .pointerInput(onDismiss) { @Suppress("StapelUntrackedInteraction") detectTapGestures { onDismiss() } }
            .semantics { onClick(label = "Dismiss") { onDismiss(); true } },
        contentAlignment = Alignment.BottomCenter,
    ) {
        // Taps on the sheet itself must not reach the scrim.
        Box(Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures { } }) { content() }
    }
}

/**
 * Creates the app's navigator from the installed [contributions], saved and restored with the
 * process (the state is encoded with the contributions' route serializers). With [deepLinks], links
 * offered to `ExternalUris` are opened. [logger] is told of a dropped push.
 */
@Composable
public fun rememberStapelNavigator(
    contributions: List<NavContribution>,
    policy: NavPolicy,
    auth: NavAuthSource,
    deepLinks: DeepLinkConfig? = null,
    overrides: NavOverrides = NavOverrides(),
    logger: StapelLogger = remember { platformLogger(LogLevel.Info) },
): StapelNavigator {
    // Keyed by the overrides' content: a caller recomposing with an equal (new) NavOverrides, like the
    // default argument, must not rebuild the navigation and reset the navigator.
    val nav = remember(contributions, overrides.byId, overrides.icons) { resolveNav(contributions.map { it.manifest }, overrides) }
    val codec = remember(nav) { NavStateCodec(nav.manifests) }
    val links = remember(nav, deepLinks) { deepLinks?.let { DeepLinkResolver(nav, it) } }
    val scope = rememberCoroutineScope()
    val navigator = rememberSaveable(
        nav, policy, links,
        saver = Saver<StapelNavigator, String>(
            save = { codec.encode(it.state.value) },
            restore = { StapelNavigator(nav, policy, auth, scope, links, initial = codec.decode(it), logger = logger) },
        ),
    ) { StapelNavigator(nav, policy, auth, scope, links, logger = logger) }
    if (links != null) {
        LaunchedEffect(navigator) { ExternalUris.incoming.collect { navigator.open(it) } }
    }
    return navigator
}

/**
 * Renders the visible stack of [navigator] with the screens of [contributions].
 *
 * Every entry gets its own saveable state and `ViewModelStoreOwner` (destinations that share a
 * `FlowId` share one), kept while the entry is on any stack — tab switches keep them — and cleared
 * when it leaves the last one. Back from the platform (Android back, iOS edge swipe, desktop Esc)
 * pops through the navigator.
 *
 * @param capabilities platform capabilities present; a destination requiring others shows [unavailable].
 * @param unavailable names a destination that cannot be shown and why (never a blank screen).
 * @param waiting shown while the navigation state is empty (auth unresolved at start).
 * @param overlay draws sheets.
 * @param section draws a container root (`account.root`, `admin.root`): by default its children as
 *   plain rows; the shell supplies a skinned section screen.
 * @param width the window's width class (the shell passes the token breakpoint's). From
 *   [WidthClass.Tablet] up the shown stack is drawn in two panes (see `PaneLayout`): the tab root
 *   and the `PaneRole.List` destinations above it in a fixed-width list pane on the start side
 *   ([PaneMetrics]), what was drilled into from there in the detail pane beside it, with its own
 *   back stack; a cover, dialog or sheet over both. On a phone each is a full screen. The stack is
 *   the same either way, so back, deep links and entry state behave alike and survive a width
 *   change without any migration.
 * @param detailPlaceholder fills the detail pane while it is empty (wide only).
 * @param windowWidth the window's width, which picks the list pane's width ([PaneMetrics]);
 *   unspecified = the platform window's.
 * @param swipeBack on a phone, a horizontal swipe from anywhere on a screen that has one below it
 *   goes back (start → end, mirrored in RTL), through the same back channel as platform back.
 *   False turns it off for the whole host; a screen opts out with `DisableSwipeBack`.
 * @param paneFrame wraps each pane of a two-pane layout (wide only): the list pane with its top entry,
 *   the detail pane with its top entry or null while the placeholder shows. A host draws per-pane
 *   chrome there (a top bar each); the default draws the pane's content as it is.
 * @param onSwipeBack told once per recognised swipe back, before it goes back (the shell records it as
 *   an analytics event; platform back is not reported here).
 * @param webHistory in a browser, how the address bar and the back / forward buttons follow the
 *   navigation (see [WebHistory]; `WebHistory()` is hash addresses, for static hosting). Off (null) by
 *   default: the page's history belongs to one host, the app's (the web app template turns it on), never
 *   to a nested or test host. Ignored on Android, iOS and desktop.
 */
@Composable
public fun StapelNavHost(
    navigator: StapelNavigator,
    contributions: List<NavContribution>,
    modifier: Modifier = Modifier,
    capabilities: Set<CapabilityKey> = emptySet(),
    overlay: OverlayHost = DefaultOverlay,
    unavailable: @Composable (destination: ResolvedDestination, missing: Set<CapabilityKey>) -> Unit,
    waiting: @Composable () -> Unit,
    section: @Composable (destination: ResolvedDestination) -> Unit = { DefaultSection(navigator, it) },
    width: WidthClass = WidthClass.Phone,
    detailPlaceholder: @Composable () -> Unit = {},
    windowWidth: Dp = Dp.Unspecified,
    swipeBack: Boolean = true,
    paneFrame: PaneFrame = PlainPaneFrame,
    onSwipeBack: () -> Unit = {},
    webHistory: WebHistory? = null,
) {
    val window = if (windowWidth.isSpecified) {
        windowWidth
    } else {
        with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    }
    val listPaneWidth = PaneMetrics.listPaneWidthDp(width, window.value)?.dp
    NavEngine(navigator, contributions, modifier, capabilities, overlay, unavailable, waiting, section, width, listPaneWidth, detailPlaceholder, swipeBack, paneFrame, onSwipeBack, webHistory)
}

/**
 * Wraps one pane of a two-pane layout: `pane` is `PaneRole.List` or `PaneRole.Detail`, `entry` the
 * entry the pane draws (null for an empty detail pane, which shows the placeholder), `content` the
 * pane's content, to be drawn exactly once.
 */
public typealias PaneFrame = @Composable (pane: PaneRole, entry: StackEntry?, content: @Composable () -> Unit) -> Unit

/** The default [PaneFrame]: the content as it is. */
public val PlainPaneFrame: PaneFrame = { _, _, content -> content() }

/** Unskinned section screen: one row per child, opening it. */
@Composable
private fun DefaultSection(navigator: StapelNavigator, destination: ResolvedDestination) {
    val screen = LocalNavigator.current
    Column {
        for (child in destination.children) {
            val route = navigator.nav.defaultRoute(child.id) ?: continue
            // The unskinned fallback below every skin (no analytics seam at this layer); the shell's SectionScreen records the open.
            @Suppress("StapelUntrackedInteraction")
            BasicText(child.labelKey, Modifier.clickable { screen.navigate(route) })
        }
    }
}
