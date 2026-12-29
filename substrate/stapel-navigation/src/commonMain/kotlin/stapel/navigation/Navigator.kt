package stapel.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.runtime.info

private const val LOG_TAG = "stapel.navigation"

/**
 * Typed name of a result passed back to the previous destination.
 *
 * @property name unique name of the channel.
 * @property serializer serializer of the value.
 */
public class ResultKey<T : Any>(public val name: String, public val serializer: KSerializer<T>)

/**
 * What screens use to navigate. Implemented by [StapelNavigator]; tests may record calls instead.
 *
 * The navigator a screen is given asks as that screen, and what it asks to change in the stack is dropped
 * once the screen is no longer in front ([isInFront]); [finishFlow] has its own rule, and [open] always opens.
 */
public interface Navigator {
    /** The navigation state. */
    public val state: StateFlow<NavState>

    /**
     * Opens [route] (guarded; a refusal is reported, not thrown). Where it lands in two panes, and when
     * it is dropped, depends on the screen that asks ([NavCommand.Push]).
     *
     * A route equal to the one already on top is not opened twice; [duplicate] pushes it again.
     */
    public fun navigate(route: Route, singleTop: Boolean = false, duplicate: Boolean = false)

    /**
     * Replaces with [route] as a new entry in one step ([NavCommand.Replace]): the top entry on a phone,
     * the detail pane's stack when [twoPane] (pass the host's `PaneLayout.twoPane`). Asked by a list-pane screen
     * beside an open detail it replaces the detail whatever [route] and [twoPane] are. Dropped when the asking
     * screen is no longer in front; an answer that has to land waits for [isInFront], or asks through [unbound].
     */
    public fun replace(route: Route, twoPane: Boolean = false)

    /**
     * This navigator asking as no particular screen: nothing it is told is dropped. For a screen that acts
     * after it has stopped being in front (`navigator.unbound.back()`, `navigator.unbound.navigate(route)`).
     * The app's navigator is already unbound.
     */
    public val unbound: Navigator get() = this

    /**
     * Whether the asking screen is in front now: the top entry, or in two panes the top of its pane (under a
     * cover, dialog or sheet neither pane is). Always true for a navigator that asks as no screen.
     *
     * Tells apart the two reasons [back] and [backTo] return false, and lets a screen hold what it would ask
     * until it can. A value of the moment: collect [state] to follow it.
     *
     * A wrapper that implements each member itself has to pass this one on too: left to the default it says
     * true for a screen that has left. `Navigator by wrapped` does it.
     */
    public val isInFront: Boolean get() = true

    /**
     * [navigate], saying whether it was taken: false when the push was dropped because the asking screen is
     * no longer in front, or the guard did not let it through now. A route already on top counts as taken.
     *
     * False does not mean nothing will happen: on [GuardDecision.SignIn] the sign-in screen opens and the
     * target follows after it, on [GuardDecision.Wait] the target is kept until auth resolves. A fallback
     * run on false would run on top of that. `StapelNavigator.lastRefusal` names the refusal; a drop leaves it
     * as it was, so it can still show an earlier one.
     */
    public fun tryNavigate(route: Route, singleTop: Boolean = false, duplicate: Boolean = false): Boolean {
        navigate(route, singleTop, duplicate)
        return true
    }

    /**
     * Pops one entry; false when nothing was popped: there is nothing to pop (the platform may then close
     * the app), or the asking screen is no longer in front ([isInFront] says which).
     */
    public fun back(): Boolean

    /** Pops to [id]; false when [id] is not on screen, or the asking screen is no longer in front. */
    public fun backTo(id: DestinationId, inclusive: Boolean = false): Boolean

    /** Replaces everything above the tab host with [route]. Dropped when the asking screen is no longer in front. */
    public fun replaceAll(route: Route)

    /** Selects tab [id]. Dropped when the asking screen is no longer in front. */
    public fun selectTab(id: DestinationId)

    /**
     * Opens a link; false when it is not one of the app's links. A link whose screen is already on top
     * changes nothing (true): opening the same link twice never stacks or rebuilds that screen.
     *
     * Never dropped, whoever asks: a link names where to go from anywhere (a tapped push), so it also closes a
     * dialog or sheet over the asking screen. Before the session is known, or signed out, it opens once it can.
     *
     * A screen that opens a link after waiting for something (an answer, a delay) therefore checks [isInFront]
     * first: `if (navigator.isInFront) navigator.open(uri)`. The person may have gone elsewhere meanwhile.
     */
    public fun open(uri: String): Boolean

    /**
     * Pops, then delivers [value] under [key] to the destination below, which is in front by then. When the
     * asking screen is no longer in front nothing is popped and nothing delivered.
     */
    public fun <T : Any> backWithResult(key: ResultKey<T>, value: T)

