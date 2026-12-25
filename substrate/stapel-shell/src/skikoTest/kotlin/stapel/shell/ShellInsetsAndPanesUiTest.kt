package stapel.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import stapel.navigation.DestinationId
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.NavIcons
import stapel.navigation.NavPolicy
import stapel.navigation.PaneRole
import stapel.navigation.PathCodec
import stapel.navigation.Placement
import stapel.navigation.Route
import stapel.navigation.RouteAddress
import stapel.navigation.StapelNavigator
import stapel.navigation.compose.navContribution
import stapel.navigation.compose.rememberStapelNavigator
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import stapel.ui.StapelIconIds
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.skin.LocalStapelTopChromeInset
import stapel.ui.skin.SkinChrome
import stapel.ui.skin.SkinChromeKey
import stapel.ui.skin.SkinExtensionKey
import stapel.ui.skin.StapelSkin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Serializable data object InsetHomeRoute : Route
@Serializable data object InsetOtherRoute : Route
@Serializable data object InboxListRoute : Route
@Serializable data class InboxItemRoute(val id: String) : Route
@Serializable data class DrillRoute(val n: Int) : Route

/** Fake system insets: distinct per side, so a side applied twice or not at all shows in the bounds. */
private val FAKE = WindowInsets(left = 10.dp, top = 24.dp, right = 12.dp, bottom = 16.dp)
// Below the test window's height, so the shell's box is exactly this tall.
private val HEIGHT = 700.dp
/** The test window's width: a wider shell is cut to it. */
private val TEST_WINDOW = 1024.dp

private val contribution = navContribution("test:insets-ui", "0") {
    // A screen that applies the same insets itself, the way StapelPage applies the system ones.
    val page: @androidx.compose.runtime.Composable () -> Unit = {
        Box(Modifier.fillMaxSize().windowInsetsPadding(FAKE)) { Box(Modifier.fillMaxSize().testTag("inner")) }
    }
    destination<InsetHomeRoute>(id = "i.home", path = "home", labelKey = "i.home", icon = NavIcons.Home, codec = PathCodec.constant(InsetHomeRoute), order = 1) { page() }
    destination<InsetOtherRoute>(id = "i.other", path = "other", labelKey = "i.other", icon = NavIcons.Bell, codec = PathCodec.constant(InsetOtherRoute), order = 2) { page() }
    destination<DrillRoute>(
        id = "i.drill", path = "/drill/:n", labelKey = "i.drill", icon = NavIcons.Apps,
        codec = PathCodec({ p, _ -> p["n"]?.toIntOrNull()?.let(::DrillRoute) }, { RouteAddress(path = mapOf("n" to it.n.toString())) }),
        menuVisibleDefault = false,
    ) { BasicText("drill ${it.n}", Modifier.testTag("drill-${it.n}")) }
    destination<InboxListRoute>(
        id = "i.inbox", path = "inbox", labelKey = "i.inbox", icon = NavIcons.Message, codec = PathCodec.constant(InboxListRoute),
        menuVisibleDefault = false, pane = PaneRole.List,
    ) { BasicText("inbox", Modifier.testTag("inbox-list")) }
    destination<InboxItemRoute>(
        id = "i.item", path = "m/:id", labelKey = "i.item", icon = NavIcons.Message,
        codec = PathCodec({ p, _ -> p["id"]?.let(::InboxItemRoute) }, { RouteAddress(path = mapOf("id" to it.id)) }),
        placement = Placement.Submenu(DestinationId("i.inbox")), menuVisibleDefault = false, pane = PaneRole.Detail,
    ) { BasicText("item ${it.id}", Modifier.testTag("inbox-item")) }
}

