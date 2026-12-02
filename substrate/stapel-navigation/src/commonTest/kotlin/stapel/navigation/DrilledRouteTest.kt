package stapel.navigation

import kotlinx.serialization.Serializable
import stapel.navigation.NavAuthState.Anonymous
import stapel.navigation.NavAuthState.Member
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One destination for the list and a drilled item (`?c=<id>`), like the chat's conversations. */
@Serializable data class ConvRoute(val c: String? = null) : Route

/** A child of the settings tab with an optional filter. */
@Serializable data class SettingsFilterRoute(val tag: String? = null) : Route

private val convCodec = PathCodec<ConvRoute>(
    { _, q -> ConvRoute(q["c"]?.firstOrNull()) },
    { r -> RouteAddress(query = r.c?.let { mapOf("c" to listOf(it)) } ?: emptyMap()) },
)

private val drilledManifest = NavManifest(
    "test:drilled-ui", "0",
    listOf(
        dest("conv.list", "conv", ConvRoute.serializer(), convCodec, order = 20),
        dest(
            "settings.filter", "filter", SettingsFilterRoute.serializer(),
            PathCodec({ _, q -> SettingsFilterRoute(q["tag"]?.firstOrNull()) }, { r -> RouteAddress(query = r.tag?.let { mapOf("tag" to listOf(it)) } ?: emptyMap()) }),
            placement = Placement.Submenu(DestinationId("profiles.settings")), menu = false,
        ),
        dest("hidden.top", "hidden", ConvRouteHidden.serializer(),
            PathCodec({ _, q -> ConvRouteHidden(q["c"]?.firstOrNull()) }, { r -> RouteAddress(query = r.c?.let { mapOf("c" to listOf(it)) } ?: emptyMap()) }),
            menu = false, order = 30),
    ),
)

@Serializable data class ConvRouteHidden(val c: String? = null) : Route

private val nav = resolveNav(listOf(authManifest, appManifest, drilledManifest))
private val CONV = DestinationId("conv.list")
private val SETTINGS = DestinationId("profiles.settings")

class DrilledRouteTest {
    private val links = DeepLinkResolver(nav, DeepLinkConfig(setOf("demoapp"), setOf("demo.example")))

    private fun start(auth: NavAuthState = Member) = initialNavState(nav, redirectPolicy, auth)

    private fun NavState.then(vararg commands: NavCommand): NavState =
        commands.fold(this) { s, c -> reduceNav(s, c, nav, redirectPolicy).state }

    @Test
    fun aDrilledRouteOfATabPairsWithTheTabsDefaultRoute() {
        assertEquals(listOf(ConvRoute(), ConvRoute("7")), nav.syntheticStack(ConvRoute("7")))
        assertEquals(listOf(ConvRoute()), nav.syntheticStack(ConvRoute()), "the default route alone is its own stack")
        assertEquals(CONV, nav.tabHome(CONV))
    }

    @Test
    fun aDrilledRouteOfADestinationUnderATabPairsWithItsOwnDefaultAfterTheAncestors() {
        assertEquals(listOf(SettingsRoute, SettingsFilterRoute(), SettingsFilterRoute("x")), nav.syntheticStack(SettingsFilterRoute("x")))
        assertEquals(SETTINGS, nav.tabHome(DestinationId("settings.filter")))
    }

    @Test
    fun outsideEveryTabARouteStaysAlone() {
        assertNull(nav.tabHome(DestinationId("hidden.top")), "not menu-visible: never a tab")
        assertEquals(listOf<Route>(ConvRouteHidden("1")), nav.syntheticStack(ConvRouteHidden("1")))
        assertEquals(listOf<Route>(ItemRoute("1")), nav.syntheticStack(ItemRoute("1")))
        assertEquals(listOf<Route>(QrRoute("k")), nav.syntheticStack(QrRoute("k")))
    }

    @Test
    fun aLinkToADrilledRouteSelectsItsTabAndBackLeadsToTheTabRoot() {
        val from = start().then(NavCommand.SelectTab(SETTINGS), NavCommand.Push(SecurityRoute))
        val match = links.resolve("demoapp://app/conv?c=42")!!
        assertEquals(listOf(ConvRoute(), ConvRoute("42")), match.stack)
        val opened = from.then(NavCommand.OpenStack(match.stack))
        assertEquals(CONV, opened.selectedTab)
        assertEquals(listOf(ConvRoute(), ConvRoute("42")), opened.visibleRoutes())
        assertTrue(opened.root.isEmpty())
        val wide = opened.panes(nav, twoPane = true)
        assertEquals(listOf<Route>(ConvRoute()), wide.list.map { it.route }, "in two panes the item sits beside its list")
        assertEquals(listOf<Route>(ConvRoute("42")), wide.detail.map { it.route })
        assertEquals(listOf<Route>(ConvRoute()), opened.then(NavCommand.Back).visibleRoutes(), "on a phone back reaches the list")
    }