    /** Results delivered under [key]; each result reaches one collector exactly once. */
    public fun <T : Any> results(key: ResultKey<T>): Flow<T>

    /**
     * Finishes [flow] (null = the flow of the topmost entry) in one step; see [NavCommand.FinishFlow].
     * False when no entry of the flow was on any stack. Asked by a screen with null, [flow] is that screen's
     * own flow, and the call is dropped once the screen has left every stack; a screen that is only covered
     * still finishes. A named [flow] is never dropped: the name says what closes.
     */
    public fun finishFlow(flow: FlowId? = null): Boolean

    /**
     * [finishFlow], then delivers [value] under [key] to the screen the flow returns to (the one that
     * started it). Nothing is delivered when the flow was not on any stack, so a stale result never
     * reaches a later collector.
     */
    public fun <T : Any> finishFlowWithResult(key: ResultKey<T>, value: T, flow: FlowId? = null): Boolean
}

/**
 * The navigator: holds [NavState], applies commands through [reduceNav] and follows the session.
 * Thread-safe: every command is a compare-and-set over a pure reduction.
 *
 * The navigator a screen is given is this one bound to the screen's entry ([boundTo]): the same state,
 * but what it is told says who asks, and is dropped once that screen is no longer in front ([navigate],
 * [replace], [replaceAll], [selectTab], [back], [backTo], [backWithResult]; [finishFlow] as
 * documented there). A command handed to [dispatch] is applied as it is, and [unbound] asks as no screen.
 */
