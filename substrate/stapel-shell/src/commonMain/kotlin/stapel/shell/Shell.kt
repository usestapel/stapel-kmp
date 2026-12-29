package stapel.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalLayoutDirection
import stapel.navigation.PaneLayout
import stapel.navigation.PaneMetrics
import stapel.navigation.PaneRole
import stapel.navigation.StackEntry
import stapel.navigation.compose.PaneFrame
import stapel.navigation.compose.PlainPaneFrame
import stapel.ui.skin.IconButtonSpec
import stapel.ui.skin.LocalStapelTopChromeInset
import stapel.ui.skin.SkinChrome
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.skin.SkinChromeKey
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import stapel.navigation.CapabilityKey
import stapel.navigation.DestinationId
import stapel.navigation.EmbedSpec
import stapel.navigation.GuardDecision
import stapel.navigation.NavIcon
import stapel.navigation.NavState
import stapel.navigation.Presentation
import stapel.navigation.ResolvedDestination
import stapel.navigation.StapelNavigator
import stapel.navigation.WidthClass
import stapel.navigation.panes
import stapel.navigation.compose.EmbedSlot
import stapel.navigation.compose.LocalNavigator
import stapel.navigation.compose.OverlayHost
import stapel.navigation.compose.StapelNavHost
import stapel.navigation.compose.rememberStapelNavigator
import stapel.ui.StapelIcon
import stapel.ui.StapelIconButton
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelListItem
import stapel.ui.STAPEL_STATUS_BAR_SCRIM_TAG
import stapel.ui.StapelAvatar
import stapel.ui.StapelNavigationBar
import stapel.ui.StapelNavigationRail
import stapel.ui.rememberTrack
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelBanner
import stapel.ui.StapelSurface
import stapel.ui.LocalStapelChromeTitle
import stapel.ui.StapelChromeTitle
import stapel.ui.StapelOverlayHost
import stapel.ui.StapelOverlayHostState
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.StapelTone
import stapel.ui.skin.BadgeSpec
import stapel.ui.skin.ElevationStep
import stapel.ui.skin.NavigationItemSpec
import stapel.ui.skin.NavigationSpec

/** Test tags of the shell's own parts (stable, for app UI tests). */
public object ShellTags {
    /** The phone bottom bar. */
    public const val BottomBar: String = "stapel.shell.bar"

    /** The tablet rail. */
    public const val Rail: String = "stapel.shell.rail"

    /** The desktop drawer. */
    public const val Drawer: String = "stapel.shell.drawer"

    /** The top bar (one bar over the window: a phone, or a cover over both panes). */
    public const val TopBar: String = "stapel.shell.topbar"

    /** The list pane's own top bar (two panes). */
    public const val ListTopBar: String = "stapel.shell.topbar.list"

    /** The detail pane's own top bar (two panes). */
    public const val DetailTopBar: String = "stapel.shell.topbar.detail"

    /** The app's one action beside the navigation ([ShellConfig.action]). */
    public const val Action: String = "stapel.shell.action"

    /** The tag of the primary navigation's item for destination [id] (bar and rail). */
    public fun navItem(id: String): String = "stapel.shell.nav.$id"

    /** The top bar's title text. */
    public const val Title: String = "stapel.shell.topbar.title"

    /** The top bar's line under the title (what the hosted screen published with its title). */
    public const val Subtitle: String = "stapel.shell.topbar.subtitle"

    /** The phone "More" sheet. */
    public const val MoreSheet: String = "stapel.shell.more"

    /** The wait screen (auth unresolved). */
    public const val Waiting: String = "stapel.shell.waiting"

    /** A refusal the shell names (no mandate, sign-in unavailable). */
    public const val Refusal: String = "stapel.shell.refusal"

    /** The placeholder of a destination that cannot be shown. */
    public const val Unavailable: String = "stapel.shell.unavailable"

    /** The area between the chrome where screens are drawn. */
    public const val Content: String = "stapel.shell.content"