    @Test
    fun replaceAllAndTheReturnAfterSignInBuildTheSameStackAsALink() {
        val link = links.resolve("demoapp://app/conv?c=9")!!.stack
        val replaced = start().then(NavCommand.ReplaceAll(ConvRoute("9")))
        assertEquals(link, replaced.visibleRoutes())
        assertEquals(CONV, replaced.selectedTab)
        val refused = reduceNav(start(Anonymous), NavCommand.Push(ConvRoute("9")), nav, redirectPolicy)
        assertIs<GuardDecision.SignIn>(refused.refused)
        assertEquals(link, refused.state.pendingReturn)
        val back = refused.state.then(NavCommand.AuthChanged(Member))
        assertEquals(CONV, back.selectedTab)
        assertEquals(link, back.visibleRoutes())
    }

    @Test
    fun aPushStaysInContextLikeAnyDrilledScreen() {
        // A push is "open from here": a conversation opened from the settings tab is drilled there.
        val s = start().then(NavCommand.SelectTab(SETTINGS), NavCommand.Push(ConvRoute("3")))
        assertEquals(SETTINGS, s.selectedTab)
        assertEquals(listOf(SettingsRoute, ConvRoute("3")), s.visibleRoutes())
        val inTab = start().then(NavCommand.SelectTab(CONV), NavCommand.Push(ConvRoute("3")))
        assertEquals(listOf(ConvRoute(), ConvRoute("3")), inTab.visibleRoutes(), "from its own list: the same stack as a link")
    }

    // ── Replace ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun replaceInTwoPanesReplacesTheDetailStackWithOneFreshEntry() {
        val s = start().then(NavCommand.SelectTab(CONV), NavCommand.Push(ConvRoute("a")), NavCommand.Push(ItemRoute("x")))
        val before = s.panes(nav, true)
        assertEquals(listOf(ConvRoute("a"), ItemRoute("x")), before.detail.map { it.route })
        val r = s.then(NavCommand.Replace(ConvRoute("b"), twoPane = true))
        val after = r.panes(nav, true)
        assertEquals(before.list, after.list, "the list pane keeps its entries")
        assertEquals(listOf<Route>(ConvRoute("b")), after.detail.map { it.route })
        assertTrue(after.detail.single().uid !in s.visible.map { it.uid }, "a new entry, not a reused one")
        assertEquals(listOf<Route>(ConvRoute()), r.then(NavCommand.Back).visibleRoutes(), "back returns to the list, not to the old item")
        assertEquals(s.nextUid + 1, r.nextUid, "one reduction, one new uid")
    }

    @Test
    fun replaceInTwoPanesWithAnEmptyDetailPushesIntoIt() {
        val s = start().then(NavCommand.SelectTab(CONV))
        val r = s.then(NavCommand.Replace(ConvRoute("b"), twoPane = true))
        assertEquals(listOf(ConvRoute(), ConvRoute("b")), r.visibleRoutes())
    }

    @Test
    fun replaceOnAPhoneReplacesOnlyTheTopWithAFreshEntry() {
        val s = start().then(NavCommand.SelectTab(CONV), NavCommand.Push(ConvRoute("a")), NavCommand.Push(ItemRoute("x")))
        val r = s.then(NavCommand.Replace(ItemRoute("y")))
        assertEquals(listOf(ConvRoute(), ConvRoute("a"), ItemRoute("y")), r.visibleRoutes())
        assertNotEquals(s.top!!.uid, r.top!!.uid, "unlike singleTop, the entry is new")
        val single = s.then(NavCommand.Push(ItemRoute("y"), singleTop = true))
        assertEquals(s.top!!.uid, single.top!!.uid, "singleTop keeps the entry")
    }

    @Test
    fun replaceNeverReplacesATabRootAndATabDefaultSwitchesTab() {
        val root = start().then(NavCommand.SelectTab(CONV))
        val r = root.then(NavCommand.Replace(ConvRoute("a")))
        assertEquals(listOf(ConvRoute(), ConvRoute("a")), r.visibleRoutes(), "a tab keeps its root: pushed above it")
        val tab = root.then(NavCommand.Push(ConvRoute("a")), NavCommand.Replace(SettingsRoute))
        assertEquals(SETTINGS, tab.selectedTab)
    }

    @Test
    fun replaceUnderADialogActsOnTheTopAsOnAPhone() {
        val s = start().then(NavCommand.SelectTab(CONV), NavCommand.Push(ConvRoute("a")), NavCommand.Push(ConfirmRoute))
        val r = s.then(NavCommand.Replace(ItemRoute("z"), twoPane = true))
        assertEquals(listOf(ConvRoute(), ConvRoute("a"), ItemRoute("z")), r.visibleRoutes())
    }

    @Test
    fun replaceIsGuarded() {
        val anon = start(Anonymous)
        val r = reduceNav(anon, NavCommand.Replace(ConvRoute("q")), nav, redirectPolicy)
        assertIs<GuardDecision.SignIn>(r.refused)
        assertEquals(listOf(ConvRoute(), ConvRoute("q")), r.state.pendingReturn)
    }
}
