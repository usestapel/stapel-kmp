package stapel.navigation

import kotlinx.serialization.Serializable
import stapel.navigation.NavAuthState.Anonymous
import stapel.navigation.NavAuthState.Member
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@Serializable data object MailListRoute : Route
@Serializable data class MailRoute(val id: String) : Route
@Serializable data object CoverRoute : Route

private val paneManifest = NavManifest(
    "test:pane-ui", "0",
    listOf(
        DestinationSpec(
            id = DestinationId("mail.list"), routeClass = MailListRoute::class, serializer = MailListRoute.serializer(),
            path = PathPattern("mail"), codec = PathCodec.constant(MailListRoute), labelKey = "mail", icon = NavIcons.Message,
            placement = Placement.Top, menuVisibleDefault = false, requiresAuth = true, order = 50, pane = PaneRole.List,
        ),
        DestinationSpec(
            id = DestinationId("mail.item"), routeClass = MailRoute::class, serializer = MailRoute.serializer(),
            path = PathPattern("m/:id"), labelKey = "mail.item", icon = NavIcons.Message,
            codec = PathCodec({ p, _ -> p["id"]?.let(::MailRoute) }, { RouteAddress(path = mapOf("id" to it.id)) }),
            placement = Placement.Submenu(DestinationId("mail.list")), menuVisibleDefault = false, requiresAuth = true, order = 1,
            pane = PaneRole.Detail,
        ),
        DestinationSpec(
            id = DestinationId("x.cover"), routeClass = CoverRoute::class, serializer = CoverRoute.serializer(),
            path = PathPattern("/cover"), codec = PathCodec.constant(CoverRoute), labelKey = "cover", icon = NavIcons.Apps,
            placement = Placement.Top, menuVisibleDefault = false, requiresAuth = true, order = 60, presentation = Presentation.Cover,
        ),
    ),
)

private val nav = resolveNav(listOf(authManifest, appManifest, paneManifest))

class PaneTest {
    private fun start(auth: NavAuthState = Member) = initialNavState(nav, redirectPolicy, auth)

    private fun NavState.then(vararg commands: NavCommand): NavState =
        commands.fold(this) { s, c -> reduceNav(s, c, nav, redirectPolicy).state }

    private fun push(route: Route) = NavCommand.Push(route)

    private fun PaneLayout.routes() = Triple(list.map { it.route }, detail.map { it.route }, above.map { it.route })

    @Test
    fun theListPaneIsFixedWidthAndWiderAbove1100() {
        // 767 dp is a Phone by the token breakpoints (tablet = 768); the shell's tests hold that mapping.
        assertNull(PaneMetrics.listPaneWidthDp(WidthClass.Phone, 767f), "a phone has one pane")
        assertEquals(350, PaneMetrics.listPaneWidthDp(WidthClass.Tablet, 768f))
        assertEquals(350, PaneMetrics.listPaneWidthDp(WidthClass.Tablet, 1100f), "1100 itself is not wider than 1100")
        assertEquals(450, PaneMetrics.listPaneWidthDp(WidthClass.Tablet, 1101f))
        assertEquals(450, PaneMetrics.listPaneWidthDp(WidthClass.Desktop, 1400f))
    }

    @Test
    fun aDrilledDestinationLandsInTheDetailPaneAndTheTabRootStaysInTheList() {
        val s = start().then(push(ThreadRoute("7")))
        val wide = s.panes(nav, twoPane = true)
        assertTrue(wide.twoPane)
        assertEquals(Triple(listOf<Route>(InboxRoute), listOf<Route>(ThreadRoute("7")), emptyList()), wide.routes())
        assertFalse(s.panes(nav, twoPane = false).twoPane, "a phone draws one pane")
    }