public class StapelNavigator private constructor(
    private val core: NavigatorCore,
    private val origin: String?,
) : Navigator {
    /**
     * A navigator over [nav] that follows [auth].
     *
     * @param initial a restored state (process death); it is reconciled with the live auth state.
     * @param logger told of each dropped command.
     */
    public constructor(
        nav: ResolvedNav,
        policy: NavPolicy,
        auth: NavAuthSource,
        scope: CoroutineScope,
        deepLinks: DeepLinkResolver? = null,
        guard: RouteGuard = DefaultRouteGuard,
        initial: NavState? = null,
        logger: StapelLogger = NoopLogger,
    ) : this(NavigatorCore(nav, policy, auth.authState(), deepLinks, guard, initial, logger), null) {
        dispatch(NavCommand.AuthChanged(core.auth.value))
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            core.auth.collect { dispatch(NavCommand.AuthChanged(it)) }
        }
    }

    /** The resolved navigation. */
    public val nav: ResolvedNav get() = core.nav

    /** The app's policy. */
    public val policy: NavPolicy get() = core.policy

    private val mutableState get() = core.state
    private val refusal get() = core.refusal

    override val state: StateFlow<NavState> = core.state.asStateFlow()

    /** The last guard refusal (null after a successful command; a dropped one leaves it); the shell names it. */
    public val lastRefusal: StateFlow<GuardDecision?> = core.refusal.asStateFlow()

    /**
     * This navigator as the screen of entry [entryUid] sees it: [navigate] pushes with
     * `NavCommand.Push.from = entryUid`, so it stacks inside the detail pane from there; a change of the stack
     * is dropped once that screen is no longer in front. Everything else is shared. The host binds one per entry.
     */
    public fun boundTo(entryUid: String): StapelNavigator = StapelNavigator(core, entryUid)

    override val unbound: StapelNavigator get() = if (origin == null) this else StapelNavigator(core, null)

    /** Applies [command] and returns the reduction. */
    public fun dispatch(command: NavCommand): NavReduction = commit(command) { reduce(it, command) }

    private fun reduce(state: NavState, command: NavCommand): NavReduction = reduceNav(state, command, nav, policy, core.guard)

    override val isInFront: Boolean get() = origin == null || isInFront(mutableState.value, nav, origin, twoPane)

    /** [command] asked for by this navigator's screen, if it has one: dropped when that screen is not in front. */
    private fun asScreen(command: NavCommand): NavReduction = commit(command) { state ->
        if (origin != null && !isInFront(state, nav, origin, twoPane)) dropped(state) else reduce(state, command)
    }

    private fun dropped(state: NavState) = NavReduction(state, dropped = NavDrop.OriginNotInFront)

    private inline fun commit(command: NavCommand, next: (NavState) -> NavReduction): NavReduction {
        while (true) {
            val old = mutableState.value
            val reduction = next(old)
            if (mutableState.compareAndSet(old, reduction.state)) {
                val dropped = reduction.dropped
                if (dropped == null) refusal.value = reduction.refused else logDrop(command, dropped)
                return reduction
            }
        }
    }

    // The route's type only: its arguments may name a person.
    private fun logDrop(command: NavCommand, reason: NavDrop) {
        core.logger.info(LOG_TAG) {
            val push = command as? NavCommand.Push
            "stapel.navigation dropped ${push?.route?.let { it::class.simpleName } ?: command::class.simpleName}: $reason (from ${push?.from ?: origin})"
        }
    }

    /**
     * Whether the host draws two panes (list and detail) now; the host sets it as the window crosses the
     * breakpoint. In two panes [navigate] replaces the detail pane instead of pushing onto it ([NavCommand.Push]).
     */
    public var twoPane: Boolean
        get() = core.twoPane
        set(value) {
            core.twoPane = value
        }

    override fun navigate(route: Route, singleTop: Boolean, duplicate: Boolean) {
        push(route, singleTop, duplicate)
    }

    override fun tryNavigate(route: Route, singleTop: Boolean, duplicate: Boolean): Boolean {
        val reduction = push(route, singleTop, duplicate)
        return reduction.dropped == null && reduction.refused == null
    }

    private fun push(route: Route, singleTop: Boolean, duplicate: Boolean): NavReduction =
        dispatch(NavCommand.Push(route, singleTop, twoPane, duplicate, origin))

    override fun replace(route: Route, twoPane: Boolean) {
        val command = NavCommand.Replace(route, twoPane)
        commit(command) { state ->
            when {
                origin == null || origin == state.top?.uid -> reduce(state, command)
                !isInFront(state, nav, origin, this.twoPane) -> dropped(state)
                // The list pane beside an open detail: the detail pane is replaced, as by its push.
                else -> reduce(state, command.copy(twoPane = true))
            }
        }
    }

    override fun back(): Boolean = changed { asScreen(NavCommand.Back) }

    override fun backTo(id: DestinationId, inclusive: Boolean): Boolean = changed { asScreen(NavCommand.BackTo(id, inclusive)) }

    override fun replaceAll(route: Route) {
        asScreen(NavCommand.ReplaceAll(route))
    }

    override fun selectTab(id: DestinationId) {
        asScreen(NavCommand.SelectTab(id))
    }

    /** The destination [open] would show for [uri], or null when it is not one of the app's links. */
    public fun linkTarget(uri: String): DestinationId? = core.deepLinks?.resolve(uri)?.target

    override fun open(uri: String): Boolean {
        val match = core.deepLinks?.resolve(uri) ?: return false
        // The link's screen is already on top (a second tap, a push link for the open screen): nothing to do.
        if (mutableState.value.top?.route == match.stack.last()) return true
        dispatch(NavCommand.OpenStack(match.stack))
        return true
    }

    override fun <T : Any> backWithResult(key: ResultKey<T>, value: T) {
        // Popped first: a collector resumed by the send must already be the screen in front.
        if (asScreen(NavCommand.Back).dropped == null) channel(key.name).trySend(value)
    }

    override fun finishFlow(flow: FlowId?): Boolean = changed {
        if (flow != null || origin == null) {
            dispatch(NavCommand.FinishFlow(flow))
        } else {
            // A screen finishes its own flow, not whatever is topmost by now.
            commit(NavCommand.FinishFlow()) { state ->
                val asking = (state.tabStacks.values.flatten() + state.root + state.overlays).firstOrNull { it.uid == origin }
                if (asking == null) {
                    dropped(state)
                } else {
                    nav.destinationOf(asking.route)?.spec?.flow?.let { reduce(state, NavCommand.FinishFlow(it)) } ?: NavReduction(state)
                }
            }
        }
    }

    override fun <T : Any> finishFlowWithResult(key: ResultKey<T>, value: T, flow: FlowId?): Boolean {
        val finished = finishFlow(flow)
        if (finished) channel(key.name).trySend(value)
        return finished
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> results(key: ResultKey<T>): Flow<T> = channel(key.name).receiveAsFlow().map { it as T }

    private fun channel(name: String): Channel<Any> = core.results.getOrPut(name) { Channel(Channel.UNLIMITED) }

    private inline fun changed(block: () -> NavReduction): Boolean {
        val before = mutableState.value
        return block().state != before
    }
}

/** What a [StapelNavigator] and its bound views share. */
private class NavigatorCore(
    val nav: ResolvedNav,
    val policy: NavPolicy,
    val auth: StateFlow<NavAuthState>,
    val deepLinks: DeepLinkResolver?,
    val guard: RouteGuard,
    initial: NavState?,
    val logger: StapelLogger,
) {
    val state = MutableStateFlow(initial ?: initialNavState(nav, policy, auth.value))
    val refusal = MutableStateFlow<GuardDecision?>(null)
    val results = HashMap<String, Channel<Any>>()

    @kotlin.concurrent.Volatile
    var twoPane: Boolean = false
}
