package stapel.navigation.compose

import stapel.navigation.DeepLinkConfig
import stapel.navigation.DeepLinkResolver
import stapel.navigation.NavCommand
import stapel.navigation.NavState
import stapel.navigation.Route
import stapel.navigation.StapelNavigator

/**
 * How a web app's address bar and the browser's back and forward buttons follow the navigation
 * (`StapelNavHost(webHistory = WebHistory())`, `ShellConfig(webHistory = …)`; off unless given, ignored on
 * Android, iOS and desktop). The address shows the top
 * screen's path (the web route plan's, as in deep links), or the screen a sign-in wall keeps for after
 * sign-in; every push is a browser history entry; browser back is the app's back through the same
 * back handlers as a hardware back (a screen's `NavBackInterceptor`, a sheet); back at the root leaves
 * the app; forward reopens the screen that was left; a cold start or reload on an address opens its
 * stack (ancestors first, so back leads up), one browser entry per screen.
 *
 * @property mode where the path lives in the address.
 * @property basePath with [Mode.Path], the prefix the app is served under (`"/app"`); ignored with
 *   [Mode.Hash].
 */
public class WebHistory(
    public val mode: Mode = Mode.Hash,
    public val basePath: String = "",
) {
    /** Where the path lives in the address. */
    public enum class Mode {
        /**
         * In the fragment: `https://host/index.html#/s/ui/button`. The default: it works on any static
         * hosting, because the server only ever sees the page's own path.
         */
        Hash,

        /**
         * In the path: `https://host/<basePath>/s/ui/button`. Needs a server that answers every app path
         * with the page (a rewrite to `index.html`), or a reload on a deep address is a 404.
         */
        Path,
    }
}

/** The browser's session history, as [HistorySync] uses it. Null where there is none (not a page). */
internal interface BrowserHistory {
    /** The index this app wrote into the current entry's state; null for an entry it did not write. */
    val index: Int?

    /** The app path in the current address (`/s/ui/button?skin=Glass`); empty when there is none. */
    fun path(): String

    /** Adds an entry after the current one (dropping the forward entries) and makes it current. */
    fun push(index: Int, path: String)

    /** Rewrites the current entry. */
    fun replace(index: Int, path: String)

    /** Moves [delta] entries; the move is reported later through [listen], like a user's. */
    fun go(delta: Int)

    /** Calls [onPop] with the index of the entry the browser moved to; returns the unsubscribe. */
    fun listen(onPop: (Int?) -> Unit): () -> Unit
}

/** The page's history, or null outside a browser. */
internal expect fun browserHistory(config: WebHistory): BrowserHistory?

/**
 * Keeps [history] and [navigator] in step. One browser entry per screen the user moved to: index `i`
 * remembers the uid of the top entry and the path it showed. A navigator change is a push (the old top
 * is still on screen below the new one: a new entry), a back (the new top is a remembered earlier entry:
 * the browser is moved back to it) or anything else (tab switch, replace, sign-in, sign-out: the current
 * entry is rewritten). A browser move back is the app's back, step by step, through [back] (the back
 * channel, so interceptors and sheets see it); a move forward reopens the remembered screens; an address
 * typed into the page opens its screen over the current one; back to an entry from before a reload (whose
 * screen the rebuilt stack does not hold) opens that entry's address.
 */