    /** The detail pane's placeholder while a list is shown without a detail (wide windows). */
    public const val DetailPlaceholder: String = "stapel.shell.detail_placeholder"
}

private val LocalShellLabel = staticCompositionLocalOf<@Composable (String) -> String> { { it } }

/**
 * The app shell: creates the navigator from [config] and draws chrome + navigation host.
 *
 * @param windowInsets the insets the chrome keeps clear (status and navigation bars, display
 *   cutout); see the other overload.
 */
@Composable
public fun StapelShell(config: ShellConfig, modifier: Modifier = Modifier, windowInsets: WindowInsets = ShellDefaults.windowInsets) {
    val navigator = rememberStapelNavigator(config.contributions, config.policy, config.auth, config.deepLinks, config.overrides)
    StapelShell(navigator, config, modifier, windowInsets)
}

/** Defaults of [StapelShell]. */
public object ShellDefaults {
    /** System bars and display cutout: what the chrome keeps clear. The keyboard is left to the screens. */
    public val windowInsets: WindowInsets
        @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)
}

/**
 * The app shell around an existing [navigator] (an app that keeps it, a test).
 *
 * Insets: each chrome keeps [windowInsets] clear on the sides it touches and consumes them for the
 * content, so a screen's own safe-area padding (`StapelPage`) is not applied twice — top bar: top
 * and both sides; bottom bar: bottom and both sides; rail / drawer: start, top and bottom (the top
 * bar beside it then takes only the top and the end). Sides no chrome touches (the bottom without a
 * bar, the keyboard) stay with the screen.
 */