    @Test
    fun aListDestinationAboveTheTabRootJoinsTheListPane() {
        val s = start().then(push(MailListRoute), push(MailRoute("m1")))
        assertEquals(Triple(listOf(InboxRoute, MailListRoute), listOf<Route>(MailRoute("m1")), emptyList()), s.panes(nav, true).routes())
        // A list opened from inside the detail pane stays there: only a contiguous prefix is the list.
        val deeper = start().then(push(ThreadRoute("1")), push(MailListRoute))
        assertEquals(listOf<Route>(InboxRoute), deeper.panes(nav, true).list.map { it.route })
        assertEquals(listOf(ThreadRoute("1"), MailListRoute), deeper.panes(nav, true).detail.map { it.route })
    }

    @Test
    fun aCoverOrADialogIsDrawnOverBothPanes() {
        val cover = start().then(push(ThreadRoute("1")), push(CoverRoute), push(ItemRoute("x")))
        assertEquals(Triple(listOf<Route>(InboxRoute), listOf<Route>(ThreadRoute("1")), listOf(CoverRoute, ItemRoute("x"))), cover.panes(nav, true).routes())
        val dialog = start().then(push(ThreadRoute("1")), push(ConfirmRoute))
        assertEquals(listOf<Route>(ConfirmRoute), dialog.panes(nav, true).above.map { it.route })
    }

    @Test
    fun withoutATabHostThereIsNoSplit() {
        val signIn = start(Anonymous)
        assertEquals(listOf<Route>(LoginRoute), signIn.visibleRoutes())
        assertFalse(signIn.panes(nav, true).twoPane, "the sign-in screen alone is never squeezed into a list pane")
    }

    @Test
    fun backPopsTheDetailStackThenClearsTheDetailThenActsOnTheList() {
        var s = start().then(push(MailListRoute), push(MailRoute("m1")), push(ThreadRoute("t")))
        assertEquals(listOf(MailRoute("m1"), ThreadRoute("t")), s.panes(nav, true).detail.map { it.route })
        s = s.then(NavCommand.Back)
        assertEquals(listOf<Route>(MailRoute("m1")), s.panes(nav, true).detail.map { it.route }, "the detail pane's own stack first")
        s = s.then(NavCommand.Back)
        assertEquals(emptyList(), s.panes(nav, true).detail, "then the detail is cleared: the placeholder shows")
        assertEquals(listOf(InboxRoute, MailListRoute), s.panes(nav, true).list.map { it.route }, "the list pane untouched so far")
        s = s.then(NavCommand.Back)
        assertEquals(listOf<Route>(InboxRoute), s.panes(nav, true).list.map { it.route }, "only then the list pane")
        assertSame(s, s.then(NavCommand.Back), "at the tab root nothing is left to pop")
    }

    @Test
    fun inTwoPanesAPushReplacesTheDetailInsteadOfStacking() {
        fun wide(route: Route) = NavCommand.Push(route, twoPane = true)
        // From the list: one thread, then another one: the second takes the first one's place.
        var s = start().then(wide(ThreadRoute("1")), wide(ThreadRoute("2")))
        assertEquals(listOf<Route>(ThreadRoute("2")), s.panes(nav, true).detail.map { it.route })
        // A push nobody signs (the shell, a drawer): still one screen in the pane, no arrow.
        s = s.then(wide(ItemRoute("x")))
        assertEquals(listOf<Route>(ItemRoute("x")), s.panes(nav, true).detail.map { it.route })
        assertFalse(s.panes(nav, true).showsBack)
        assertEquals(listOf<Route>(InboxRoute), s.panes(nav, true).list.map { it.route }, "the list pane is untouched")
        // Back clears the detail: the placeholder shows.
        assertEquals(emptyList(), s.then(NavCommand.Back).panes(nav, true).detail)
        // The same item again keeps its entry (and so its screen's state).
        assertSame(s, s.then(wide(ItemRoute("x"))))
        // A list destination joins the list pane; a cover goes over both panes: both are pushed.
        val list = start().then(wide(MailListRoute), wide(MailRoute("a")), wide(MailRoute("b")))
        assertEquals(Triple(listOf(InboxRoute, MailListRoute), listOf<Route>(MailRoute("b")), emptyList()), list.panes(nav, true).routes())
        val cover = s.then(wide(CoverRoute))
        assertEquals(listOf<Route>(CoverRoute), cover.panes(nav, true).above.map { it.route })
        // On a phone the same pushes stack, each with its back arrow.
        val phone = start().then(push(ThreadRoute("1")), push(ThreadRoute("2")))
        assertEquals(listOf(InboxRoute, ThreadRoute("1"), ThreadRoute("2")), phone.visibleRoutes())
        assertTrue(phone.panes(nav, false).showsBack)
    }

