package stapel.navigation

/**
 * A request to change [NavState]; applied by [reduceNav]. Only [Push] names who asks; for the other commands
 * the screen's navigator ([StapelNavigator.boundTo]) checks it before the command is applied.
 */
public sealed interface NavCommand {
    /**
     * Opens [route] on the topmost layer.
     *
     * In two panes ([twoPane] true, the shown stack has a list part with nothing over it) a plain screen
     * that is not a [PaneRole.List] destination, asked for by the list pane or by nobody in particular
     * ([from] null), replaces the detail pane's whole stack: choosing another row does not grow a stack.
     * Asked for by the screen in the detail pane ([from] is its entry) it is pushed onto the detail's
     * stack, and back returns to the previous detail. On a phone, and for covers, dialogs and sheets, it
     * is pushed.
     *
     * A push with [from] is dropped (the state is returned as it is, no guard runs) when that entry is no
     * longer in front: not the top entry of the stack, or in two panes not the top of its pane (under a
     * cover, dialog or sheet, neither pane is). So two fast taps on two rows open one screen, and a
     * request that arrives after its screen was left opens nothing.
     *
     * A push of the route already on top (equal type and arguments) changes nothing, so a second tap on
     * the row that opened a screen does not open it twice; [duplicate] pushes it again.
     *
     * @property route the target.
     * @property singleTop replace the top entry when it is the same destination (other arguments too).
     * @property twoPane the caller's layout: whether the host draws two panes (`StapelNavigator.twoPane`).
     * @property duplicate push [route] even when it is equal to the top entry's. No effect where the push
     *   replaces the detail pane, or with [singleTop].
     * @property from [StackEntry.uid] of the screen that asks; null = no particular screen (the shell, a
     *   drawer, a link), which is never dropped.
     */
    public data class Push(
        public val route: Route,
        public val singleTop: Boolean = false,
        public val twoPane: Boolean = false,
        public val duplicate: Boolean = false,
        public val from: String? = null,
    ) : NavCommand

    /**
     * Replaces with [route] in one step, as a NEW entry (a new uid: fresh saved state, a fresh
     * presenter owner), unlike [Push] with `singleTop`, which keeps the entry and only changes its route.
     *
     * - On a phone ([twoPane] false) the top entry is replaced. A tab's root is never replaced (a tab
     *   keeps its root): above it, [route] is pushed instead; so is it on an empty state.
     * - In two panes ([twoPane] true, and the shown stack has a list part with nothing over it) the
     *   detail pane's whole stack is replaced by [route] alone — the list opens something new beside
     *   itself, and back from it returns to the list, not to what was open before. With the detail pane
     *   empty, [route] is pushed into it. Otherwise (no list, or a cover / dialog / sheet on top) it
     *   acts as on a phone.
     *
     * A tab's default route switches to that tab, as [Push] does. Guarded like [Push].
     *
     * @property route the new entry's route.
     * @property twoPane the caller's layout: `PaneLayout.twoPane` of the host.
     */
    public data class Replace(public val route: Route, public val twoPane: Boolean = false) : NavCommand

    /** Pops one entry (overlays first, then screens above the tab host, then the tab stack). */
    public data object Back : NavCommand

    /**
     * Pops to the topmost entry of [id].
     *
     * @property id the destination to return to.
     * @property inclusive pop that entry too.
     */
    public data class BackTo(public val id: DestinationId, public val inclusive: Boolean = false) : NavCommand

    /**
     * Replaces everything above the tab host with [route] (or makes it the stack of its tab).
     *
     * @property route the new top.
     */
    public data class ReplaceAll(public val route: Route) : NavCommand

    /**
     * Selects a tab; re-selecting the selected tab pops it to its root.
     *
     * @property id the tab.
     */
    public data class SelectTab(public val id: DestinationId) : NavCommand

    /**
     * Opens a synthetic stack (deep link, return after sign-in); placed in its tab when it starts with one.
     *
     * @property routes bottom to top.
     */
    public data class OpenStack(public val routes: List<Route>) : NavCommand