@Composable
public fun StapelShell(
    navigator: StapelNavigator,
    config: ShellConfig,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = ShellDefaults.windowInsets,
) {
    CompositionLocalProvider(LocalShellLabel provides config.label, LocalNavigator provides navigator) {
        val state by navigator.state.collectAsState()
        val size = StapelTheme.layout.sizeClass
        val width = size.toWidthClass()
        val skinChrome = StapelTheme.skin.extension(SkinChromeKey)
        val barWhenWide = when (config.wideLayout) {
            WideLayout.ListDetail -> skinChrome.floatingNavigation
            WideLayout.FullScreen -> true
            WideLayout.SidePanel -> false
        }
        // One full-width screen is a phone's stack at any width: panes, back and the swipe back go by this.
        val stackWidth = if (config.wideLayout == WideLayout.FullScreen) WidthClass.Phone else width
        val rendered = slotsRendered(config.template, size, barWhenWide)
        // One stack, split by width: in two panes the list side keeps the primary navigation while a
        // drilled screen is open beside it; only a cover, dialog or sheet over both panes hides it.
        // On a phone (and full screen) a drilled screen takes the whole window: the primary navigation is hidden until
        // the person is back at the tab's root (a composer or a form must not sit under the bar).
        val panes = state.panes(navigator.nav, twoPane = stackWidth != WidthClass.Phone)
        val drilled = state.panes(navigator.nav, twoPane = true).detail.isNotEmpty()
        val chromeShown = state.tabHostActive &&
            if (panes.twoPane) panes.above.isEmpty() else state.root.isEmpty() && state.overlays.isEmpty() && !drilled
        val chrome = if (chromeShown) chromeFor(config.template, size, barWhenWide) else Chrome.None
        val embedFilter: (EmbedSpec) -> Boolean = { spec ->
            spec.slot in rendered && spec.id in config.slots.filled[spec.slot].orEmpty() && (spec.widths == null || width in spec.widths!!)
        }
        var moreOpen by rememberSaveable { mutableStateOf(false) }
        val badges = badgeCounts(config)
        val chromeTitle = remember { StapelChromeTitle() }

        val side = windowInsets.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)
        val hasSide = chrome == Chrome.Rail || chrome == Chrome.Drawer
        val topBarShown = topBarShown(navigator, state)
        // In two panes each pane has a bar of its own (its title, its back); one bar spans the
        // window only for a single pane, or for a cover over both panes.
        val perPane = topBarShown && panes.twoPane && panes.above.isEmpty()
        val bottomBarShown = chrome == Chrome.BottomBar
        // A floating bar in two panes lies over the list pane alone; the detail pane keeps its own bottom inset.
        val barInListPane = bottomBarShown && perPane && skinChrome.floatingNavigation
        val contentConsumes = when {
            topBarShown && bottomBarShown && !barInListPane -> windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical)
            topBarShown -> windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
            bottomBarShown -> windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
            else -> WindowInsets(0, 0, 0, 0)
        }

        // Window-level overlays (a full-screen media viewer) sit above both panes and every bar, with the
        // window's insets unconsumed; the phone swipe back is off while one is up.
        val overlays = remember { StapelOverlayHostState() }
        StapelOverlayHost(modifier.fillMaxSize(), overlays) {
        BoxWithConstraints(Modifier.fillMaxSize().background(StapelTheme.colors.surface)) {
            // The shell fills the window: its width picks the list pane's width (PaneMetrics).
            val windowWidth = maxWidth
            Row(Modifier.fillMaxSize()) {
                when (chrome) {
                    Chrome.Rail -> Column(Modifier.fillMaxHeight().windowInsetsPadding(side).testTag(ShellTags.Rail)) {
                        EmbedSlot(Slots.SidenavHead, navigator, config.contributions, filter = embedFilter)
                        StapelNavigationRail(navigationSpec(navigator, state.tabs, state.selectedTab?.value, badges, short = false, via = "rail", action = config.action), Modifier.weight(1f))
                        EmbedSlot(Slots.SidenavFoot, navigator, config.contributions, filter = embedFilter)
                    }
                    Chrome.Drawer -> Drawer(navigator, config, state.tabs, state.selectedTab, embedFilter, Modifier.windowInsetsPadding(side))
                    else -> Unit
                }
                // The rail / drawer took the start side (and the vertical sides on its own column).
                val main = if (hasSide) Modifier.consumeWindowInsets(windowInsets.only(WindowInsetsSides.Start)) else Modifier
                Column(main.weight(1f).fillMaxHeight()) {
                    val spanning = topBarShown && !perPane
                    val floatTop = spanning && skinChrome.floatingTopBar
                    val floatBottom = bottomBarShown && skinChrome.floatingNavigation
                    // The bar names the hosted screen (its StapelScreenTitle, else the destination's label) unless
                    // a top-bar-center embed takes the title's place; then the screen draws its own heading.
                    val hasCenter = navigator.nav.embeds.any { it.slot == Slots.TopbarCenter && embedFilter(it) }
                    val titled = spanning && !hasCenter
                    // Measured before the content consumes them: bars drawn over the content pad themselves.
                    val topSides = windowInsets.only(WindowInsetsSides.Top + if (hasSide) WindowInsetsSides.End else WindowInsetsSides.Horizontal).asPaddingValues()
                    val bottomSides = windowInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal).asPaddingValues()
                    if (spanning && !floatTop) {
                        TopBar(
                            navigator, config, embedFilter, panes.showsBack, Modifier.windowInsetsPadding(windowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                            chromeTitle, BarParts.All, floating = false,
                        )
                    }
                    Refusal(navigator)
                    val paneFrame: PaneFrame = if (!perPane) {
                        PlainPaneFrame
                    } else {
                        { pane, entry, content ->
                            // The floating navigation lies over the list pane alone: only its content keeps that room, and
                            // the bottom inset the bar already keeps, clear.
                            val under = barInListPane && pane == PaneRole.List
                            val consumed = if (under) windowInsets.only(WindowInsetsSides.Bottom) else WindowInsets(0, 0, 0, 0)
                            CompositionLocalProvider(LocalStapelBottomChromeInset provides if (under) LocalStapelBottomChromeInset.current else 0.dp) {
                                Box(Modifier.fillMaxSize().consumeWindowInsets(consumed)) {
                                    PaneChrome(navigator, config, embedFilter, panes, pane, entry, topSides, hasSide, skinChrome, content)
                                }
                            }
                        }
                    }
                    val track = rememberTrack()
                    val host: @Composable (Modifier) -> Unit = { contentArea ->
                        StapelNavHost(
                            navigator = navigator,
                            contributions = config.contributions,
                            capabilities = config.capabilities,
                            overlay = ShellOverlay,
                            unavailable = { d, missing -> UnavailableScreen(d, missing) },
                            waiting = { config.waiting?.invoke { WaitScreen() } ?: WaitScreen() },
                            section = { SectionScreen(it.id) },
                            width = stackWidth,
                            detailPlaceholder = { DetailPlaceholder() },
                            windowWidth = windowWidth,
                            swipeBack = !overlays.active,
                            modifier = contentArea,
                            paneFrame = paneFrame,
                            onSwipeBack = { track(ShellEvents.BackCommitted.with("via" to "swipe")) },
                            webHistory = config.webHistory,
                        )
                    }
                    // Docked below the content it pads by the window's insets; floating inside the content (which
                    // consumed them) by the sides measured above.
                    val bottomBar: @Composable (insets: Modifier) -> Unit = { insets ->
                        EmbedSlot(Slots.Bottombar, navigator, config.contributions, filter = embedFilter)
                        val (bar, overflow) = splitTabs(state.tabs, config.policy.maxTabs.coerceAtLeast(2))
                        val selected = state.selectedTab?.let { if (it in overflow) MORE_ID else it.value }
                        val spec = navigationSpec(navigator, bar, selected, badges, short = true, via = "bar", more = overflow.isNotEmpty(), action = config.action) { id ->
                            if (id == MORE_ID) moreOpen = true else navigator.selectTab(DestinationId(id))
                        }
                        Box(insets) {
                            StapelNavigationBar(spec, Modifier.testTag(ShellTags.BottomBar))
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(contentConsumes).testTag(ShellTags.Content)) {
                        CompositionLocalProvider(LocalStapelChromeTitle provides chromeTitle.takeIf { titled }) {
                            // Keyed on the skin, never on the bars' state: the host keeps its place in the tree (and
                            // every screen its state) when a bar appears, hides or stops floating.
                            if (skinChrome.floatingTopBar || skinChrome.floatingNavigation) {
                                // Floating bars lie over the content; the room they cover is the content's to keep clear.
                                var coveredBottom by remember { mutableStateOf(0.dp) }
                                var coveredTop by remember { mutableStateOf(0.dp) }
                                val density = LocalDensity.current
                                skinChrome.Host { contentArea ->
                                    CompositionLocalProvider(
                                        LocalStapelBottomChromeInset provides if (floatBottom) coveredBottom else 0.dp,
                                        LocalStapelTopChromeInset provides if (floatTop) coveredTop else 0.dp,
                                    ) { host(contentArea.fillMaxSize()) }
                                    if (floatTop) {
                                        skinChrome.StatusBarScrim(topSides.calculateTopPadding(), Modifier.align(Alignment.TopCenter).testTag(STAPEL_STATUS_BAR_SCRIM_TAG))
                                        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().onSizeChanged { coveredTop = with(density) { it.height.toDp() } }) {
                                            TopBar(navigator, config, embedFilter, panes.showsBack, Modifier.padding(topSides), chromeTitle, BarParts.All, floating = true)
                                        }
                                    }
                                    if (floatBottom) {
                                        // Outside the panes, so a tab switch redraws the screens and never the bar in motion.
                                        val direction = LocalLayoutDirection.current
                                        val listPane = if (barInListPane) PaneMetrics.listPaneWidthDp(stackWidth, windowWidth.value)?.dp else null
                                        val across = if (listPane == null) Modifier.fillMaxWidth() else Modifier.width(listPane)
                                        val sides = PaddingValues(
                                            start = bottomSides.calculateStartPadding(direction),
                                            end = if (listPane == null) bottomSides.calculateEndPadding(direction) else 0.dp,
                                            bottom = bottomSides.calculateBottomPadding(),
                                        )
                                        Column(
                                            Modifier.align(Alignment.BottomStart).then(across).onSizeChanged { coveredBottom = with(density) { it.height.toDp() } },
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) { bottomBar(Modifier.padding(sides)) }
                                    }
                                }
                            } else {
                                host(Modifier)
                            }
                        }
                    }
                    if (bottomBarShown && !floatBottom) {
                        bottomBar(Modifier.windowInsetsPadding(windowInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)))
                    }
                }
            }
            if (moreOpen && chrome == Chrome.BottomBar) {
                val overflow = splitTabs(state.tabs, config.policy.maxTabs.coerceAtLeast(2)).second
                MoreSheet(navigator, config, overflow, embedFilter) { moreOpen = false }
            }
        }
        }
    }
}

