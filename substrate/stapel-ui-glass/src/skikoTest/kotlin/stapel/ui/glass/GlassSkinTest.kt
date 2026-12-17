@file:Suppress("DEPRECATION") // unmarked Untracked/FlowStep and event-less text fields stay until this code declares marks (UI canon adoption)

package stapel.ui.glass

import androidx.compose.foundation.background
import stapel.runtime.Untracked
import stapel.runtime.Tracking
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performSemanticsAction
import stapel.ui.skin.IconButtonSpec
import stapel.ui.skin.TopBarSpec
import androidx.compose.ui.unit.dp
import stapel.showcase.contract.assertSkinContract
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelIconIds
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.skin.NavigationItemSpec
import stapel.ui.skin.NavigationSpec
import stapel.ui.skin.SkinChromeKey
import stapel.ui.stapelLayout
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import stapel.ui.LocalStapelChromeTitle
import stapel.ui.STAPEL_PAGE_ACTIONS_TAG
import stapel.ui.STAPEL_PAGE_TOP_BAR_TAG
import stapel.ui.StapelChip
import stapel.ui.StapelChromeTitle
import stapel.ui.StapelIconButton
import stapel.ui.StapelListItem
import stapel.ui.StapelOverlay
import stapel.ui.StapelPage
import stapel.ui.StapelSurface
import stapel.ui.StapelText
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import stapel.ui.testing.setStapelContent

@OptIn(ExperimentalTestApi::class)
class GlassSkinTest {
    private val items = listOf("home" to "Home", "chat" to "Chats", "me" to "Profile").map { (id, label) -> NavigationItemSpec(id, label, StapelIconIds.Info, testTag = "tab.$id") }

    private fun ComposeUiTest.island(
        selected: () -> String,
        onSelect: (String) -> Unit,
        stripes: Boolean = false,
        action: IconButtonSpec? = null,
        reduceMotion: Boolean = true,
    ) = setStapelContent {
        StapelTheme(skin = GlassSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = reduceMotion) {
            Box(Modifier.size(390.dp, 300.dp).background(Color.White)) {
                GlassSkin.extension(SkinChromeKey).Host { contentArea ->
                    Column(Modifier.fillMaxSize().then(contentArea)) {
                        if (stripes) repeat(30) { Box(Modifier.fillMaxWidth().height(10.dp).background(if (it % 2 == 0) Color.Red else Color.Blue)) }
                    }
                    Box(Modifier.align(Alignment.BottomCenter)) { GlassSkin.NavigationBar(NavigationSpec(items, selected(), onSelect, "bar", action, event = TestEvent), Modifier) }
                }
            }
        }
    }

    @Test
    fun theGlassSkinKeepsTheSkinContract() = runComposeUiTest { assertSkinContract(GlassSkin) }

    // The ring is a 2 dp border on the item's edge: the pixel at the top edge's middle is the ring's colour or not.
    private fun ComposeUiTest.ringShown(tag: String, ring: Color): Boolean {
        val px = onNodeWithTag(tag).captureToImage().toPixelMap()
        val c = px[px.width / 2, 1]
        return abs(c.red - ring.red) + abs(c.green - ring.green) + abs(c.blue - ring.blue) < 0.03f
    }