    /**
     * The auth state changed; reconciles tabs, replays [NavState.pendingReturn], resets on sign-out.
     *
     * @property auth the new state.
     */
    public data class AuthChanged(public val auth: NavAuthState) : NavCommand

    /**
     * Finishes a multi-screen flow in one step: every entry of [flow] leaves every stack, together
     * with whatever was opened above the flow's lowest visible entry (a help page opened from a
     * wizard step goes with the wizard). Entries are grouped by the destinations' `FlowId`, the same
     * grouping that scopes the flow's presenter owner, so the owner leaves with them.
     *
     * - The flow at the root of a tab: the tab keeps its root (the screen that started the flow).
     * - The flow inside an overlay (a sheet or dialog flow): the overlay closes, the screen below stays.
     * - The flow is the sign-in flow a guard opened: [NavState.pendingReturn] is kept, so the refused
     *   target is opened as soon as the session arrives ([AuthChanged]), whichever comes first.
     * - The flow's first entry is the root of its stack: the stack falls back to the default route —
     *   the tab's own root route, or the start state for the current auth (home / sign-in) when the
     *   tab host is not shown or the tab root itself belongs to the flow.
     *
     * A flow with no entry on any stack leaves the state unchanged (finishing twice is harmless).
     *
     * @property flow the flow to finish; null = the flow of the topmost entry (unchanged state when
     *   that entry belongs to no flow).
     */
    public data class FinishFlow(public val flow: FlowId? = null) : NavCommand

    /**
     * Closes everything that is open, in one step: every tab is back at a new entry of its root, the shown tab
     * stays the shown one, the stacks above the tab host are gone; without a tab host the start state for
     * the current auth. For a change that makes every open screen another's (another workspace): the new
     * entries have new uids, so no screen keeps what it held.
     */
    public data object StartOver : NavCommand
}

/**
 * Outcome of [reduceNav].
 *
 * @property state the new state.
 * @property refused why a guard refused, or null.
 * @property dropped why the command was not applied at all, or null; [state] is then the one given.
 */
public data class NavReduction(
    public val state: NavState,
    public val refused: GuardDecision? = null,
    public val dropped: NavDrop? = null,
)

/** Why [reduceNav] dropped a command. */
public enum class NavDrop {
    /**
     * The screen that asked ([NavCommand.Push.from], [StapelNavigator.boundTo]) is no longer in front; for
     * [Navigator.finishFlow] without a flow, it has left every stack.
     */
    OriginNotInFront,
}

/**
 * Start state for [auth] — the mobile image of the web flow order (`/` → `/login` → `/app`):
 * unresolved → empty (the shell shows the wait screen); anonymous with a sign-in destination → the
 * sign-in screen alone, unless [NavPolicy.publicStart] has something public to show; otherwise the tab
 * host on [NavPolicy.home] (when it is a tab) or the first tab; with no tab at all, [NavPolicy.home]
 * alone.
 */
public fun initialNavState(nav: ResolvedNav, policy: NavPolicy, auth: NavAuthState): NavState =
    initialState(nav, policy, auth, nextUid = 0)

/** [initialNavState] continuing the uid counter, so a reset never reuses an id with saved UI state. */
private fun initialState(nav: ResolvedNav, policy: NavPolicy, auth: NavAuthState, nextUid: Long): NavState {
    val empty = NavState(auth = auth, nextUid = nextUid)
    if (auth == NavAuthState.Unresolved) return empty
    if (auth == NavAuthState.Anonymous && policy.signIn != null && !hasPublicStart(nav, policy)) {
        val route = nav.defaultRoute(policy.signIn) ?: return empty
        return empty.pushTo(Layer.Root, route)
    }
    return empty.activateTabHost(nav, policy)
}

/** Whether [NavPolicy.publicStart] applies: on, and a signed-out user has a tab or a home to be shown. */
private fun hasPublicStart(nav: ResolvedNav, policy: NavPolicy): Boolean {
    if (!policy.publicStart) return false
    if (nav.tabsFor(NavAuthState.Anonymous).isNotEmpty()) return true
    val home = policy.home?.let { nav.byId[it] } ?: return false
    return nav.defaultRoute(home.id) != null && isOpenTo(home, NavAuthState.Anonymous)
}