@Composable
private fun badgeCounts(config: ShellConfig): Map<DestinationId, Int> {
    val out = HashMap<DestinationId, Int>()
    for ((id, source) in config.badges) {
        key(id) {
            val flow = remember(source) { source.count() }
            val count by flow.collectAsState(0)
            out[id] = count
        }
    }
    return out
}

@Composable
private fun navigationSpec(
    navigator: StapelNavigator,
    tabs: List<DestinationId>,
    selectedId: String?,
    badges: Map<DestinationId, Int>,
    short: Boolean,
    via: String,
    more: Boolean = false,
    action: ShellAction? = null,
    onSelect: (String) -> Unit = { navigator.selectTab(DestinationId(it)) },
): NavigationSpec {
    val label = LocalShellLabel.current
    val items = tabs.mapNotNull { navigator.nav.byId[it] }.map { d ->
        val count = badges[d.id] ?: 0
        NavigationItemSpec(
            id = d.id.value,
            label = label(if (short) d.shortLabelKey ?: d.labelKey else d.labelKey),
            icon = d.icon.toStapelIcon(),
            badge = if (count > 0) BadgeSpec(count, contentDescription = count.toString()) else null,
            testTag = ShellTags.navItem(d.id.value),
        )
    } + listOfNotNull(if (more) NavigationItemSpec(MORE_ID, label("shell.nav.more"), StapelIconIds.More, testTag = ShellTags.navItem(MORE_ID), opensMenu = true) else null)
    val actionSpec = action?.let {
        IconButtonSpec(it.icon, label(it.labelKey), it.onClick, testTag = ShellTags.Action, event = ShellEvents.ActionTapped.with("action" to it.labelKey))
    }
    return NavigationSpec(items, selectedId, onSelect, action = actionSpec, event = ShellEvents.TabSelected.with("via" to via))
}

