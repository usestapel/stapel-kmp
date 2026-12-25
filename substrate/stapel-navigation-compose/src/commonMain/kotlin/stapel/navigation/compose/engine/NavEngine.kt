package stapel.navigation.compose.engine

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.viewmodel.ViewModelStoreProvider
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreProvider
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.scene.DialogSceneStrategy
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import stapel.navigation.CapabilityKey
import stapel.navigation.EmbedSpec
import stapel.navigation.NavState
import stapel.navigation.Navigator
import stapel.navigation.WidthClass
import stapel.navigation.paneLayout
import stapel.navigation.panes
import stapel.navigation.Presentation
import stapel.navigation.ResolvedDestination
import stapel.navigation.ResolvedNav
import stapel.navigation.SectionRoute
import stapel.navigation.SlotId
import stapel.navigation.StackEntry
import stapel.navigation.StapelNavigator
import stapel.navigation.compose.EmbedContent
import stapel.navigation.compose.EmbedScopeImpl
import stapel.navigation.compose.LocalNavigator
import stapel.navigation.compose.LocalPaneLayout
import stapel.navigation.compose.PaneFrame
import stapel.navigation.PaneRole
import stapel.navigation.compose.LocalSwipeBackOptOuts
import stapel.navigation.compose.HistorySync
import stapel.navigation.compose.NavBackInterceptor
import stapel.navigation.compose.WebHistory
import stapel.navigation.compose.browserHistory
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.OverlayHost
import stapel.navigation.compose.ScreenContent
import stapel.navigation.compose.ScreenScope
import stapel.navigation.compose.SwipeBackOptOuts
import stapel.navigation.compose.swipeBack
import stapel.navigation.compose.swipeBackArmed
import stapel.navigation.compose.visibleTo

private const val SHEET = "stapel.presentation.sheet"
private const val ENTRY = "stapel.entry"

/** Owner key of an entry: its flow when it has one, else its uid. */
internal fun ownerKey(nav: ResolvedNav, entry: StackEntry): String =
    nav.destinationOf(entry.route)?.spec?.flow?.let { "flow:${it.value}" } ?: "entry:${entry.uid}"

/** Every entry on any stack (not only the visible ones): tab switches keep state alive. */
internal fun NavState.allEntries(): List<StackEntry> = tabStacks.values.flatten() + root + overlays