/**
 * The only place navigation state changes. Pure: the same inputs give the same output, no clock,
 * no randomness ([StackEntry.uid] comes from [NavState.nextUid]).
 */
public fun reduceNav(
    state: NavState,
    command: NavCommand,
    nav: ResolvedNav,
    policy: NavPolicy,
    guard: RouteGuard = DefaultRouteGuard,
): NavReduction = Reducer(nav, policy, guard).reduce(state, command)

/**
 * Whether the screen of entry [uid] is in front: the top entry of the stack, or in two panes the top of its
 * pane (under a cover, dialog or sheet neither pane is). What it asks for is dropped otherwise.
 */
internal fun isInFront(state: NavState, nav: ResolvedNav, uid: String, twoPane: Boolean): Boolean {
    if (twoPane) {
        val split = state.panes(nav, twoPane = true)
        if (split.twoPane && split.above.isEmpty()) return uid == split.list.lastOrNull()?.uid || uid == split.detail.lastOrNull()?.uid
    }
    return uid == state.top?.uid
}

private enum class Layer { Tab, Root, Overlay }

private class Reducer(val nav: ResolvedNav, val policy: NavPolicy, val guard: RouteGuard) {
    fun reduce(state: NavState, command: NavCommand): NavReduction = when (command) {
        is NavCommand.Push -> if (command.from != null && !isInFront(state, nav, command.from, command.twoPane)) {
            NavReduction(state, dropped = NavDrop.OriginNotInFront)
        } else {
            guarded(state, listOf(command.route), returnTo(state, command.route)) { push(state, command) }
        }
        is NavCommand.Replace -> guarded(state, listOf(command.route), nav.syntheticStack(command.route)) { replace(state, command) }
        NavCommand.Back -> NavReduction(back(state))
        is NavCommand.BackTo -> NavReduction(backTo(state, command))
        is NavCommand.ReplaceAll -> guarded(state, listOf(command.route), nav.syntheticStack(command.route)) { replaceAll(state, command.route) }
        is NavCommand.SelectTab -> selectTab(state, command.id)
        is NavCommand.OpenStack -> if (command.routes.isEmpty()) {
            NavReduction(state)
        } else {
            guarded(state, command.routes, command.routes) { openStack(state, command.routes) }
        }
        is NavCommand.AuthChanged -> authChanged(state, command.auth)
        is NavCommand.FinishFlow -> NavReduction(finishFlow(state, command.flow))
        NavCommand.StartOver -> NavReduction(startOver(state))
    }

    /** What a refused push of [route] waits for: a dialog or sheet opens over the target already waiting, not instead of it. */
    private fun returnTo(state: NavState, route: Route): List<Route> {
        val under = state.pendingReturn.orEmpty().dropLastWhile(::isModal)
        return if (under.isEmpty() || !isModal(route)) nav.syntheticStack(route) else under + route
    }

    private fun isModal(route: Route): Boolean =
        nav.destinationOf(route)?.presentation.let { it == Presentation.Dialog || it == Presentation.Sheet }

    /** Runs the guard over [checked]; on Allow applies [open], otherwise records the refusal. */
    private inline fun guarded(state: NavState, checked: List<Route>, returnTo: List<Route>, open: () -> NavState): NavReduction {
        for (route in checked) {
            val dest = nav.destinationOf(route)
                ?: return NavReduction(state, GuardDecision.Deny(REASON_UNKNOWN_DESTINATION))
            when (val d = guard.check(dest, state.auth, policy)) {
                GuardDecision.Allow -> Unit
                GuardDecision.Wait -> return NavReduction(state.copy(pendingReturn = returnTo), d)
                is GuardDecision.SignIn -> return signIn(state, d.mode, returnTo)
                is GuardDecision.Deny -> return NavReduction(state, d)
            }
        }
        return NavReduction(open())
    }