internal class HistorySync(
    private val history: BrowserHistory,
    private val navigator: StapelNavigator,
    private val back: () -> Unit,
) {
    private val links = DeepLinkResolver(navigator.nav, DeepLinkConfig(schemes = emptySet(), hosts = setOf(HOST)))
    private val uids = ArrayList<String?>()
    private val paths = ArrayList<String?>()
    private var current = -1
    private var seeded = false

    /** The entry a [BrowserHistory.go] of ours lands on; its pop is ours, not the user's. */
    private var expected: Int? = null

    /** The entry the next navigator state is adopted at (after a user's move), instead of being diffed. */
    private var adoptAt: Int? = null

    /** The path of [route], or null when it has no address. */
    fun pathOf(route: Route): String? = links.uriFor(route)?.removePrefix("https://$HOST")

    private fun stackOf(path: String): List<Route>? =
        if (path.isEmpty()) null else links.resolve("https://$HOST${if (path.startsWith('/')) path else "/$path"}")?.stack

    /** At start: opens the address's stack when it names one, and finds where in the history this is. */
    fun start() {
        history.index?.let { reloadedAt ->
            current = reloadedAt
            while (uids.size <= reloadedAt) {
                uids += null
                paths += null
            }
            seeded = true
        }
        stackOf(history.path())?.let { navigator.dispatch(NavCommand.OpenStack(it)) }
        onState(navigator.state.value)
    }

    /** What the address shows for [state]: the screen kept for after sign-in, else the top screen. */
    private fun addressOf(state: NavState): String? {
        val target = state.pendingReturn?.lastOrNull() ?: state.top?.route ?: return null
        return pathOf(target)
    }

    fun onState(state: NavState) {
        val top = state.top ?: return
        val path = addressOf(state) ?: paths.getOrNull(current) ?: ""
        if (!seeded) {
            seed(state, path)
            return
        }
        adoptAt?.let { at ->
            adoptAt = null
            current = at
            set(at, top.uid, path)
            history.replace(at, path)
            return
        }
        if (expected != null) return
        if (uids.getOrNull(current) == top.uid) {
            if (paths[current] != path) {
                paths[current] = path
                history.replace(current, path)
            }
            return
        }
        val earlier = uids.subList(0, current.coerceAtLeast(0)).lastIndexOf(top.uid)
        if (earlier >= 0) {
            // The app went back by itself (an in-app back button, finishing a flow): take the browser there.
            val from = current
            expected = earlier
            current = earlier
            paths[earlier] = path
            history.go(earlier - from)
            return
        }
        val previous = uids.getOrNull(current)
        if (previous != null && state.visible.dropLast(1).any { it.uid == previous }) {
            truncate(current + 1)
            current += 1
            uids += top.uid
            paths += path
            history.push(current, path)
        } else {
            set(current, top.uid, path)
            history.replace(current, path)
        }
    }

    /** The first state: one entry per screen of the stack, so back walks up it (a deep address opens a stack). */
    private fun seed(state: NavState, address: String) {
        seeded = true
        var last = ""
        state.visible.forEachIndexed { i, entry ->
            val path = if (i == state.visible.lastIndex) address else pathOf(entry.route) ?: last
            last = path
            uids += entry.uid
            paths += path
            if (i == 0) history.replace(0, path) else history.push(i, path)
        }
        current = state.visible.lastIndex
    }

    /** The browser moved to entry [index] (back, forward, a typed address, or a [BrowserHistory.go] of ours). */
    fun onPop(index: Int?) {
        if (index != null && index == expected) {
            expected = null
            val path = paths.getOrNull(index)
            if (path != null) history.replace(index, path)
            onState(navigator.state.value)
            return
        }
        expected = null
        when {
            index == null -> {
                val typed = stackOf(history.path())?.lastOrNull()
                if (typed != null && typed == navigator.state.value.top?.route) {
                    // The screen already shown: back onto its own entry, so one back still leaves it.
                    expected = current
                    history.go(-1)
                    return
                }
                // A new entry the app did not write (a typed or followed address in the same page).
                truncate(current + 1)
                current += 1
                uids += null
                paths += null
                adoptAt = current
                // Opened from here, like a link in the app: the page it was typed over stays below it.
                typed?.let { navigator.navigate(it) }
                onState(navigator.state.value)
            }
            index < current -> backTo(index)
            index > current -> forwardTo(index)
        }
    }

    private fun backTo(index: Int) {
        val from = current
        var popped = 0
        repeat(from - index) {
            val before = navigator.state.value
            if (before.visible.size <= 1) return@repeat
            back()
            if (navigator.state.value.top?.uid != before.top?.uid) popped++
        }
        val atRoot = navigator.state.value.visible.size <= 1
        when {
            popped == 0 && atRoot -> {
                // Back at the root leaves the app: past the app's first entry, wherever the browser came from.
                current = index
                history.go(-(index + 1))
            }
            popped == 0 -> {
                // A back handler took the back (a draft, a sheet that only closed itself): stay where we were.
                current = from
                expected = from
                history.go(from - index)
            }
            else -> {
                // An entry from before a reload: the app's stack was rebuilt from one address, so the browser's
                // address of that entry is what the user goes back to.
                if (uids.getOrNull(index) == null) {
                    val wanted = history.path()
                    val shown = addressOf(navigator.state.value)
                    if (wanted.isNotEmpty() && wanted != shown) stackOf(wanted)?.lastOrNull()?.let { navigator.navigate(it) }
                }
                adoptAt = index
                onState(navigator.state.value)
            }
        }
    }

    private fun forwardTo(index: Int) {
        for (i in current + 1..index) {
            val path = paths.getOrNull(i) ?: continue
            val route = stackOf(path)?.lastOrNull() ?: continue
            // Pushed from the screen on top, so two panes rebuild the detail chain instead of replacing it;
            // the same address twice running was a duplicate, and is one again.
            navigator.dispatch(
                NavCommand.Push(
                    route,
                    twoPane = navigator.twoPane,
                    duplicate = path == paths.getOrNull(i - 1),
                    from = navigator.state.value.top?.uid,
                ),
            )
        }
        adoptAt = index
        onState(navigator.state.value)
    }

    private fun set(index: Int, uid: String, path: String) {
        while (uids.size <= index) {
            uids += null
            paths += null
        }
        uids[index] = uid
        paths[index] = path
    }

    private fun truncate(size: Int) {
        while (uids.size > size) {
            uids.removeAt(uids.lastIndex)
            paths.removeAt(paths.lastIndex)
        }
    }

    private companion object {
        /** A host no link ever uses: the resolver's paths, without a real origin. */
        const val HOST = "stapel.history.invalid"
    }
}