    @Test
    fun aNavigationItemShowsTheFocusRingForTheKeyboardOnly() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it })
        val ring = Color(StapelDefaultTokens.light.focusRing.value.toInt())
        assertTrue(!ringShown("tab.home", ring), "no ring before any input")
        onRoot().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNode(hasTestTag("tab.home")).assertIsFocused()
        assertTrue(ringShown("tab.home", ring), "Tab to the item shows the ring")
        onNode(hasTestTag("tab.home")).performClick()
        waitForIdle()
        onNode(hasTestTag("tab.home")).assertIsFocused()
        assertTrue(!ringShown("tab.home", ring), "a click after Tab hides the ring")
        onNode(hasTestTag("tab.home")).performTouchInput { click() }
        waitForIdle()
        assertTrue(!ringShown("tab.home", ring), "a touch leaves no ring")
        onNode(hasTestTag("tab.chat")).performClick()
        waitForIdle()
        assertTrue(!ringShown("tab.chat", ring), "a click on another item leaves no ring on it")
    }

    @Test
    fun theChromeFloats() {
        assertTrue(GlassSkin.extension(SkinChromeKey).floatingNavigation)
    }

    @Test
    fun theIslandIsAsWideAsItsDestinationsAndATapSelects() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it })
        val bar = onNodeWithTag("bar").getUnclippedBoundsInRoot()
        assertTrue(bar.right - bar.left < 240.dp, "three 60 dp destinations and the end padding, not the window's width (${bar.right - bar.left})")
        onNode(hasText("Chats")).performClick()
        waitForIdle()
        assertEquals("chat", selected)
        onNode(hasText("Chats")).assertIsSelected()
    }

    @Test
    fun aLongPressDragSelectsOnRelease() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it })
        onNodeWithTag("bar").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(38f, centerY))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(androidx.compose.ui.geometry.Offset(60f, 0f))
            moveBy(androidx.compose.ui.geometry.Offset(60f, 0f))
        }
        waitForIdle()
        assertEquals("home", selected, "nothing is selected while the finger is down")
        onNodeWithTag("bar").performTouchInput { up() }
        waitForIdle()
        assertEquals("me", selected, "released over the third destination")
    }

    @Test
    fun theIslandIsGlassOverTheContentBehindIt() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it }, stripes = true)
        val px = onNodeWithTag("bar").captureToImage().toPixelMap()
        // Over red and blue stripes, a frosted light surface: neither stripe colour survives, and it is not the opaque fill either.
        val c = px[px.width - 6, px.height / 2] // the end padding: no glyph, no selection pill
        assertTrue(c.red > 0.5f && c.blue > 0.5f && c.green > 0.3f, "tinted blur of the stripes ($c)")
        assertTrue(abs(c.red - c.green) > 0.02f || abs(c.blue - c.green) > 0.02f, "the backdrop still shows through ($c)")
    }

    @Test
    fun everyDestinationIsItsOwnTabNodeAndItsClickActionSelectsIt() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it }, reduceMotion = false)
        val bar = onNodeWithTag("bar").getUnclippedBoundsInRoot()
        var lastRight = bar.left
        for ((id, label) in listOf("home" to "Home", "chat" to "Chats", "me" to "Profile")) {
            val tab = onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            tab.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
            onNodeWithTag("tab.$id").assertExists()
            // Its own hit target: one destination wide, in reading order inside the island.
            val bounds = tab.getUnclippedBoundsInRoot()
            assertEquals(GlassDefaults.ItemWidth.value, (bounds.right - bounds.left).value, 0.5f, "$label is one destination wide")
            assertTrue(bounds.left >= lastRight, "$label follows the previous destination")
            lastRight = bounds.right
            // Through the accessibility action, as a screen reader or a UI automation driver does it.
            tab.performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            assertEquals(id, selected, "the click action of $label selects it")
            tab.assertIsSelected()
        }
        // A touch inside each tab's own bounds selects it too (the magnifier flourish runs: motion is on).
        onNodeWithTag("tab.home").performClick()
        waitForIdle()
        assertEquals("home", selected)
    }

    @Test
    fun theActionIslandSitsBesideTheTabsAndIsAButton() = runComposeUiTest {
        var selected by mutableStateOf("home")
        var created = 0
        island({ selected }, { selected = it }, action = IconButtonSpec(StapelIconIds.Plus, "Create", { created++ }, testTag = "create", event = TestEvent))
        val tabs = onNodeWithTag("tab.me").getUnclippedBoundsInRoot()
        val create = onNodeWithTag("create").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).assert(hasContentDescription("Create"))
        val bounds = create.getUnclippedBoundsInRoot()
        assertTrue(bounds.left > tabs.right, "the action is after the last destination")
        assertEquals(GlassDefaults.BarHeight.value, (bounds.bottom - bounds.top).value, 0.5f, "as tall as the island")
        create.performClick()
        waitForIdle()
        assertEquals(1, created)
        assertEquals("home", selected, "the action never selects a destination")
        create.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
    }

    @Test
    fun overAGlassHostTheTopBarFloatsAndBareItIsDocked() = runComposeUiTest {
        var floating by mutableStateOf(true)
        setStapelContent {
            StapelTheme(skin = GlassSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = true) {
                Box(Modifier.size(390.dp, 300.dp).background(Color.Red)) {
                    val bar: @Composable () -> Unit = {
                        GlassSkin.TopBar(TopBarSpec("Inbox", navigation = IconButtonSpec(StapelIconIds.ArrowBack, "Back", {}, event = TestEvent), subtitle = "online", testTag = "topbar"), Modifier)
                    }
                    if (floating) {
                        GlassSkin.extension(SkinChromeKey).Host { contentArea ->
                            Box(Modifier.fillMaxSize().then(contentArea).background(Color.Red))
                            bar()
                        }
                    } else {
                        bar()
                    }
                }
            }
        }
        onNode(hasText("Inbox") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading), useUnmergedTree = true).assertExists()
        // Floating: between the round back button and the title pill the red content shows through.
        val px = onNodeWithTag("topbar").captureToImage().toPixelMap()
        val gap = (8 + 44 + 3) // the side padding, the button, half the gap
        val c = px[gap, px.height / 2]
        assertTrue(c.red > 0.9f && c.green < 0.1f, "the content shows between the floating parts ($c)")
        floating = false
        waitForIdle()
        val docked = onNodeWithTag("topbar").captureToImage().toPixelMap()
        val d = docked[gap, docked.height / 2]
        assertTrue(!(d.red > 0.9f && d.green < 0.1f), "bare, the bar is the opaque docked row ($d)")
    }

    /**
     * Every place content can hold a glass control, inside a captured content area: a page's actions under
     * an outer chrome (the row above the content), an icon button in the content, in a card, in a list row,
     * in an overlay drawn in place, and a chrome surface. Each is drawn in a graphics layer of its own (the
     * button's alpha), so each is drawn after the capture: sampling the capture would put the capture inside
     * itself (a native stack overflow in Skia, a SIGSEGV on Android). Each draws the opaque form instead.
     */
    @Test
    fun glassInsideTheCapturedContentIsOpaqueAndNeverSamplesItself() = runComposeUiTest {
        var raised = Color.Unspecified
        setStapelContent {
            StapelTheme(skin = GlassSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = true) {
                raised = StapelTheme.colors.surfaceRaised
                Box(Modifier.size(390.dp, 700.dp).background(Color.Red)) {
                    GlassSkin.extension(SkinChromeKey).Host { contentArea ->
                        Box(Modifier.fillMaxSize().then(contentArea)) {
                            CompositionLocalProvider(LocalStapelChromeTitle provides remember { StapelChromeTitle() }) {
                                StapelPage(title = "Inbox", actions = listOf(button("page.action")), scrollable = false) { contentControls() }
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag(STAPEL_PAGE_ACTIONS_TAG).assertExists()
        for (tag in listOf("page.action", "content.button", "card.button", "row.button", "overlay.button")) {
            val px = onNodeWithTag(tag).captureToImage().toPixelMap()
            val rim = px[6, px.height / 2] // inside the disc, clear of the glyph
            assertTrue(near(rim, raised), "$tag is the opaque disc ($rim, want $raised)")
        }
        val surface = onNodeWithTag("chrome.surface").captureToImage().toPixelMap()
        assertTrue(near(surface[surface.width / 2, surface.height / 2], raised), "the chrome surface in the content is opaque")
    }

    /** A page under the glass skin with no outer host floats its own bar over its own capture; content inside stays opaque. */
    @Test
    fun aPageWithActionsUnderTheGlassSkinRenders() = runComposeUiTest {
        var raised = Color.Unspecified
        setStapelContent {
            StapelTheme(skin = GlassSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = true) {
                raised = StapelTheme.colors.surfaceRaised
                Box(Modifier.size(390.dp, 700.dp)) {
                    StapelPage(title = "Inbox", actions = listOf(button("page.action")), navigation = button("page.back")) { contentControls() }
                }
            }
        }
        waitForIdle()
        onNodeWithTag(STAPEL_PAGE_TOP_BAR_TAG).assertExists()
        onNodeWithTag("page.action").captureToImage()
        for (tag in listOf("content.button", "card.button", "row.button", "overlay.button")) {
            val px = onNodeWithTag(tag).captureToImage().toPixelMap()
            assertTrue(near(px[6, px.height / 2], raised), "$tag inside the page's capture is the opaque disc")
        }
    }

    /**
     * Inside a host's captured content: a glass card holding a glass button, and a page with its own
     * floating bar and an action. The card and the button sample the capture they are in: opaque. The
     * page's bar lies outside the page's own capture and inside only the host's, which also holds the
     * page's capture: it samples the page (stapel-glass `GlassTest` proves that rule in pixels).
     */
    @Test
    fun aGlassCardWithAButtonAndAFloatingPageInsideAHostRender() = runComposeUiTest {
        var raised = Color.Unspecified
        setStapelContent {
            StapelTheme(skin = GlassSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = true) {
                raised = StapelTheme.colors.surfaceRaised
                Box(Modifier.size(390.dp, 700.dp).background(Color.Red)) {
                    val chrome = GlassSkin.extension(SkinChromeKey)
                    chrome.Host { contentArea ->
                        Column(Modifier.fillMaxSize().then(contentArea)) {
                            chrome.Surface(androidx.compose.foundation.shape.RoundedCornerShape(24.dp), Modifier.size(200.dp, 80.dp).testTag("card")) {
                                StapelIconButton(StapelIconIds.Info, "card", {}, testTag = "card.button", event = TestEvent)
                            }
                            StapelPage(title = "Nested", actions = listOf(button("page.action"))) { StapelText("content") }
                        }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag(STAPEL_PAGE_TOP_BAR_TAG).assertExists()
        onNodeWithTag("page.action").captureToImage()
        val card = onNodeWithTag("card").captureToImage().toPixelMap()
        assertTrue(near(card[card.width - 12, card.height / 2], raised), "the card inside the capture is opaque (${card[card.width - 12, card.height / 2]})")
        val px = onNodeWithTag("card.button").captureToImage().toPixelMap()
        assertTrue(near(px[6, px.height / 2], raised), "the button on the card is opaque")
    }

    private fun button(tag: String) = IconButtonSpec(StapelIconIds.Info, tag, {}, testTag = tag, event = TestEvent)

    @Composable
    private fun contentControls() {
        StapelIconButton(StapelIconIds.Info, "content", {}, testTag = "content.button", event = TestEvent)
        StapelSurface { StapelIconButton(StapelIconIds.Info, "card", {}, testTag = "card.button", event = TestEvent) }
        StapelListItem("Row", trailing = { StapelIconButton(StapelIconIds.Info, "row", {}, testTag = "row.button", event = TestEvent) })
        StapelChip("Chip")
        GlassSkin.extension(SkinChromeKey).Surface(CircleShape, Modifier.size(40.dp).testTag("chrome.surface")) {}
        StapelOverlay(onBack = null) {
            Box(Modifier.size(60.dp)) { StapelIconButton(StapelIconIds.Info, "overlay", {}, testTag = "overlay.button", event = TestEvent) }
        }
    }

    private fun near(a: Color, b: Color) = abs(a.red - b.red) < 0.02f && abs(a.green - b.green) < 0.02f && abs(a.blue - b.blue) < 0.02f
}

private val TestEvent: Tracking = Untracked("test")
