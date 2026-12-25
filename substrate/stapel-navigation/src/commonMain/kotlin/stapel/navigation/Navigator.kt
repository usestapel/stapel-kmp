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

/** What screens use to navigate. Implemented by [StapelNavigator]; tests may record calls instead. */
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
     * the detail pane's stack when [twoPane] (pass the host's `PaneLayout.twoPane`).
     */
    public fun replace(route: Route, twoPane: Boolean = false)

    /** Pops one entry; false when there is nothing to pop (the platform may then close the app). */
    public fun back(): Boolean

    /** Pops to [id]; false when [id] is not on screen. */
    public fun backTo(id: DestinationId, inclusive: Boolean = false): Boolean

    /** Replaces everything above the tab host with [route]. */
    public fun replaceAll(route: Route)

    /** Selects tab [id]. */
    public fun selectTab(id: DestinationId)

    /**
     * Opens a link; false when it is not one of the app's links. A link whose screen is already on top
     * changes nothing (true): opening the same link twice never stacks or rebuilds that screen.
     */
    public fun open(uri: String): Boolean

    /** Delivers [value] under [key] to the destination below, then pops. */
    public fun <T : Any> backWithResult(key: ResultKey<T>, value: T)

    /** Results delivered under [key]; each result reaches one collector exactly once. */
    public fun <T : Any> results(key: ResultKey<T>): Flow<T>

    /**
     * Finishes [flow] (null = the flow of the topmost entry) in one step; see [NavCommand.FinishFlow].
     * False when no entry of the flow was on any stack.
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
 * The navigator: holds [NavState], applies commands through [reduceNav] and follows [auth].
 * Thread-safe: every command is a compare-and-set over a pure reduction.
 *
 * The navigator a screen is given is this one bound to the screen's entry ([boundTo]): the same state,
 * but its [navigate] says who asks. A command handed to [dispatch] is applied as it is.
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
     * `NavCommand.Push.from = entryUid`, so it stacks inside the detail pane from there and is dropped once
     * that screen is no longer in front. Everything else is shared. The host binds one per entry.
     */
    public fun boundTo(entryUid: String): StapelNavigator = StapelNavigator(core, entryUid)

    /** Applies [command] and returns the reduction. */
    public fun dispatch(command: NavCommand): NavReduction {
        while (true) {
            val old = mutableState.value
            val reduction = reduceNav(old, command, nav, policy, core.guard)
            if (mutableState.compareAndSet(old, reduction.state)) {
                if (reduction.dropped == null) refusal.value = reduction.refused else logDrop(command, reduction.dropped)
                return reduction
            }
        }
    }

    // The route's type only: its arguments may name a person.
    private fun logDrop(command: NavCommand, reason: NavDrop) {
        core.logger.info(LOG_TAG) {
            val push = command as? NavCommand.Push
            "stapel.navigation dropped ${push?.route?.let { it::class.simpleName } ?: command::class.simpleName}: $reason (from ${push?.from})"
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
        dispatch(NavCommand.Push(route, singleTop, twoPane, duplicate, origin))
    }

    override fun replace(route: Route, twoPane: Boolean) {
        dispatch(NavCommand.Replace(route, twoPane))
    }

    override fun back(): Boolean = changed { dispatch(NavCommand.Back) }

    override fun backTo(id: DestinationId, inclusive: Boolean): Boolean = changed { dispatch(NavCommand.BackTo(id, inclusive)) }

    override fun replaceAll(route: Route) {
        dispatch(NavCommand.ReplaceAll(route))
    }

    override fun selectTab(id: DestinationId) {
        dispatch(NavCommand.SelectTab(id))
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
        back()
        channel(key.name).trySend(value)
    }

    override fun finishFlow(flow: FlowId?): Boolean = changed { dispatch(NavCommand.FinishFlow(flow)) }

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