@Composable
internal fun NavEngine(
    navigator: StapelNavigator,
    contributions: List<NavContribution>,
    modifier: Modifier,
    capabilities: Set<CapabilityKey>,
    overlay: OverlayHost,
    unavailable: @Composable (ResolvedDestination, Set<CapabilityKey>) -> Unit,
    waiting: @Composable () -> Unit,
    section: @Composable (ResolvedDestination) -> Unit,
    width: WidthClass,
    listPaneWidth: Dp?,
    detailPlaceholder: @Composable () -> Unit,
    swipeBackEnabled: Boolean,
    paneFrame: PaneFrame,
    onSwipeBack: () -> Unit,
    webHistory: WebHistory?,
) {
    val state by navigator.state.collectAsState()
    val nav = navigator.nav
    val screens = remember(contributions) { contributions.flatMap { it.screens.entries }.associate { it.key to it.value } }
    val embeds = remember(contributions) { contributions.flatMap { it.embedContents.entries }.associate { it.key to it.value } }
    val saveable = rememberSaveableStateHolder()
    val stores = rememberViewModelStoreProvider(key = "stapel.navigation.entries")
    ReleaseLeftEntries(navigator, saveable, stores)

    // The panes are a pure image of the one stack: a width change re-splits it, it never moves an entry.
    val panes = state.panes(nav, twoPane = listPaneWidth != null)
    // What the navigator's pushes go by: in two panes a screen replaces the detail instead of stacking on it.
    SideEffect { navigator.twoPane = listPaneWidth != null }
    val optOuts = remember { SwipeBackOptOuts() }
    val requestBack = rememberBackChannel(navigator)
    FollowBrowserHistory(navigator, webHistory, requestBack)
    val armed = rememberUpdatedState {
        val top = state.top
        swipeBackArmed(
            width = width,
            hostEnabled = swipeBackEnabled,
            topOptedOut = top != null && optOuts.contains(top.uid),
            top = top?.let { nav.destinationOf(it.route)?.presentation },
            canGoBack = state.visible.size > 1,
        )
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val latestSwipeBack by rememberUpdatedState(onSwipeBack)

    CompositionLocalProvider(LocalNavigator provides navigator, LocalPaneLayout provides panes, LocalSwipeBackOptOuts provides optOuts) {
        val visible = state.visible
        if (visible.isEmpty()) {
            waiting()
            return@CompositionLocalProvider
        }
        val decorator = remember(saveable, stores) { entryDecorator(nav, saveable, stores) }
        val placeholder by rememberUpdatedState(detailPlaceholder)
        val listWidth = rememberUpdatedState(listPaneWidth)
        val frame = rememberUpdatedState(paneFrame)
        val tabRoot = rememberUpdatedState(state.selectedStack.firstOrNull())
        val shown = rememberUpdatedState(visible)
        val strategies = remember(overlay) {
            listOf(DialogSceneStrategy<StackEntry>(), SheetSceneStrategy(overlay), PaneSceneStrategy(nav, tabRoot, listWidth, frame) { placeholder() }, SinglePaneSceneStrategy())
                .map { ShownStackSceneStrategy(it, shown) }
        }
        NavDisplay(
            backStack = visible,
            modifier = modifier.swipeBack(rtl, armed = { armed.value() }, onBack = { latestSwipeBack(); requestBack() }),
            onBack = { navigator.back() },
            entryDecorators = listOf(decorator),
            sceneStrategies = strategies,
            entryProvider = { entry -> navEntry(entry, nav, navigator, screens, embeds, capabilities, unavailable, section) },
        )
    }
}

/**
 * The platform back channel (navigationevent): a back requested here reaches the same handlers as
 * Android back, the iOS edge swipe and desktop Esc — a screen's [NavBackInterceptor], a sheet, then
 * the display's pop. Without a dispatcher (a bare test host), or while no handler is enabled, it pops
 * the navigator directly: handlers follow the last applied composition, and a back requested before the
 * display has drawn the navigator's newer stack (a browser back right after two pushes in one frame)
 * would otherwise reach no one and be lost.
 */
@Composable
private fun rememberBackChannel(navigator: StapelNavigator): () -> Unit {
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val input = remember(dispatcher) { BackChannelInput() }
    DisposableEffect(dispatcher, input) {
        dispatcher?.addInput(input)
        onDispose { dispatcher?.removeInput(input) }
    }
    return remember(dispatcher, input, navigator) { { input.requestBack { navigator.back() } } }
}

/** A back input that knows whether any handler would receive it. */
internal class BackChannelInput : NavigationEventInput() {
    /** True while the dispatcher it was added to has an enabled handler (false before it is added). */
    var handled: Boolean = false
        private set

    override fun onHasEnabledHandlersChanged(hasEnabledHandlers: Boolean) {
        handled = hasEnabledHandlers
    }

    override fun onRemoved() {
        handled = false
    }

    /** A completed back through the dispatcher while a handler is enabled, else [unhandled]. */
    fun requestBack(unhandled: () -> Unit) {
        if (!handled) return unhandled()
        dispatchOnBackStarted(NavigationEvent())
        dispatchOnBackCompleted()
    }
}

/** In a page: the address and the browser's back / forward follow [navigator] ([HistorySync]). */
@Composable
private fun FollowBrowserHistory(navigator: StapelNavigator, config: WebHistory?, requestBack: () -> Unit) {
    val history = remember(config) { config?.let(::browserHistory) } ?: return
    val back by rememberUpdatedState(requestBack)
    val sync = remember(navigator, history) { HistorySync(history, navigator) { back() } }
    DisposableEffect(sync) {
        sync.start()
        val stop = history.listen(sync::onPop)
        onDispose { stop() }
    }
    LaunchedEffect(sync) { navigator.state.collect { sync.onState(it) } }
}

/** Clears saveable state and ViewModel stores of entries (and flows) that left every stack. */
@Composable
private fun ReleaseLeftEntries(navigator: StapelNavigator, saveable: SaveableStateHolder, stores: ViewModelStoreProvider) {
    val known = remember { HashSet<String>() }
    val knownOwners = remember { HashSet<String>() }
    LaunchedEffect(navigator, saveable, stores) {
        navigator.state.collect { s ->
            val entries = s.allEntries()
            val uids = entries.mapTo(HashSet()) { it.uid }
            val owners = entries.mapTo(HashSet()) { ownerKey(navigator.nav, it) }
            for (uid in known - uids) saveable.removeState(uid)
            for (owner in knownOwners - owners) stores.clearKey(owner)
            known.clear(); known += uids
            knownOwners.clear(); knownOwners += owners
        }
    }
}

private fun entryDecorator(nav: ResolvedNav, saveable: SaveableStateHolder, stores: ViewModelStoreProvider): NavEntryDecorator<StackEntry> =
    NavEntryDecorator(
        // Lifetime is decided by the navigation state (ReleaseLeftEntries), not by the visible list:
        // an entry of a tab that is not selected leaves the display but keeps its state.
        onPop = { },
        decorate = { entry ->
            saveable.SaveableStateProvider(entry.contentKey) {
                val key = entry.metadata[OWNER_KEY] as String
                val owner = rememberViewModelStoreOwner(key, stores)
                CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { entry.Content() }
            }
        },
    )

private const val OWNER_KEY = "stapel.owner"

private fun navEntry(
    entry: StackEntry,
    nav: ResolvedNav,
    navigator: StapelNavigator,
    screens: Map<stapel.navigation.DestinationId, ScreenContent>,
    embeds: Map<stapel.navigation.EmbedId, EmbedContent>,
    capabilities: Set<CapabilityKey>,
    unavailable: @Composable (ResolvedDestination, Set<CapabilityKey>) -> Unit,
    section: @Composable (ResolvedDestination) -> Unit,
): NavEntry<StackEntry> {
    val destination = nav.destinationOf(entry.route)
    val metadata = buildMap<String, Any> {
        put(OWNER_KEY, ownerKey(nav, entry))
        put(ENTRY, entry)
        when (destination?.presentation) {
            Presentation.Dialog -> putAll(DialogSceneStrategy.dialog())
            Presentation.Sheet -> put(SHEET, Presentation.Sheet)
            else -> Unit
        }
    }
    return NavEntry(key = entry, contentKey = entry.uid, metadata = metadata) {
        // The screen's navigator says which entry asks, so a push knows the pane it came from.
        val bound = remember(navigator, entry.uid) { navigator.boundTo(entry.uid) }
        val scope = ScreenScopeImpl(bound, destination!!, entry, nav, embeds, navigator)
        val missing = destination.spec?.requires.orEmpty() - capabilities
        val content = screens[destination.id]
        CompositionLocalProvider(LocalNavigator provides bound) {
            when {
                missing.isNotEmpty() -> unavailable(destination, missing)
                content != null -> scope.content(entry.route)
                entry.route is SectionRoute -> section(destination)
                else -> unavailable(destination, emptySet())
            }
        }
    }
}

internal class ScreenScopeImpl(
    override val navigator: Navigator,
    override val destination: ResolvedDestination,
    override val entry: StackEntry,
    private val nav: ResolvedNav,
    private val embeds: Map<stapel.navigation.EmbedId, EmbedContent>,
    private val app: Navigator,
) : ScreenScope {
    @Composable
    override fun PageSlot(slot: SlotId, modifier: Modifier) {
        val auth = (navigator as? StapelNavigator)?.state?.collectAsState()?.value?.auth
        val address = remember(entry) { nav.addressOf(entry.route)?.path.orEmpty() }
        for (spec in nav.embeds) {
            if (spec.slot != slot || spec.scope != destination.id) continue
            if (auth != null && !visibleTo(spec, auth)) continue
            val content = embeds[spec.id] ?: continue
            // Another library's embed: the app's navigator, bound to no screen.
            CompositionLocalProvider(LocalNavigator provides app) { EmbedScopeImpl(app, spec, paramsFor(spec, address)).content() }
        }
    }

    private fun paramsFor(spec: EmbedSpec, address: Map<String, String>): Map<String, String> =
        spec.routeParams.mapNotNull { (embedParam, routeParam) -> address[routeParam]?.let { embedParam to it } }.toMap()
}

/**
 * Lets a scene claim its entries only while the shown stack is the one it was computed from.
 *
 * The display renders each entry in one scene: walking the scenes it knows in z-order (descending
 * on a push, ascending on a pop), each claims its entries and the later ones skip them. It forgets
 * the scenes it is no longer showing only after observing a running transition, and a transition
 * that takes no time (desktop and web, where scene transitions are `None`; animations turned off)
 * settles within a frame, so the scenes it has shown stay in that walk. A pop gives the target the
 * outgoing scene's z-index minus one, so after a tab switch (which raised the tab root's z-index) an
 * old scene holding the tab root sorts first, claims the root, and the shown scene draws nothing.
 * A scene of a stack that is no longer shown therefore claims nothing: the shown scene and the
 * scenes behind it (predictive back) are computed from the shown stack and keep their claims.
 * Overlay scenes are passed through: the display drops them once they have left.
 */
private class ShownStackSceneStrategy(
    private val inner: SceneStrategy<StackEntry>,
    private val shown: State<List<StackEntry>>,
) : SceneStrategy<StackEntry> {
    override fun SceneStrategyScope<StackEntry>.calculateScene(entries: List<NavEntry<StackEntry>>): Scene<StackEntry>? {
        val scene = with(inner) { calculateScene(entries) } ?: return null
        return if (scene is OverlayScene) scene else ShownStackScene(scene, shown.value, shown)
    }
}

private class ShownStackScene(
    private val inner: Scene<StackEntry>,
    private val stack: List<StackEntry>,
    private val shown: State<List<StackEntry>>,
) : Scene<StackEntry> {
    override val key: Any get() = inner.key
    override val entries: List<NavEntry<StackEntry>> get() = if (shown.value == stack) inner.entries else emptyList()
    override val previousEntries: List<NavEntry<StackEntry>> get() = inner.previousEntries
    override val content: @Composable () -> Unit get() = inner.content
    override val metadata: Map<String, Any> get() = inner.metadata

    override fun equals(other: Any?): Boolean = other is ShownStackScene && other.inner == inner

    override fun hashCode(): Int = inner.hashCode()
}

/** Shows a [Presentation.Sheet] entry through the [overlay] host above the entries below it. */
private class SheetSceneStrategy(private val overlay: OverlayHost) : SceneStrategy<StackEntry> {
    override fun SceneStrategyScope<StackEntry>.calculateScene(entries: List<NavEntry<StackEntry>>): Scene<StackEntry>? {
        val last = entries.lastOrNull() ?: return null
        if (last.metadata[SHEET] == null) return null
        return SheetScene(last, entries.dropLast(1), overlay, onBack)
    }
}

private class SheetScene(
    private val entry: NavEntry<StackEntry>,
    override val previousEntries: List<NavEntry<StackEntry>>,
    private val overlay: OverlayHost,
    private val onBack: () -> Unit,
) : OverlayScene<StackEntry> {
    override val key: Any = entry.contentKey
    override val entries: List<NavEntry<StackEntry>> = listOf(entry)
    override val overlaidEntries: List<NavEntry<StackEntry>> = previousEntries
    override val content: @Composable () -> Unit = {
        // The display's own back handler only sees the scene underneath; the sheet handles back itself
        // (as the dialog window does for a dialog).
        NavBackInterceptor(enabled = true, onBack = onBack)
        overlay(Presentation.Sheet, onBack) { entry.Content() }
    }

    override fun equals(other: Any?): Boolean =
        other is SheetScene && other.entry == entry && other.previousEntries == previousEntries

    override fun hashCode(): Int = entry.hashCode() * 31 + previousEntries.hashCode()
}

/**
 * Two panes from the pure split ([paneLayout]): the top of the list part and the top of the detail
 * part (or the list alone) form one scene whenever the shown stack has a list part and nothing
 * drawn over it — at every width. Wide ([listWidth] non-null) it draws the list in a fixed-width
 * pane beside the detail (or [placeholder]); narrow it draws only the top one. Wide, the scene is keyed
 * by the list alone, so the detail changes in place; narrow, by both tops. Crossing the breakpoint is one
 * scene change and changes no navigation state. The engine keeps each entry's content movable (measured: Navigation 3
 * 1.2.0's scene setup decorator wraps entries in `movableContentOf`), so moving between a pane and
 * the full screen keeps even plain `remember` state (UI test counts the births). Back and deep links need nothing of their own:
 * popping the one stack pops the detail first, then clears it, then reaches the list.
 */
private class PaneSceneStrategy(
    private val nav: ResolvedNav,
    private val tabRoot: State<StackEntry?>,
    private val listWidth: State<Dp?>,
    private val frame: State<PaneFrame>,
    private val placeholder: @Composable () -> Unit,
) : SceneStrategy<StackEntry> {
    override fun SceneStrategyScope<StackEntry>.calculateScene(entries: List<NavEntry<StackEntry>>): Scene<StackEntry>? {
        if (entries.isEmpty()) return null
        val split = paneLayout(entries.map { it.metadata[ENTRY] as StackEntry }, tabRoot.value, nav, twoPane = true)
        if (!split.twoPane || split.above.isNotEmpty()) return null
        val list = entries[split.list.size - 1]
        val detail = if (split.detail.isEmpty()) null else entries.last()
        return PaneScene(list, detail, entries.dropLast(1), listWidth, frame, placeholder)
    }
}

private class PaneScene(
    private val list: NavEntry<StackEntry>,
    private val detail: NavEntry<StackEntry>?,
    override val previousEntries: List<NavEntry<StackEntry>>,
    private val listWidth: State<Dp?>,
    private val frame: State<PaneFrame>,
    private val placeholder: @Composable () -> Unit,
) : Scene<StackEntry> {
    // Side by side the scene is the list's: opening, replacing or clearing the detail redraws the one scene in
    // place (a scene per detail would leave every earlier one in the display's walk, each still holding the list
    // entry). One pane at a time it is keyed by both tops, so a drill and a back are scene transitions.
    override val key: Any = if (listWidth.value != null) "panes:" + list.contentKey else "panes:" + list.contentKey + ":" + detail?.contentKey
    override val entries: List<NavEntry<StackEntry>> = listOfNotNull(list, detail)
    override val content: @Composable () -> Unit = {
        val draw: @Composable (NavEntry<StackEntry>) -> Unit = { e -> e.Content() }
        val width = listWidth.value
        if (width != null) {
            Row(Modifier.fillMaxSize()) {
                val wrap = frame.value
                Box(Modifier.width(width).fillMaxHeight()) { wrap(PaneRole.List, list.metadata[ENTRY] as StackEntry) { draw(list) } }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    wrap(PaneRole.Detail, detail?.metadata?.get(ENTRY) as StackEntry?) { if (detail != null) draw(detail) else placeholder() }
                }
            }
        } else {
            Box(Modifier.fillMaxSize()) { draw(detail ?: list) }
        }
    }

    override fun equals(other: Any?): Boolean =
        other is PaneScene && other.list == list && other.detail == detail && other.previousEntries == previousEntries

    override fun hashCode(): Int = (list.hashCode() * 31 + detail.hashCode()) * 31 + previousEntries.hashCode()
}