    private fun signIn(state: NavState, mode: UnauthenticatedMode, returnTo: List<Route>): NavReduction {
        val signInId = policy.signIn
        val route = signInId?.let { nav.defaultRoute(it) }
            ?: return NavReduction(state, GuardDecision.Deny(REASON_SIGN_IN_UNAVAILABLE))
        val decision = GuardDecision.SignIn(mode, returnTo)
        val withReturn = state.copy(pendingReturn = returnTo)
        val already = (withReturn.root + withReturn.overlays).any(::isSignIn)
        if (already) return NavReduction(withReturn, decision)
        val layer = if (mode == UnauthenticatedMode.Wall) Layer.Overlay else Layer.Root
        return NavReduction(withReturn.pushTo(layer, route), decision)
    }

    private fun push(state: NavState, command: NavCommand.Push): NavState {
        val dest = nav.destinationOf(command.route)!!
        if (dest.id in state.tabs && state.tabHostActive && dest.spec?.presentation != Presentation.Cover &&
            command.route == nav.defaultRoute(dest.id)
        ) {
            return switchTab(state, dest.id, reselectPops = true)
        }
        if (command.twoPane && dest.presentation == Presentation.Screen && dest.spec?.pane != PaneRole.List) {
            val split = state.panes(nav, twoPane = true)
            val fromDetail = command.from != null && command.from == split.detail.lastOrNull()?.uid
            if (split.twoPane && split.above.isEmpty() && !fromDetail) return replaceDetail(state, split, command.route)
        }
        // After the detail replacement: choosing in the list the screen on top of a deeper detail still selects it.
        if (!command.duplicate && state.top?.route == command.route) return state
        val layer = layerFor(state, dest.presentation)
        if (command.singleTop) {
            val stack = state.stackOf(layer)
            val top = stack.lastOrNull()
            if (top != null && nav.destinationOf(top.route)?.id == dest.id) {
                return state.withStack(layer, stack.dropLast(1) + top.copy(route = command.route))
            }
        }
        return state.pushTo(layer, command.route)
    }

    private fun replace(state: NavState, command: NavCommand.Replace): NavState {
        val dest = nav.destinationOf(command.route)!!
        if (dest.id in state.tabs && state.tabHostActive && dest.presentation != Presentation.Cover &&
            command.route == nav.defaultRoute(dest.id)
        ) {
            return switchTab(state, dest.id, reselectPops = true)
        }
        val split = state.panes(nav, twoPane = command.twoPane)
        val dropped: Set<String> = when {
            split.twoPane && split.above.isEmpty() -> return replaceDetail(state, split, command.route)
            else -> {
                val top = state.top ?: return state.pushTo(layerFor(state, dest.presentation), command.route)
                val tabRootAlone = state.root.isEmpty() && state.overlays.isEmpty() && state.selectedStack.size == 1
                if (tabRootAlone) emptySet() else setOf(top.uid)
            }
        }
        val kept = state.copy(
            tabStacks = state.tabStacks.mapValues { (tab, stack) -> if (tab == state.selectedTab) stack.filterNot { it.uid in dropped } else stack },
            root = state.root.filterNot { it.uid in dropped },
            overlays = state.overlays.filterNot { it.uid in dropped },
        )
        return kept.pushTo(layerFor(kept, dest.presentation), command.route)
    }

    /** The detail pane's whole stack of [split] replaced by [route] alone (a new entry). */
    private fun replaceDetail(state: NavState, split: PaneLayout, route: Route): NavState {
        // The item already open alone in the detail pane stays as it is (its screen keeps its state).
        if (split.detail.singleOrNull()?.route == route) return state
        val dropped = split.detail.mapTo(HashSet()) { it.uid }
        val kept = state.copy(
            tabStacks = state.tabStacks.mapValues { (tab, stack) -> if (tab == state.selectedTab) stack.filterNot { it.uid in dropped } else stack },
            root = state.root.filterNot { it.uid in dropped },
        )
        val dest = nav.destinationOf(route)!!
        return kept.pushTo(layerFor(kept, dest.presentation), route)
    }

    private fun layerFor(state: NavState, presentation: Presentation): Layer = when {
        state.overlays.isNotEmpty() -> Layer.Overlay
        presentation == Presentation.Dialog || presentation == Presentation.Sheet -> Layer.Overlay
        presentation == Presentation.Cover -> Layer.Root
        state.root.isNotEmpty() || !state.tabHostActive -> Layer.Root
        else -> Layer.Tab
    }