@OptIn(ExperimentalTestApi::class)
private class InsetsHarness(
    val test: ComposeUiTest,
    template: ShellTemplate = ShellTemplate.AdaptiveTabs,
    private val skin: StapelSkin = FoundationSkin,
    wideLayout: WideLayout = WideLayout.ListDetail,
) {
    var width by mutableStateOf(390.dp)
    lateinit var navigator: StapelNavigator
    val config = ShellConfig(
        contributions = listOf(contribution),
        template = template,
        slots = SlotPlan(emptyMap()),
        policy = NavPolicy(signIn = null),
        auth = NavAuthSource { MutableStateFlow(NavAuthState.Member) },
        label = { it },
        wideLayout = wideLayout,
    )

    fun start() {
        test.setContent {
            val layout = stapelLayout(StapelDefaultTokens, width, StapelInput.Touch, 44.dp)
            StapelTheme(skin = skin, mode = ThemeMode.Light, layout = layout) {
                Box(Modifier.size(width, HEIGHT)) {
                    val n = rememberStapelNavigator(config.contributions, config.policy, config.auth)
                    navigator = n
                    StapelShell(n, config, windowInsets = FAKE)
                }
            }
        }
        test.waitForIdle()
    }

    fun at(w: Dp) {
        width = w
        test.waitForIdle()
    }

    fun bounds(tag: String): DpRect = test.onNodeWithTag(tag).getUnclippedBoundsInRoot()
}

private fun assertNear(expected: Dp, actual: Dp, what: String) =
    assertTrue((expected - actual).value.let { it > -0.5f && it < 0.5f }, "$what: expected $expected, was $actual")

@OptIn(ExperimentalTestApi::class)
class ShellInsetsAndPanesUiTest {
    @Test
    fun phoneBarAndTopBarKeepTheInsetsClearAndConsumeThemForTheScreen() = runComposeUiTest {
        val h = InsetsHarness(this)
        h.start()
        val top = h.bounds(ShellTags.TopBar)
        assertNear(24.dp, top.top, "top bar below the status bar")
        assertNear(10.dp, top.left, "top bar clear of the left inset")
        assertNear(390.dp - 12.dp, top.right, "top bar clear of the right inset")
        val bar = h.bounds(ShellTags.BottomBar)
        assertNear(HEIGHT - 16.dp, bar.bottom, "bottom bar above the navigation bar")
        assertNear(10.dp, bar.left, "bottom bar clear of the left inset")
        val content = h.bounds(ShellTags.Content)
        val inner = h.bounds("inner")
        assertEquals(content, inner, "the screen's own inset padding adds nothing: the chrome consumed every side")
    }

    @Test
    fun railAndDrawerTakeTheStartSideAndTheTopBarTheRest() = runComposeUiTest {
        val h = InsetsHarness(this)
        h.start()
        for ((w, tag) in listOf(900.dp to ShellTags.Rail, 1400.dp to ShellTags.Drawer)) {
            h.at(w)
            val side = h.bounds(tag)
            // The drawer's surface runs to the window edge; its items keep clear. The rail is padded whole.
            val firstItem = if (tag == ShellTags.Drawer) h.bounds("stapel.shell.drawer.i.home") else side
            assertTrue(firstItem.top >= 24.dp - 0.5.dp, "$tag content below the status bar: ${firstItem.top}")
            assertTrue(firstItem.left >= 10.dp - 0.5.dp, "$tag content clear of the start inset: ${firstItem.left}")
            // Two panes: the list pane has a bar of its own, as wide as the pane; no bar spans the window.
            assertEquals(0, onAllNodesWithTag(ShellTags.TopBar).fetchSemanticsNodes().size, "$tag: no spanning bar in two panes")
            val top = h.bounds(ShellTags.ListTopBar)
            assertNear(24.dp, top.top, "the list pane's bar beside the $tag below the status bar")
            assertNear(side.right, top.left, "no second start inset beside the $tag")
            assertNear(side.right + 350.dp, top.right, "the list pane's bar is as wide as the pane")
            val content = h.bounds(ShellTags.Content)
            val inner = h.bounds("inner")
            // The tab root sits in the fixed-width list pane under its bar, the empty detail pane beside it.
            assertEquals(DpRect(content.left, top.bottom, content.left + 350.dp, inner.bottom), inner, "$tag: top and sides consumed")
            onNodeWithTag(ShellTags.DetailPlaceholder).assertIsDisplayed()
            assertNear(content.bottom - 16.dp, inner.bottom, "$tag: no bar below, so the screen keeps the bottom inset")
        }
    }

    @Test
    fun withoutABottomBarTheBottomInsetStaysWithTheScreen() = runComposeUiTest {
        val h = InsetsHarness(this, ShellTemplate.Stack)
        h.start()
        assertEquals(0, onAllNodesWithTag(ShellTags.BottomBar).fetchSemanticsNodes().size)
        val content = h.bounds(ShellTags.Content)
        val inner = h.bounds("inner")
        assertEquals(content.top, inner.top, "the top bar consumed the top")
        assertEquals(content.left, inner.left, "the top bar consumed the sides")
        assertNear(content.bottom - 16.dp, inner.bottom, "the screen keeps the bottom inset")
    }

