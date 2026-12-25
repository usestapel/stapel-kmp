package stapel.navigation.compose

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import stapel.navigation.FlowId
import stapel.navigation.NavAuthState
import stapel.navigation.NavIcons
import stapel.navigation.NavPolicy
import stapel.navigation.PathCodec
import stapel.navigation.Placement
import stapel.navigation.Route
import stapel.navigation.RouteAddress
import stapel.navigation.StapelNavigator
import stapel.navigation.DestinationId
import stapel.navigation.resolveNav
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Serializable data object HHome : Route
@Serializable data class HItem(val id: String) : Route
@Serializable data object HSignIn : Route
@Serializable data object HSecret : Route

/**
 * A session history that behaves like the browser's: push drops the forward entries, `go` and the user's
 * buttons move the position and report the entry moved to (a `go` of the app's own is reported later, as
 * `popstate` is), and moving before the first entry leaves the page.
 */
private class FakeHistory(startPath: String = "", startIndex: Int? = null) : BrowserHistory {
    val entries = mutableListOf(startIndex to startPath)
    var position = 0
    var left = false
    private var listener: ((Int?) -> Unit)? = null
    private val pending = ArrayDeque<Int?>()

    override val index: Int? get() = entries[position].first
    override fun path(): String = entries[position].second

    override fun push(index: Int, path: String) {
        while (entries.size > position + 1) entries.removeAt(entries.lastIndex)
        entries += index to path
        position += 1
    }

    override fun replace(index: Int, path: String) {
        entries[position] = index to path
    }

    override fun go(delta: Int) {
        val target = position + delta
        if (target < 0) {
            left = true
            return
        }
        position = target.coerceAtMost(entries.lastIndex)
        pending += entries[position].first
    }

    /** Delivers the `popstate` events of the app's own `go` calls. */
    fun settle() {
        while (pending.isNotEmpty()) listener?.invoke(pending.removeFirst())
    }

    fun userBack() {
        if (position == 0) {
            left = true
            return
        }
        position -= 1
        listener?.invoke(entries[position].first)
        settle()
    }

    fun userForward() {
        position += 1
        listener?.invoke(entries[position].first)
        settle()
    }

    /** The user types an address in the same page: a new entry with no state of ours. */
    fun userTypes(path: String) {
        while (entries.size > position + 1) entries.removeAt(entries.lastIndex)
        entries += null to path
        position += 1
        listener?.invoke(null)
        settle()
    }

    override fun listen(onPop: (Int?) -> Unit): () -> Unit {
        listener = onPop
        return { listener = null }
    }

    val paths: List<String> get() = entries.map { it.second }
    val address: String get() = entries[position].second
}

internal val historyContribution: NavContribution = navContribution("test:history", "0") {
    destination<HHome>(id = "h.home", path = "home", labelKey = "home", icon = NavIcons.Home, codec = PathCodec.constant(HHome), order = 1) { }
    destination<HItem>(
        id = "h.item", path = "i/:id", labelKey = "item", icon = NavIcons.Apps,
        codec = PathCodec({ p, _ -> p["id"]?.let(::HItem) }, { RouteAddress(path = mapOf("id" to it.id)) }),
        placement = Placement.Submenu(DestinationId("h.home")), menuVisibleDefault = false,
    ) { }
    destination<HSignIn>(
        id = "h.sign_in", path = "/login", labelKey = "login", icon = NavIcons.Login, codec = PathCodec.constant(HSignIn),
        requiresAuth = false, menuVisibleDefault = false, flow = FlowId("h.sign_in"),
    ) { }
    destination<HSecret>(
        id = "h.secret", path = "/secret", labelKey = "secret", icon = NavIcons.Apps, codec = PathCodec.constant(HSecret),
        menuVisibleDefault = false,
    ) { }
}

internal val historyPolicy: NavPolicy = NavPolicy(signIn = DestinationId("h.sign_in"), home = DestinationId("h.home"))

class HistorySyncTest {
    private val nav = resolveNav(listOf(historyContribution.manifest))
    private val policy = historyPolicy

    private class Rig(val history: FakeHistory, val navigator: StapelNavigator, val auth: MutableStateFlow<NavAuthState>, val sync: HistorySync) {
        fun sync() = sync.onState(navigator.state.value)
    }

    private fun rig(
        history: FakeHistory = FakeHistory(),
        auth: NavAuthState = NavAuthState.Member,
        back: ((StapelNavigator) -> Unit)? = null,
    ): Rig {
        val flow = MutableStateFlow(auth)
        val navigator = StapelNavigator(nav, policy, { flow }, CoroutineScope(Dispatchers.Unconfined))
        val sync = HistorySync(history, navigator) { if (back != null) back(navigator) else navigator.back() }
        history.listen(sync::onPop)
        sync.start()
        return Rig(history, navigator, flow, sync)
    }

    private fun Rig.top(): Route? = navigator.state.value.top?.route

    @Test
    fun everyPushIsABrowserEntryAndTheAddressIsTheTopScreensPath() {
        val r = rig()
        assertEquals(listOf("/app/home"), r.history.paths)
        r.navigator.navigate(HItem("7")); r.sync()
        r.navigator.navigate(HItem("8")); r.sync()
        assertEquals(listOf("/app/home", "/app/home/i/7", "/app/home/i/8"), r.history.paths)
        assertEquals(2, r.history.position)
    }