    private fun back(state: NavState): NavState {
        val popped: StackEntry
        val next = when {
            state.overlays.isNotEmpty() -> {
                popped = state.overlays.last()
                state.copy(overlays = state.overlays.dropLast(1))
            }
            state.root.size > 1 || (state.root.isNotEmpty() && state.tabHostActive) -> {
                popped = state.root.last()
                state.copy(root = state.root.dropLast(1))
            }
            state.root.isEmpty() && state.selectedStack.size > 1 -> {
                popped = state.selectedStack.last()
                state.withStack(Layer.Tab, state.selectedStack.dropLast(1))
            }
            else -> return state
        }
        // Leaving the last screen of the sign-in flow abandons it; stepping back inside the flow does not.
        return if (isSignIn(popped) && next.visible.none(::isSignIn)) next.copy(pendingReturn = null) else next
    }

    private fun backTo(state: NavState, command: NavCommand.BackTo): NavState {
        for (layer in listOf(Layer.Overlay, Layer.Root, Layer.Tab)) {
            val stack = state.stackOf(layer)
            val index = stack.indexOfLast { nav.destinationOf(it.route)?.id == command.id }
            if (index < 0) continue
            val keep = if (command.inclusive) index else index + 1
            val mustKeepOne = layer == Layer.Tab || (layer == Layer.Root && !state.tabHostActive)
            if (keep == 0 && mustKeepOne) return state
            val trimmed = stack.take(keep)
            var next = state.withStack(layer, trimmed)
            if (layer == Layer.Root) next = next.copy(overlays = emptyList())
            if (layer == Layer.Tab) next = next.copy(root = emptyList(), overlays = emptyList())
            return next
        }
        return state
    }

    private fun replaceAll(state: NavState, route: Route): NavState {
        val cleared = state.copy(root = emptyList(), overlays = emptyList())
        val dest = nav.destinationOf(route)!!
        if (cleared.tabHostActive && dest.id in cleared.tabs && route == nav.defaultRoute(dest.id)) {
            return switchTab(cleared, dest.id, reselectPops = true)
        }
        val stack = nav.syntheticStack(route)
        val tab = stack.first().let { nav.destinationOf(it)?.id }
        if (cleared.tabHostActive && tab != null && tab in cleared.tabs && stack.first() == nav.defaultRoute(tab)) {
            return cleared.replaceTabStack(tab, stack)
        }
        return cleared.pushTo(Layer.Root, route)
    }

    private fun selectTab(state: NavState, id: DestinationId): NavReduction {
        if (id !in state.tabs || !state.tabHostActive) return NavReduction(state, GuardDecision.Deny(REASON_NOT_A_TAB))
        return NavReduction(switchTab(state, id, reselectPops = true))
    }

    private fun switchTab(state: NavState, id: DestinationId, reselectPops: Boolean): NavState {
        val cleared = state.copy(root = emptyList(), overlays = emptyList())
        if (cleared.selectedTab == id) {
            return if (reselectPops) cleared.withStack(Layer.Tab, cleared.selectedStack.take(1)) else cleared
        }
        return cleared.ensureTabStack(nav, id).copy(selectedTab = id)
    }

    private fun openStack(state: NavState, routes: List<Route>): NavState {
        val target = routes.last()
        val modal = isModal(target)
        val base = if (modal) routes.dropLast(1) else routes
        var next = state.copy(root = emptyList(), overlays = emptyList())
        if (base.isNotEmpty()) {
            val tab = nav.destinationOf(base.first())?.id
            next = if (next.tabHostActive && tab != null && tab in next.tabs && base.first() == nav.defaultRoute(tab)) {
                next.replaceTabStack(tab, base)
            } else {
                base.fold(next) { s, r -> s.pushTo(Layer.Root, r) }
            }
        }
        if (modal) next = next.pushTo(Layer.Overlay, target)
        return next
    }