/** The neutral nav icon key is a `StapelIcon` id (same vocabulary); an id the icon set lacks draws its fallback. */
internal fun NavIcon.toStapelIcon(): StapelIcon = StapelIcon(key)

/** The top bar shows for a screen or cover on top; a dialog or sheet on top hides it. */
private fun topBarShown(navigator: StapelNavigator, state: NavState): Boolean {
    val top = state.top ?: return false
    val destination = navigator.nav.destinationOf(top.route) ?: return false
    return destination.presentation == Presentation.Screen || destination.presentation == Presentation.Cover
}

/** Which embeds a bar carries: the whole set on a spanning bar, split between the two pane bars. */
private enum class BarParts(val start: Boolean, val center: Boolean, val end: Boolean) {
    All(true, true, true),
    ListPane(true, true, false),
    ListPaneLast(true, true, true),
    DetailPane(false, false, true),
}

@Composable
private fun TopBar(
    navigator: StapelNavigator,
    config: ShellConfig,
    filter: (EmbedSpec) -> Boolean,
    canGoBack: Boolean,
    modifier: Modifier,
    title: StapelChromeTitle,
    parts: BarParts,
    floating: Boolean,
    entry: StackEntry? = null,
    testTag: String = ShellTags.TopBar,
) {
    val state by navigator.state.collectAsState()
    val shown = entry ?: state.top ?: return
    val destination = navigator.nav.destinationOf(shown.route) ?: return
    val label = LocalShellLabel.current
    val hasCenter = parts.center && navigator.nav.embeds.any { it.slot == Slots.TopbarCenter && filter(it) }
    val titleBlock: @Composable () -> Unit = {
        if (hasCenter) {
            EmbedSlot(Slots.TopbarCenter, navigator, config.contributions, filter = filter)
        } else {
            val published = title.spec
            Row(verticalAlignment = Alignment.CenterVertically) {
                published?.avatar?.let { StapelAvatar(it, Modifier.padding(end = 12.dp)) }
                Column {
                    StapelText(published?.text ?: label(destination.labelKey), Modifier.testTag(ShellTags.Title), style = StapelTheme.type.title)
                    published?.subtitle?.let {
                        StapelText(it, Modifier.testTag(ShellTags.Subtitle), style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted)
                    }
                }
            }
        }
    }
    if (floating) {
        // Floating chrome: no row of its own; the back button, the title pill and the embeds lie over the content.
        val chrome = StapelTheme.skin.extension(SkinChromeKey)
        Row(
            Modifier.fillMaxWidth().then(modifier).testTag(testTag).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (canGoBack) BackButton(navigator, label("shell.nav.back"))
            if (parts.start) EmbedSlot(Slots.TopbarStart, navigator, config.contributions, filter = filter)
            Box(Modifier.weight(1f)) {
                if (hasCenter) {
                    titleBlock()
                } else {
                    val hasAvatar = title.spec?.avatar != null
                    chrome.TitleSurface(RoundedCornerShape(FLOATING_TITLE_RADIUS), Modifier.heightIn(min = FLOATING_TITLE_HEIGHT)) {
                        Box(
                            Modifier.heightIn(min = FLOATING_TITLE_HEIGHT).padding(start = if (hasAvatar) 2.dp else 16.dp, end = 16.dp, top = 2.dp, bottom = 2.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) { titleBlock() }
                    }
                }
            }
            if (parts.end) EmbedSlot(Slots.TopbarEnd, navigator, config.contributions, filter = filter)
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().background(StapelTheme.colors.surfaceRaised).then(modifier).testTag(testTag).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canGoBack) BackButton(navigator, label("shell.nav.back"))
        if (parts.start) EmbedSlot(Slots.TopbarStart, navigator, config.contributions, filter = filter)
        Box(Modifier.weight(1f).padding(horizontal = 8.dp)) { titleBlock() }
        if (parts.end) EmbedSlot(Slots.TopbarEnd, navigator, config.contributions, filter = filter)
    }
}

/**
 * One pane of a two-pane layout with a bar of its own: the list pane's names its top entry (back only
 * while the detail is empty and the list is deeper than its root), the detail pane's names the detail
 * (back while the detail pane has its own screen to return to). The start and center embeds sit on the
 * list pane's bar, the end embeds on the detail pane's (the list pane's while the detail is empty). An
 * empty detail pane shows its placeholder without a bar. Under floating chrome each pane captures its
 * own content and its bar lies over it.
 */
@Composable
private fun PaneChrome(
    navigator: StapelNavigator,
    config: ShellConfig,
    filter: (EmbedSpec) -> Boolean,
    panes: PaneLayout,
    pane: PaneRole,
    entry: StackEntry?,
    insets: PaddingValues,
    hasSide: Boolean,
    skinChrome: SkinChrome,
    content: @Composable () -> Unit,
) {
    if (entry == null) return content()
    val list = pane == PaneRole.List
    val detailEmpty = panes.detail.isEmpty()
    val parts = when {
        !list -> BarParts.DetailPane
        detailEmpty -> BarParts.ListPaneLast
        else -> BarParts.ListPane
    }
    val back = if (list) detailEmpty && panes.list.size > 1 else panes.detail.size > 1
    val title = remember { StapelChromeTitle() }
    val hasCenter = parts.center && navigator.nav.embeds.any { it.slot == Slots.TopbarCenter && filter(it) }
    val direction = LocalLayoutDirection.current
    // The list pane is on the start side: its bar keeps the top (and the start, without a rail); the
    // detail pane's keeps the top and the end.
    val padding = PaddingValues(
        start = if (list && !hasSide) insets.calculateStartPadding(direction) else 0.dp,
        top = insets.calculateTopPadding(),
        end = if (list) 0.dp else insets.calculateEndPadding(direction),
    )
    val tag = if (list) ShellTags.ListTopBar else ShellTags.DetailTopBar
    CompositionLocalProvider(LocalStapelChromeTitle provides title.takeIf { !hasCenter }) {
        if (skinChrome.floatingTopBar) {
            var covered by remember { mutableStateOf(0.dp) }
            val density = LocalDensity.current
            skinChrome.Host { contentArea ->
                Box(Modifier.fillMaxSize().then(contentArea)) {
                    CompositionLocalProvider(LocalStapelTopChromeInset provides covered) { content() }
                }
                skinChrome.StatusBarScrim(padding.calculateTopPadding(), Modifier.testTag(STAPEL_STATUS_BAR_SCRIM_TAG))
                Box(Modifier.fillMaxWidth().onSizeChanged { covered = with(density) { it.height.toDp() } }) {
                    TopBar(navigator, config, filter, back, Modifier.padding(padding), title, parts, floating = true, entry = entry, testTag = tag)
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                TopBar(navigator, config, filter, back, Modifier.padding(padding), title, parts, floating = false, entry = entry, testTag = tag)
                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            }
        }
    }
}

/** The bar's back arrow. */
@Composable
private fun BackButton(navigator: StapelNavigator, label: String) {
    StapelIconButton(StapelIconIds.ArrowBack, label, { navigator.back() }, event = ShellEvents.BackCommitted.with("via" to "button"))
}

private val FLOATING_TITLE_HEIGHT = 46.dp
private val FLOATING_TITLE_RADIUS = 24.dp

@Composable
private fun Drawer(
    navigator: StapelNavigator,
    config: ShellConfig,
    tabs: List<DestinationId>,
    selected: DestinationId?,
    filter: (EmbedSpec) -> Boolean,
    insets: Modifier,
) {
    val label = LocalShellLabel.current
    StapelSurface(Modifier.width(280.dp).fillMaxHeight(), elevation = ElevationStep.None, testTag = ShellTags.Drawer) {
        Column(insets) {
            EmbedSlot(Slots.SidenavHead, navigator, config.contributions, filter = filter)
            for (id in tabs) {
                val d = navigator.nav.byId[id] ?: continue
                StapelListItem(
                    headline = label(d.labelKey),
                    leading = { StapelIconView(d.icon.toStapelIcon(), null) },
                    onClick = { navigator.selectTab(id) },
                    selected = id == selected,
                    testTag = "stapel.shell.drawer.${id.value}",
                    event = ShellEvents.TabSelected.with("destination" to id.value, "via" to "drawer"),
                )
                for (child in d.children.filter { it.menuVisible }) {
                    val route = navigator.nav.defaultRoute(child.id) ?: continue
                    StapelListItem(
                        headline = label(child.labelKey),
                        modifier = Modifier.padding(start = 24.dp),
                        onClick = { navigator.replaceAll(route) },
                        testTag = "stapel.shell.drawer.${child.id.value}",
                        event = ShellEvents.SectionOpened.with("destination" to child.id.value, "via" to "drawer"),
                    )
                }
            }
            Box(Modifier.weight(1f))
            EmbedSlot(Slots.SidenavFoot, navigator, config.contributions, filter = filter)
        }
    }
}

@Composable
private fun MoreSheet(
    navigator: StapelNavigator,
    config: ShellConfig,
    overflow: List<DestinationId>,
    filter: (EmbedSpec) -> Boolean,
    onClose: () -> Unit,
) {
    val label = LocalShellLabel.current
    ShellOverlay(Presentation.Sheet, onClose) {
        Column(Modifier.testTag(ShellTags.MoreSheet)) {
            for (id in overflow) {
                val d = navigator.nav.byId[id] ?: continue
                StapelListItem(
                    headline = label(d.labelKey),
                    leading = { StapelIconView(d.icon.toStapelIcon(), null) },
                    onClick = {
                        onClose()
                        navigator.selectTab(id)
                    },
                    testTag = "stapel.shell.more.${id.value}",
                    event = ShellEvents.TabSelected.with("destination" to id.value, "via" to "more"),
                )
            }
            EmbedSlot(Slots.SheetFoot, navigator, config.contributions, filter = filter)
        }
    }
}

/** The shell's sheet: a scrim and a raised surface at the bottom, drawn through the skin. */
private val ShellOverlay: OverlayHost = { _, onDismiss, content ->
    Box(
        Modifier.fillMaxSize()
            .background(StapelTheme.colors.text.copy(alpha = 0.32f))
            // A scrim tap dismisses the sheet: closing a layer is not a decision (the web's rule agrees).
            .pointerInput(onDismiss) { @Suppress("StapelUntrackedInteraction") detectTapGestures { onDismiss() } }
            .semantics { onClick(label = "Dismiss") { onDismiss(); true } },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures { } }) {
            StapelSurface(Modifier.fillMaxWidth(), elevation = ElevationStep.Medium) { content() }
        }
    }
}