    @Test
    fun browserBackIsTheAppsBackAndForwardReopensTheScreen() {
        val r = rig()
        r.navigator.navigate(HItem("7")); r.sync()
        r.history.userBack()
        assertEquals(HHome, r.top())
        assertEquals("/app/home", r.history.address)
        r.history.userForward()
        assertEquals(HItem("7"), r.top())
        assertEquals("/app/home/i/7", r.history.address)
        assertEquals(2, r.history.entries.size, "forward reuses the entry, it adds none")
    }

    @Test
    fun anInAppBackMovesTheBrowserBackInsteadOfAddingAnEntry() {
        val r = rig()
        r.navigator.navigate(HItem("7")); r.sync()
        r.navigator.back(); r.sync()
        r.history.settle()
        assertEquals(0, r.history.position)
        assertEquals("/app/home", r.history.address)
        assertEquals(2, r.history.entries.size, "the left screen stays as the forward entry")
    }

    @Test
    fun backAtTheRootLeavesTheApp() {
        val r = rig()
        r.history.userBack()
        assertTrue(r.history.left)
        // A stale entry (written before a sign-out reset the stack): back from it at the root leaves too.
        val s = rig()
        s.navigator.navigate(HItem("7")); s.sync()
        s.navigator.replaceAll(HHome); s.sync()
        assertEquals(1, s.navigator.state.value.visible.size)
        s.history.userBack()
        assertTrue(s.history.left, "past the app's first entry")
    }

    @Test
    fun aBackHandlerThatKeepsTheScreenPutsTheBrowserBackWhereItWas() {
        val r = rig(back = { /* an interceptor took it */ })
        r.navigator.navigate(HItem("7")); r.sync()
        r.history.userBack()
        assertEquals(HItem("7"), r.top())
        assertEquals(1, r.history.position)
        assertEquals("/app/home/i/7", r.history.address)
    }

    @Test
    fun aColdStartOnADeepAddressOpensTheStackWithAnEntryPerScreen() {
        val r = rig(FakeHistory("/app/home/i/7"))
        assertEquals(HItem("7"), r.top())
        assertEquals(listOf("/app/home", "/app/home/i/7"), r.history.paths)
        r.history.userBack()
        assertEquals(HHome, r.top(), "back leads up the stack")
    }

    @Test
    fun aReloadRewritesTheCurrentEntryOnly() {
        val history = FakeHistory("/app/home/i/7", startIndex = 3)
        val r = rig(history)
        assertEquals(HItem("7"), r.top())
        assertEquals(1, history.entries.size)
        assertEquals(3 to "/app/home/i/7", history.entries.single())
        history.entries.add(0, 2 to "/secret")
        history.position = 1
        history.userBack()
        assertEquals(HSecret, r.top(), "an entry from before the reload opens its own address")
        assertEquals("/secret", history.address)
    }

    @Test
    fun theSignInWallKeepsTheIntendedAddress() {
        val r = rig(FakeHistory("/secret"), auth = NavAuthState.Anonymous)
        assertEquals(HSignIn, r.top())
        assertEquals("/secret", r.history.address, "the address keeps what the user asked for")
        r.auth.value = NavAuthState.Member; r.sync()
        assertEquals(HSecret, r.top())
        assertEquals("/secret", r.history.address)
    }

    @Test
    fun forwardRebuildsTheDetailChainOfTwoPanes() {
        val r = rig()
        r.navigator.twoPane = true
        r.navigator.navigate(HItem("7")); r.sync()
        r.navigator.boundTo(r.navigator.state.value.top!!.uid).navigate(HItem("8")); r.sync()
        r.history.userBack()
        assertEquals(HItem("7"), r.top())
        r.history.userForward()
        assertEquals(listOf(HHome, HItem("7"), HItem("8")), r.navigator.state.value.visible.map { it.route })
        r.history.userBack()
        assertEquals(HItem("7"), r.top())
    }

    @Test
    fun forwardReopensADuplicateAsOne() {
        val r = rig()
        r.navigator.navigate(HItem("7")); r.sync()
        r.navigator.navigate(HItem("7"), duplicate = true); r.sync()
        r.history.userBack()
        assertEquals(2, r.navigator.state.value.visible.size)
        r.history.userForward()
        assertEquals(listOf(HHome, HItem("7"), HItem("7")), r.navigator.state.value.visible.map { it.route })
    }

    @Test
    fun theAddressOfTheScreenShownTypedAgainCostsNoBack() {
        val r = rig()
        r.navigator.navigate(HItem("7")); r.sync()
        r.history.userTypes("/app/home/i/7")
        assertEquals(1, r.history.position, "back on the screen's own entry")
        assertEquals(2, r.navigator.state.value.visible.size)
        r.history.userBack()
        assertEquals(HHome, r.top())
        assertEquals(0, r.history.position)
    }

    @Test
    fun aTypedAddressOpensItsScreen() {
        val r = rig()
        r.history.userTypes("/app/home/i/9")
        assertEquals(HItem("9"), r.top())
        assertEquals("/app/home/i/9", r.history.address)
        r.history.userBack()
        assertEquals("/app/home", r.history.address)
    }
}