    @Test
    fun listAndDetailSitSideBySideFromTabletWidthAndOneAtATimeOnAPhone() = runComposeUiTest {
        val h = InsetsHarness(this)
        h.start()
        runOnIdle { h.navigator.navigate(InboxListRoute) }
        waitForIdle()
        assertEquals(0, onAllNodesWithTag(ShellTags.DetailPlaceholder).fetchSemanticsNodes().size, "phone: no placeholder")
        h.at(900.dp)
        onNodeWithTag("inbox-list").assertIsDisplayed()
        onNodeWithTag(ShellTags.DetailPlaceholder).assertIsDisplayed()
        runOnIdle { h.navigator.navigate(InboxItemRoute("5")) }
        waitForIdle()
        onNodeWithTag("inbox-list").assertIsDisplayed()
        onNodeWithTag("inbox-item").assertIsDisplayed()
        assertTrue(h.bounds("inbox-list").right <= h.bounds("inbox-item").left, "list beside detail")
        h.at(390.dp)
        onNodeWithTag("inbox-item").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("inbox-list").fetchSemanticsNodes().size, "phone: the detail alone")
        runOnIdle { h.navigator.back() }
        waitForIdle()
        onNodeWithTag("inbox-list").assertIsDisplayed()
    }
    private fun ComposeUiTest.backArrows() = onAllNodesWithContentDescription("shell.nav.back").fetchSemanticsNodes().size

    @Test
    fun inTwoPanesTheNavigationStaysAndTheFirstDetailScreenHasNoBackArrow() = runComposeUiTest {
        val h = InsetsHarness(this)
        h.start()
        h.at(900.dp)
        runOnIdle { h.navigator.navigate(DrillRoute(1)) }
        waitForIdle()
        onNodeWithTag("drill-1").assertIsDisplayed()
        onNodeWithTag("inner").assertIsDisplayed() // the tab beside it
        onNodeWithTag(ShellTags.Rail).assertIsDisplayed() // the list side keeps the primary navigation
        assertEquals(0, backArrows(), "the first detail screen: the list is right there")
        runOnIdle { h.navigator.navigate(DrillRoute(2)) }
        waitForIdle()
        onNodeWithTag("drill-2").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("drill-1").fetchSemanticsNodes().size, "the next screen replaces the detail, it does not stack")
        assertEquals(0, backArrows(), "no back arrow in the detail pane")
        runOnIdle { h.navigator.back() }
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("drill-2").fetchSemanticsNodes().size, "back clears the detail")
        runOnIdle { h.navigator.navigate(DrillRoute(1)) }
        waitForIdle()
        // Crossing to a phone: the drilled screen is pushed over the list and shows back.
        h.at(390.dp)
        onNodeWithTag("drill-1").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("inner").fetchSemanticsNodes().size, "the list is under it")
        assertEquals(1, backArrows(), "on a phone every drilled screen shows back")
        h.at(900.dp)
        assertEquals(0, backArrows())
        onNodeWithTag(ShellTags.Rail).assertIsDisplayed()
    }

    @Test
    fun onAPhoneADrilledScreenHidesTheBottomBarUntilBack() = runComposeUiTest {
        val h = InsetsHarness(this)
        h.start()
        h.at(390.dp)
        onNodeWithTag(ShellTags.BottomBar).assertIsDisplayed()
        runOnIdle { h.navigator.navigate(DrillRoute(1)) }
        waitForIdle()
        onNodeWithTag("drill-1").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag(ShellTags.BottomBar).fetchSemanticsNodes().size, "a drilled screen has the whole window")
        runOnIdle { h.navigator.back() }
        waitForIdle()
        onNodeWithTag(ShellTags.BottomBar).assertIsDisplayed()
    }

    @Test
    fun inTwoPanesEachPaneHasItsOwnBarNamingItsOwnScreen() = runComposeUiTest {
        val h = InsetsHarness(this)
        h.start()
        h.at(900.dp)
        runOnIdle { h.navigator.navigate(DrillRoute(1)) }
        waitForIdle()
        val list = h.bounds(ShellTags.ListTopBar)
        val detail = h.bounds(ShellTags.DetailTopBar)
        assertTrue(list.right <= detail.left + 0.5.dp, "the list pane's bar ($list) ends where the detail pane's ($detail) begins")
        assertNear(h.bounds(ShellTags.Content).right - 12.dp, detail.right, "the detail pane's bar keeps the end inset")
        assertNear(24.dp, detail.top, "both below the status bar")
        // Each bar names its own pane's screen.
        val titles = onAllNodesWithTag(ShellTags.Title).fetchSemanticsNodes().map { node ->
            val text = node.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text }
            text to node.boundsInRoot.left
        }.sortedBy { it.second }.map { it.first }
        assertEquals(listOf("i.home", "i.drill"), titles, "list pane: the tab; detail pane: the drilled screen")
        // Neither pane's bar offers back: the detail holds one screen, replaced by the next.
        runOnIdle { h.navigator.navigate(DrillRoute(2)) }
        waitForIdle()
        assertEquals(0, onAllNodesWithContentDescription("shell.nav.back").fetchSemanticsNodes().size)
        h.at(390.dp)
        onNodeWithTag(ShellTags.TopBar).assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag(ShellTags.ListTopBar).fetchSemanticsNodes().size, "a phone has one bar")
    }

    @Test
    fun aFloatingBarStaysAtEveryWidthCentredOnTheListPane() = runComposeUiTest {
        val h = InsetsHarness(this, skin = FloatingTestSkin)
        h.start()
        onNodeWithTag(ShellTags.BottomBar).assertIsDisplayed()
        // The desktop layout class in a test window 1024 dp wide: the list pane is sized by the window.
        val pane = 350.dp
        for (w in listOf(900.dp, 1400.dp)) {
            h.at(w)
            for (side in listOf(ShellTags.Rail, ShellTags.Drawer)) assertEquals(0, onAllNodesWithTag(side).fetchSemanticsNodes().size, "$w: no $side")
            val bar = h.bounds(ShellTags.BottomBar)
            assertTrue(bar.left >= 10.dp - 0.5.dp && bar.right <= pane + 0.5.dp, "$w: inside the list pane ($bar)")
            assertNear((10.dp + pane) / 2, (bar.left + bar.right) / 2, "$w: centred on the pane clear of the start inset")
            assertNear(HEIGHT - 16.dp, bar.bottom, "$w: above the navigation bar")
            onNodeWithTag(ShellTags.DetailPlaceholder).assertIsDisplayed()
            // The pane under the bar has the bottom inset consumed: its own safe-area padding adds nothing.
            assertNear(HEIGHT, h.bounds("inner").bottom, "$w: the list runs under the bar")
        }
        // A tab from the bar, then a screen beside it: the bar stays; a phone gives the screen the window.
        onNodeWithTag(ShellTags.navItem("i.other")).performClick()
        waitForIdle()
        onNodeWithTag(ShellTags.navItem("i.other")).assertIsSelected()
        runOnIdle { h.navigator.navigate(DrillRoute(1)) }
        waitForIdle()
        onNodeWithTag("drill-1").assertIsDisplayed()
        onNodeWithTag(ShellTags.BottomBar).assertIsDisplayed()
        h.at(390.dp)
        assertEquals(0, onAllNodesWithTag(ShellTags.BottomBar).fetchSemanticsNodes().size)
    }

    @Test
    fun theSidePanelUnderAFloatingSkinIsOptIn() = runComposeUiTest {
        val h = InsetsHarness(this, skin = FloatingTestSkin, wideLayout = WideLayout.SidePanel)
        h.start()
        onNodeWithTag(ShellTags.BottomBar).assertIsDisplayed()
        h.at(900.dp)
        onNodeWithTag(ShellTags.Rail).assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag(ShellTags.BottomBar).fetchSemanticsNodes().size)
        h.at(1400.dp)
        onNodeWithTag(ShellTags.Drawer).assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag(ShellTags.BottomBar).fetchSemanticsNodes().size)
    }

    @Test
    fun fullScreenIsOneFullWidthPaneWithTheFloatingBarAndAPhonesBack() = runComposeUiTest { assertFullScreen(FloatingTestSkin) }

    @Test
    fun fullScreenUnderADockedSkinHasItsBarAndNoPanel() = runComposeUiTest { assertFullScreen(FoundationSkin) }

    private fun ComposeUiTest.assertFullScreen(skin: StapelSkin) {
        val h = InsetsHarness(this, skin = skin, wideLayout = WideLayout.FullScreen)
        h.start()
        for (w in listOf(900.dp, 1400.dp)) {
            h.at(w)
            for (tag in listOf(ShellTags.Rail, ShellTags.Drawer, ShellTags.DetailPlaceholder, ShellTags.ListTopBar, ShellTags.DetailTopBar)) {
                assertEquals(0, onAllNodesWithTag(tag).fetchSemanticsNodes().size, "$w: no $tag")
            }
            onNodeWithTag(ShellTags.BottomBar).assertIsDisplayed()
            val content = h.bounds(ShellTags.Content)
            val window = minOf(w, TEST_WINDOW)
            assertNear(window, content.right - content.left, "the content area is the window's width")
            val inner = h.bounds("inner")
            assertTrue(inner.left <= 10.5.dp && inner.right >= window - 12.5.dp, "$w: the screen spans the window ($inner)")
        }
        runOnIdle { h.navigator.navigate(DrillRoute(1)) }
        waitForIdle()
        runOnIdle { h.navigator.navigate(DrillRoute(2)) }
        waitForIdle()
        onNodeWithTag("drill-2").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("inner").fetchSemanticsNodes().size, "the drilled screen has the window")
        assertEquals(0, onAllNodesWithTag(ShellTags.BottomBar).fetchSemanticsNodes().size)
        assertEquals(1, backArrows())
        onNodeWithContentDescription("shell.nav.back").performClick()
        waitForIdle()
        onNodeWithTag("drill-1").assertIsDisplayed() // the screen that opened it, not the tab's root
        onNodeWithContentDescription("shell.nav.back").performClick()
        waitForIdle()
        onNodeWithTag("inner").assertIsDisplayed()
        onNodeWithTag(ShellTags.BottomBar).assertIsDisplayed()
    }

    @Test
    fun onlyTheListPaneKeepsTheFloatingBarsRoomClear() = runComposeUiTest {
        var list = (-1).dp
        var detail = (-1).dp
        val rooms = navContribution("test:rooms-ui", "0") {
            destination<InsetHomeRoute>(id = "r.home", path = "home", labelKey = "r.home", icon = NavIcons.Home, codec = PathCodec.constant(InsetHomeRoute), order = 1) {
                list = LocalStapelBottomChromeInset.current
            }
            destination<InsetOtherRoute>(
                id = "r.other", path = "/other", labelKey = "r.other", icon = NavIcons.Bell, codec = PathCodec.constant(InsetOtherRoute), menuVisibleDefault = false,
            ) {
                detail = LocalStapelBottomChromeInset.current
                Box(Modifier.fillMaxSize().windowInsetsPadding(FAKE)) { Box(Modifier.fillMaxSize().testTag("detail-inner")) }
            }
        }
        val config = ShellConfig(
            contributions = listOf(rooms), slots = SlotPlan(emptyMap()), policy = NavPolicy(signIn = null),
            auth = NavAuthSource { MutableStateFlow(NavAuthState.Member) }, label = { it },
        )
        lateinit var navigator: StapelNavigator
        setContent {
            StapelTheme(skin = FloatingTestSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 900.dp, StapelInput.Touch, 44.dp)) {
                Box(Modifier.size(900.dp, HEIGHT)) {
                    navigator = rememberStapelNavigator(config.contributions, config.policy, config.auth)
                    StapelShell(navigator, config, windowInsets = FAKE)
                }
            }
        }
        waitForIdle()
        runOnIdle { navigator.navigate(InsetOtherRoute) }
        waitForIdle()
        val bar = onNodeWithTag(ShellTags.BottomBar).getUnclippedBoundsInRoot()
        assertNear(HEIGHT - bar.top, list, "the list pane is told the room")
        assertEquals(0.dp, detail, "nothing lies over the detail pane")
        assertNear(HEIGHT - 16.dp, onNodeWithTag("detail-inner").getUnclippedBoundsInRoot().bottom, "the detail pane keeps the bottom inset to itself")
    }

    @Test
    fun aFloatingSkinLaysTheTopBarOverTheContentAndPublishesTheRoomItCovers() = runComposeUiTest {
        var covered = (-1).dp
        var coveredBottom = (-1).dp
        val floating = navContribution("test:floating-ui", "0") {
            destination<InsetHomeRoute>(id = "f.home", path = "home", labelKey = "f.home", icon = NavIcons.Home, codec = PathCodec.constant(InsetHomeRoute), order = 1) {
                covered = LocalStapelTopChromeInset.current
                coveredBottom = LocalStapelBottomChromeInset.current
                Box(Modifier.fillMaxSize().testTag("under"))
            }
            destination<InsetOtherRoute>(id = "f.other", path = "other", labelKey = "f.other", icon = NavIcons.Bell, codec = PathCodec.constant(InsetOtherRoute), order = 2) {
                Box(Modifier.fillMaxSize())
            }
        }
        var created = 0
        val config = ShellConfig(
            contributions = listOf(floating), slots = SlotPlan(emptyMap()), policy = NavPolicy(signIn = null),
            auth = NavAuthSource { MutableStateFlow(NavAuthState.Member) }, label = { it },
            action = ShellAction("f.create", StapelIconIds.Plus, { created++ }),
        )
        setContent {
            StapelTheme(skin = FloatingTestSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp)) {
                Box(Modifier.size(390.dp, HEIGHT)) { StapelShell(config, windowInsets = FAKE) }
            }
        }
        waitForIdle()
        val content = onNodeWithTag(ShellTags.Content).getUnclippedBoundsInRoot()
        val bar = onNodeWithTag(ShellTags.TopBar).getUnclippedBoundsInRoot()
        val under = onNodeWithTag("under").getUnclippedBoundsInRoot()
        assertEquals(content.top, under.top, "the content starts under the bar, not below it")
        // The title's pill is the chrome's title surface: a skin may draw its title its own way and keep its
        // floating surfaces (a composer, a round button) as they are.
        assertEquals(1, onAllNodesWithTag("chrome.title_surface").fetchSemanticsNodes().size, "the title in the title surface")
        assertEquals(0, onAllNodesWithTag("chrome.surface").fetchSemanticsNodes().size, "no other floating surface on this screen")
        assertNear(content.top + 24.dp, bar.top, "the bar lies over the content, its own padding keeping the status bar clear")
        assertNear(bar.bottom - content.top, covered, "the room the bar covers is published to the screen")
        // The floating navigation keeps the navigation bar (a phone's gesture handle) clear, like the docked one.
        val island = onNodeWithTag(ShellTags.BottomBar).getUnclippedBoundsInRoot()
        assertNear(HEIGHT - 16.dp, island.bottom, "the floating bar above the navigation bar")
        assertNear(16.dp + (island.bottom - island.top), coveredBottom, "the room it covers includes the inset it keeps")
        // The action sits beside the navigation and is a button.
        onNodeWithTag(ShellTags.Action).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        waitForIdle()
        assertEquals(1, created)
        onNodeWithTag(ShellTags.navItem("f.other")).performClick()
        waitForIdle()
        onNodeWithTag(ShellTags.navItem("f.other")).assertIsSelected()
    }
}

/** Foundation slots with floating chrome (what a glass skin answers), without a glass dependency. */
private object FloatingTestChrome : SkinChrome {
    override val floatingNavigation: Boolean get() = true
    override val floatingTopBar: Boolean get() = true

    @androidx.compose.runtime.Composable
    override fun Host(content: @androidx.compose.runtime.Composable (contentArea: Modifier) -> Unit) {
        content(Modifier)
    }

    @androidx.compose.runtime.Composable
    override fun Surface(shape: androidx.compose.ui.graphics.Shape, modifier: Modifier, content: @androidx.compose.runtime.Composable () -> Unit) {
        Box(modifier.testTag("chrome.surface")) { content() }
    }

    @androidx.compose.runtime.Composable
    override fun TitleSurface(shape: androidx.compose.ui.graphics.Shape, modifier: Modifier, content: @androidx.compose.runtime.Composable () -> Unit) {
        Box(modifier.testTag("chrome.title_surface")) { content() }
    }
}

private object FloatingTestSkin : StapelSkin by FoundationSkin {
    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> extension(key: SkinExtensionKey<T>): T = if (key == SkinChromeKey) FloatingTestChrome as T else key.default
}