    @Test
    fun inTwoPanesChoosingTheScreenOnTopOfADeeperDetailStillSelectsIt() {
        // A detail built on a phone, then widened: the row of the screen on top is chosen in the list.
        val s = start().then(push(ThreadRoute("1")), push(ItemRoute("x")), NavCommand.Push(ItemRoute("x"), twoPane = true))
        assertEquals(listOf<Route>(ItemRoute("x")), s.panes(nav, true).detail.map { it.route })
    }

    /** A two-pane push asked for by the entry [from] picks in the state it is applied to. */
    private fun NavState.ask(route: Route, twoPane: Boolean = true, from: (PaneLayout) -> StackEntry) =
        then(NavCommand.Push(route, twoPane = twoPane, from = from(panes(nav, twoPane)).uid))

    private val list: (PaneLayout) -> StackEntry = { it.list.last() }
    private val detail: (PaneLayout) -> StackEntry = { it.detail.last() }

    private fun NavState.detailRoutes() = panes(nav, true).detail.map { it.route }

    @Test
    fun aPushFromTheDetailStacksInItAndAPushFromTheListReplacesIt() {
        var s = start().ask(ThreadRoute("1"), from = list).ask(ItemRoute("x"), from = detail).ask(ItemRoute("y"), from = detail)
        assertEquals(listOf(ThreadRoute("1"), ItemRoute("x"), ItemRoute("y")), s.detailRoutes())
        assertTrue(s.panes(nav, true).showsBack)
        // Narrowed to one pane: the list, then the chain in order.
        assertEquals(listOf(InboxRoute, ThreadRoute("1"), ItemRoute("x"), ItemRoute("y")), s.visibleRoutes())
        s = s.then(NavCommand.Back)
        assertEquals(listOf(ThreadRoute("1"), ItemRoute("x")), s.detailRoutes(), "back returns to the previous detail")
        s = s.ask(ThreadRoute("2"), from = list)
        assertEquals(listOf<Route>(ThreadRoute("2")), s.detailRoutes(), "a row of the list replaces the whole chain")
    }

    @Test
    fun rowBAfterRowASelectsBInTwoPanesAndOpensOnlyAOnAPhone() {
        val wide = start()
        val row = wide.top!!.uid
        val selected = wide.then(NavCommand.Push(ThreadRoute("a"), twoPane = true, from = row), NavCommand.Push(ThreadRoute("b"), twoPane = true, from = row))
        assertEquals(listOf<Route>(ThreadRoute("b")), selected.detailRoutes(), "the list is still the top of its pane")
        val phone = wide.then(NavCommand.Push(ThreadRoute("a"), from = row), NavCommand.Push(ThreadRoute("b"), from = row))
        assertEquals(listOf(InboxRoute, ThreadRoute("a")), phone.visibleRoutes(), "two fast taps opened two screens")
    }