@Composable
private fun Refusal(navigator: StapelNavigator) {
    val refusal by navigator.lastRefusal.collectAsState()
    val deny = refusal as? GuardDecision.Deny ?: return
    var dismissed by remember(deny) { mutableStateOf(false) }
    if (dismissed) return
    val label = LocalShellLabel.current
    StapelBanner(StapelTone.Warning, label(deny.reasonKey), onDismiss = { dismissed = true }, testTag = ShellTags.Refusal)
}

@Composable
private fun DetailPlaceholder() {
    Box(Modifier.fillMaxSize().background(StapelTheme.colors.surfaceRaised).testTag(ShellTags.DetailPlaceholder), contentAlignment = Alignment.Center) {
        StapelText(LocalShellLabel.current("shell.detail.empty"))
    }
}

@Composable
private fun WaitScreen() {
    Box(Modifier.fillMaxSize().testTag(ShellTags.Waiting), contentAlignment = Alignment.Center) {
        StapelProgress(label = LocalShellLabel.current("shell.waiting"))
    }
}

/** The landing of a container root (`account.root`, `admin.root`): one row per child destination. */
@Composable
public fun SectionScreen(root: DestinationId, modifier: Modifier = Modifier) {
    val navigator = LocalNavigator.current as? StapelNavigator ?: return
    val section = navigator.nav.byId[root] ?: return
    val label = LocalShellLabel.current
    StapelPage(modifier.testTag("stapel.shell.section.${root.value}")) {
        StapelScreenTitle(label(section.labelKey))
        for (child in section.children.filter { it.menuVisible }) {
            val route = navigator.nav.defaultRoute(child.id) ?: continue
            StapelListItem(
                headline = label(child.labelKey),
                leading = { StapelIconView(child.icon.toStapelIcon(), null) },
                trailing = { StapelIconView(StapelIconIds.ChevronRight, null) },
                onClick = { navigator.navigate(route) },
                testTag = "stapel.shell.section.row.${child.id.value}",
                event = ShellEvents.SectionOpened.with("destination" to child.id.value, "via" to "section"),
            )
        }
    }
}

/** Names a destination that cannot be shown and what it is missing; never a blank screen. */
@Composable
public fun UnavailableScreen(destination: ResolvedDestination, missing: Set<CapabilityKey>) {
    val label = LocalShellLabel.current
    StapelPage(Modifier.testTag(ShellTags.Unavailable)) {
        StapelScreenTitle(label(destination.labelKey))
        StapelText(
            if (missing.isEmpty()) {
                "${label("shell.unavailable.no_screen")}: ${destination.id}"
            } else {
                "${label("shell.unavailable.missing")}: ${missing.map { it.value }.sorted().joinToString(", ")}"
            },
        )
    }
}