    private fun authChanged(state: NavState, auth: NavAuthState): NavReduction {
        if (auth == state.auth) return NavReduction(state)
        // A session refresh in flight never tears the stack down: only the start state is unresolved.
        if (auth == NavAuthState.Unresolved) return NavReduction(state)
        val wasUnresolved = state.auth == NavAuthState.Unresolved
        // While unresolved, a target the guard made wait sits in pendingReturn; public screens opened
        // meanwhile (a deep link) are on screen. Both are replayed once auth resolves.
        val openedWhileUnresolved = if (wasUnresolved) {
            state.pendingReturn ?: state.visible.map { it.route }.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        if (auth == NavAuthState.Anonymous) {
            // Sign-out resets; resolving to anonymous at start keeps what the user asked for.
            val pending = openedWhileUnresolved
            val base = initialState(nav, policy, auth, state.nextUid)
            return if (pending != null) reduce(base, NavCommand.OpenStack(pending)) else NavReduction(base)
        }
        // Guest or member: remove sign-in entries, (re)build the tab host, replay the pending target.
        val pending = if (wasUnresolved) openedWhileUnresolved else state.pendingReturn
        val withoutSignIn = state.copy(
            auth = auth,
            // A tab left with no entry is dropped; the shown one is refilled with its root below.
            tabStacks = state.tabStacks.mapValues { (_, stack) -> stack.filterNot(::isSignIn) }.filterValues { it.isNotEmpty() },
            root = state.root.filterNot(::isSignIn),
            overlays = state.overlays.filterNot(::isSignIn),
            pendingReturn = null,
        )
        // With a public start the anonymous tab host is where the user already is: it is kept, not restarted.
        val browsing = policy.publicStart && withoutSignIn.tabHostActive
        val base = if (wasUnresolved || state.auth == NavAuthState.Anonymous && withoutSignIn.root.isEmpty() && !browsing) {
            initialState(nav, policy, auth, state.nextUid)
        } else {
            withoutSignIn.reconcileTabs(nav, policy)
        }
        return if (pending != null) {
            val replay = reduce(base, NavCommand.OpenStack(pending))
            if (replay.refused == null) replay else NavReduction(base, replay.refused)
        } else {
            NavReduction(base)
        }
    }

    private fun startOver(state: NavState): NavState {
        val fresh = initialState(nav, policy, state.auth, state.nextUid).copy(pendingReturn = state.pendingReturn)
        val shown = state.selectedTab?.takeIf { it in fresh.tabs } ?: return fresh
        return fresh.copy(tabStacks = emptyMap(), root = emptyList()).ensureTabStack(nav, shown).copy(selectedTab = shown)
    }

    private fun finishFlow(state: NavState, requested: FlowId?): NavState {
        val flow = requested ?: state.top?.let(::flowOf) ?: return state
        fun inFlow(entry: StackEntry) = flowOf(entry) == flow
        val visible = state.visible
        val cut = visible.indexOfFirst(::inFlow)
        val tabSize = state.selectedStack.size
        var next = state
        if (cut >= 0) {
            next = when {
                cut >= tabSize + state.root.size -> next.copy(overlays = state.overlays.take(cut - tabSize - state.root.size))
                cut >= tabSize -> next.copy(root = state.root.take(cut - tabSize), overlays = emptyList())
                else -> next.withStack(Layer.Tab, state.selectedStack.take(cut)).copy(root = emptyList(), overlays = emptyList())
            }
        }
        // Entries of the flow on stacks that are not shown (other tabs) leave too: the flow's owner is
        // shared, so it is released only once no entry of the flow is left anywhere.
        val selected = next.selectedTab
        val tabStacks = next.tabStacks
            .mapValues { (tab, stack) -> if (tab == selected) stack else stack.take(stack.indexOfFirst(::inFlow).takeIf { it >= 0 } ?: stack.size) }
            .filter { (tab, stack) -> stack.isNotEmpty() || tab == selected }
        next = next.copy(tabStacks = tabStacks)
        if (next == state) return state
        return fallBack(next, flow)
    }

    /** A shown stack that [finishFlow] emptied is refilled with its default route, never with the finished flow. */
    private fun fallBack(state: NavState, flow: FlowId): NavState {
        if (state.visible.isNotEmpty()) return state
        val tab = state.selectedTab
            ?: return initialState(nav, policy, state.auth, state.nextUid).copy(pendingReturn = state.pendingReturn)
        val cleared = state.copy(tabStacks = state.tabStacks - tab)
        val tabRoot = nav.defaultRoute(tab)
        if (tabRoot != null && nav.destinationOf(tabRoot)?.spec?.flow != flow) return cleared.ensureTabStack(nav, tab)
        val other = policy.home?.takeIf { it in state.tabs && it != tab } ?: state.tabs.firstOrNull { it != tab }
            ?: return cleared.ensureTabStack(nav, tab)
        return cleared.ensureTabStack(nav, other).copy(selectedTab = other)
    }

    private fun flowOf(entry: StackEntry): FlowId? = nav.destinationOf(entry.route)?.spec?.flow

    /** The sign-in destination's entries and the entries of its flow (a multi-screen sign-in). */
    private fun isSignIn(entry: StackEntry): Boolean {
        val signIn = policy.signIn ?: return false
        val dest = nav.destinationOf(entry.route) ?: return false
        if (dest.id == signIn) return true
        val signInFlow = nav.byId[signIn]?.spec?.flow ?: return false
        return dest.spec?.flow == signInFlow
    }

    private fun NavState.replaceTabStack(tab: DestinationId, routes: List<Route>): NavState {
        var s = copy(selectedTab = tab, tabStacks = tabStacks + (tab to emptyList()))
        for (r in routes) s = s.pushTo(Layer.Tab, r)
        return s
    }
}

private fun NavState.stackOf(layer: Layer): List<StackEntry> = when (layer) {
    Layer.Tab -> selectedStack
    Layer.Root -> root
    Layer.Overlay -> overlays
}

private fun NavState.withStack(layer: Layer, stack: List<StackEntry>): NavState = when (layer) {
    Layer.Tab -> copy(tabStacks = tabStacks + (selectedTab!! to stack))
    Layer.Root -> copy(root = stack)
    Layer.Overlay -> copy(overlays = stack)
}

private fun NavState.pushTo(layer: Layer, route: Route): NavState {
    val entry = StackEntry("e$nextUid", route)
    return copy(nextUid = nextUid + 1).let { it.withStack(layer, it.stackOf(layer) + entry) }
}

private fun NavState.ensureTabStack(nav: ResolvedNav, tab: DestinationId): NavState {
    if (tabStacks[tab].orEmpty().isNotEmpty()) return this
    val route = nav.defaultRoute(tab) ?: return this
    val entry = StackEntry("e$nextUid", route)
    return copy(nextUid = nextUid + 1, tabStacks = tabStacks + (tab to listOf(entry)))
}

/** Tab host for [auth] from scratch: home (if a tab) or the first tab; without tabs, home alone. */
private fun NavState.activateTabHost(nav: ResolvedNav, policy: NavPolicy): NavState {
    val tabs = nav.tabsFor(auth)
    if (tabs.isEmpty()) {
        val home = policy.home?.let { nav.defaultRoute(it) } ?: return copy(tabs = emptyList(), selectedTab = null)
        return copy(tabs = emptyList(), selectedTab = null).pushTo(Layer.Root, home)
    }
    val selected = policy.home?.takeIf { it in tabs } ?: tabs.first()
    return copy(tabs = tabs, selectedTab = selected, tabStacks = emptyMap()).ensureTabStack(nav, selected)
}

/** Keeps stacks of tabs still allowed, drops the others, keeps the selection when possible. */
private fun NavState.reconcileTabs(nav: ResolvedNav, policy: NavPolicy): NavState {
    val tabs = nav.tabsFor(auth)
    if (tabs.isEmpty()) return copy(tabs = emptyList(), selectedTab = null, tabStacks = emptyMap())
    val kept = tabStacks.filterKeys { it in tabs }
    val selected = selectedTab?.takeIf { it in tabs } ?: policy.home?.takeIf { it in tabs } ?: tabs.first()
    return copy(tabs = tabs, tabStacks = kept, selectedTab = selected).ensureTabStack(nav, selected)
}