    @Test
    fun aPushWhoseScreenIsNoLongerInFrontIsDropped() {
        val open = start().then(push(ThreadRoute("1")))
        val origin = open.top!!.uid
        fun NavState.dropped(twoPane: Boolean, why: String) {
            val command = NavCommand.Push(ItemRoute("late"), twoPane = twoPane, from = origin)
            val reduction = reduceNav(this, command, nav, redirectPolicy)
            assertSame(this, reduction.state, "$why (twoPane=$twoPane)")
            assertNull(reduction.refused)
        }
        for (twoPane in listOf(false, true)) {
            open.then(push(ConfirmRoute)).dropped(twoPane, "a dialog over it")
            open.then(push(CoverRoute)).dropped(twoPane, "a cover over it")
            open.then(NavCommand.SelectTab(DestinationId("profiles.settings"))).dropped(twoPane, "another tab selected")
            open.then(NavCommand.Back).dropped(twoPane, "the screen was left")
            open.then(push(ItemRoute("next"))).dropped(twoPane, "a screen over it")
            // The same request without an origin is the app's, and goes through.
            assertEquals(ItemRoute("late"), open.then(push(ConfirmRoute), NavCommand.Push(ItemRoute("late"), twoPane = twoPane)).top?.route)
        }
        // A dialog's own screen is the one in front.
        val dialog = open.then(push(ConfirmRoute))
        assertEquals(ItemRoute("y"), dialog.then(NavCommand.Push(ItemRoute("y"), from = dialog.top!!.uid)).top?.route)
    }

    @Test
    fun theBackArrowDependsOnThePane() {
        val first = start().then(push(ThreadRoute("1")))
        assertFalse(first.panes(nav, true).showsBack, "the first detail screen: the list is right there")
        assertTrue(first.panes(nav, false).showsBack, "on a phone every drilled screen shows back")
        val second = first.then(push(ItemRoute("2")))
        assertTrue(second.panes(nav, true).showsBack, "two panes: the detail pane has a screen of its own to return to")
        assertTrue(second.panes(nav, false).showsBack)
        assertFalse(start().panes(nav, true).showsBack, "the tab root alone")
        assertFalse(start().panes(nav, false).showsBack)
        val list = start().then(push(MailListRoute))
        assertTrue(list.panes(nav, true).showsBack, "an empty detail: the list pane's own depth decides")
        val cover = first.then(push(CoverRoute))
        assertTrue(cover.panes(nav, true).showsBack, "a cover over the panes goes back like on a phone")
    }

    @Test
    fun crossingTheBreakpointBothWaysKeepsEveryEntryAndChangesNoState() {
        val s = start().then(push(ThreadRoute("1")), push(ItemRoute("2")))
        val phone = s.panes(nav, false)
        val wide = s.panes(nav, true)
        // The same entries (uid and route) in both layouts: nothing is recreated or re-pushed.
        val all = { p: PaneLayout -> p.list + p.detail + p.above }
        assertEquals(s.visible, all(phone))
        assertEquals(s.visible, all(wide))
        assertEquals(phone.detail, wide.detail, "phone -> two panes: the open destination is the detail pane's stack")
        assertEquals(s.top, phone.detail.last(), "two panes -> phone: it is the top of the one stack, over the list")
    }

    @Test
    fun repeatedFlipsCannotThrash() {
        val s = start().then(push(MailListRoute), push(MailRoute("m1")))
        val wide = s.panes(nav, true)
        val phone = s.panes(nav, false)
        repeat(200) { i ->
            val p = s.panes(nav, i % 2 == 0)
            assertEquals(if (i % 2 == 0) wide else phone, p, "flip $i is a pure function of (state, width)")
        }
    }

    @Test
    fun theSelectionIsTheDetailRootInTwoPanesOnly() {
        val s = start().then(push(MailListRoute), push(MailRoute("m1")))
        assertEquals(MailRoute("m1"), s.panes(nav, true).selected?.route)
        val deeper = s.then(push(ThreadRoute("t")))
        assertEquals(MailRoute("m1"), deeper.panes(nav, true).selected?.route, "a screen pushed inside the pane keeps the selection")
        assertNull(s.panes(nav, false).selected, "a phone shows no list beside the detail")
        assertNull(s.then(NavCommand.Back).panes(nav, true).selected, "the placeholder selects nothing")
    }
}
