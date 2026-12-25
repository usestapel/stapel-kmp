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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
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

@OptIn(ExperimentalTestApi::class)
class GlassSkinTest {
    private val items = listOf("home" to "Home", "chat" to "Chats", "me" to "Profile").map { (id, label) -> NavigationItemSpec(id, label, StapelIconIds.Info, testTag = "tab.$id") }

    private fun ComposeUiTest.island(
        selected: () -> String,
        onSelect: (String) -> Unit,
        stripes: Boolean = false,
        action: IconButtonSpec? = null,
        reduceMotion: Boolean = true,
        width: Dp = 390.dp,
        items: List<NavigationItemSpec> = this@GlassSkinTest.items,
        direction: LayoutDirection = LayoutDirection.Ltr,
        takenAway: () -> Boolean = { false },
    ) = setContent {
        StapelTheme(skin = GlassSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = reduceMotion) {
            CompositionLocalProvider(LocalLayoutDirection provides direction) { Box(Modifier.size(width, 300.dp).background(Color.White)) {
                GlassSkin.extension(SkinChromeKey).Host { contentArea ->
                    Column(Modifier.fillMaxSize().then(contentArea)) {
                        if (stripes) repeat(30) { Box(Modifier.fillMaxWidth().height(10.dp).background(if (it % 2 == 0) Color.Red else Color.Blue)) }
                    }
                    // Something around the island may claim the gesture first, as the platform does when it cancels one.
                    val outer = Modifier.pointerInput(Unit) {
                        awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { if (takenAway()) it.consume() } }
                    }
                    Box(Modifier.align(Alignment.BottomCenter).then(outer)) { GlassSkin.NavigationBar(NavigationSpec(items, selected(), onSelect, "bar", action, event = TestEvent), Modifier) }
                }
            } }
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

    private fun ComposeUiTest.bounds(tag: String): DpRect = onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun ComposeUiTest.magnifierShown() = onAllNodesWithTag(MAGNIFIER_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun DpRect.centreX(): Float = (left.value + right.value) / 2f

    /** The centre of destination [id], in the island's own pixels. */
    private fun ComposeUiTest.centreOf(id: String): Offset = with(density) {
        val bar = bounds("bar")
        val tab = bounds("tab.$id")
        Offset((tab.centreX().dp - bar.left).toPx(), ((bar.bottom - bar.top) / 2).toPx())
    }

    @Test
    fun theHighlightAndTheMagnifierAreOvalsOfTheSameProportions() = runComposeUiTest {
        island({ "chat" }, {})
        val highlight = bounds(HIGHLIGHT_TAG)
        assertTrue(highlight.right - highlight.left > (highlight.bottom - highlight.top) * 1.25f, "the highlight is wider than tall ($highlight)")
        assertEquals(bounds("tab.chat").centreX(), highlight.centreX(), 0.6f, "the highlight is on the selected destination")
        val from = centreOf("chat")
        onNodeWithTag("bar").performTouchInput { down(from); moveBy(Offset(viewConfiguration.touchSlop + 2f, 0f)) }
        waitForIdle()
        val magnifier = bounds(MAGNIFIER_TAG)
        val aspect = (magnifier.right - magnifier.left) / (magnifier.bottom - magnifier.top)
        assertTrue(aspect > 1.25f, "the magnifier is wider than tall ($magnifier)")
        assertEquals((highlight.right - highlight.left) / (highlight.bottom - highlight.top), aspect, 0.05f, "the same oval, larger")
        assertTrue(magnifier.top < bounds("bar").top && magnifier.bottom > bounds("bar").bottom, "it pokes out of the island")
    }

    @Test
    fun aDragRaisesTheMagnifierAtOnceItFollowsTheFingerAndAReleaseSelectsTheTabUnderIt() = runComposeUiTest {
        var selected by mutableStateOf("home")
        val calls = mutableListOf<String>()
        island({ selected }, { selected = it; calls += it })
        val home = centreOf("home")
        val me = centreOf("me")
        val origin = bounds("bar").left.value
        onNodeWithTag("bar").performTouchInput { down(home) }
        waitForIdle()
        assertTrue(!magnifierShown(), "a press alone raises nothing")
        // No long press: the test clock moves by a frame per event.
        for (step in 1..4) {
            val x = home.x + (me.x - home.x) * step / 4f
            onNodeWithTag("bar").performTouchInput { moveTo(Offset(x, home.y)) }
            waitForIdle()
            assertEquals(origin + with(density) { x.toDp().value }, bounds(MAGNIFIER_TAG).centreX(), 1f, "the magnifier is under the finger, step $step")
        }
        assertEquals(emptyList(), calls, "nothing is selected while the finger is down")
        onNodeWithTag("bar").performTouchInput { moveTo(Offset(me.x + 400f, home.y)) }
        waitForIdle()
        assertEquals(bounds("tab.me").centreX(), bounds(MAGNIFIER_TAG).centreX(), 1f, "past the end it parks on the last destination")
        onNodeWithTag("bar").performTouchInput { up() }
        waitForIdle()
        assertEquals(listOf("me"), calls, "one selection: the drag is not also a click")
        assertTrue(!magnifierShown(), "the magnifier is gone after the release")
    }

    @Test
    fun aCancelledDragSelectsNothingAndTheMagnifierReturns() = runComposeUiTest {
        val calls = mutableListOf<String>()
        var takenAway = false
        island({ "home" }, { calls += it }, reduceMotion = false, takenAway = { takenAway })
        val home = centreOf("home")
        val me = centreOf("me")
        onNodeWithTag("bar").performTouchInput { down(home); moveTo(me) }
        waitForIdle()
        val far = bounds(MAGNIFIER_TAG).centreX()
        assertEquals(bounds("tab.me").centreX(), far, 1f)
        mainClock.autoAdvance = false
        takenAway = true // the test input has no cancel of its own on these targets; a cancel is a consumed change too
        onNodeWithTag("bar").performTouchInput { moveBy(Offset(1f, 0f)) }
        val path = mutableListOf<Float>()
        while (path.size < 60 && magnifierShown()) {
            path += bounds(MAGNIFIER_TAG).centreX()
            mainClock.advanceTimeByFrame()
        }
        assertTrue(path.last() < far - 5f, "it fades out on its way back to the selected destination ($path)")
        mainClock.autoAdvance = true
        onNodeWithTag("bar").performTouchInput { up() }
        takenAway = false
        waitForIdle()
        assertTrue(!magnifierShown(), "gone")
        assertEquals(emptyList(), calls, "a cancelled gesture selects nothing")
        onNodeWithTag("tab.chat").performClick()
        waitForIdle()
        assertEquals(listOf("chat"), calls, "the island still answers a tap")
    }

    @Test
    fun aHeldPressMagnifiesTheTabUnderItAndSelectsItOnce() = runComposeUiTest {
        var selected by mutableStateOf("home")
        val calls = mutableListOf<String>()
        island({ selected }, { selected = it; calls += it })
        val chat = centreOf("chat")
        // Off the destination's centre: the magnifier still stands on it.
        onNodeWithTag("bar").performTouchInput { down(chat + Offset(12f, 0f)); advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100); move() }
        waitForIdle()
        assertEquals(bounds("tab.chat").centreX(), bounds(MAGNIFIER_TAG).centreX(), 1f)
        onNodeWithTag("bar").performTouchInput { up() }
        waitForIdle()
        assertEquals(listOf("chat"), calls)
        // Held and released on the selected destination: no reselect.
        onNodeWithTag("bar").performTouchInput { down(chat); advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100); move(); up() }
        waitForIdle()
        assertEquals(listOf("chat"), calls)
    }

    @Test
    fun aMouseDragsTheMagnifierToo() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it })
        val home = centreOf("home")
        val chat = centreOf("chat")
        onNodeWithTag("bar").performMouseInput { moveTo(home); press(); moveTo(chat) }
        waitForIdle()
        assertEquals(bounds("tab.chat").centreX(), bounds(MAGNIFIER_TAG).centreX(), 1f)
        assertEquals("home", selected)
        onNodeWithTag("bar").performMouseInput { release() }
        waitForIdle()
        assertEquals("chat", selected)
        onNodeWithTag("bar").performMouseInput { moveTo(chat); press(MouseButton.Secondary); moveTo(home) }
        waitForIdle()
        assertTrue(!magnifierShown(), "the secondary button drags nothing")
        onNodeWithTag("bar").performMouseInput { release(MouseButton.Secondary) }
    }

    @Test
    fun rightToLeftTheHighlightAndTheMagnifierSitOnTheirDestination() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it }, direction = LayoutDirection.Rtl)
        assertTrue(bounds("tab.home").left > bounds("tab.me").left, "the first destination is on the right")
        assertEquals(bounds("tab.home").centreX(), bounds(HIGHLIGHT_TAG).centreX(), 0.6f)
        val home = centreOf("home")
        val me = centreOf("me")
        onNodeWithTag("bar").performTouchInput { down(home); moveTo(me) }
        waitForIdle()
        assertEquals(bounds("tab.me").centreX(), bounds(MAGNIFIER_TAG).centreX(), 1f)
        onNodeWithTag("bar").performTouchInput { up() }
        waitForIdle()
        assertEquals("me", selected)
        assertEquals(bounds("tab.me").centreX(), bounds(HIGHLIGHT_TAG).centreX(), 0.6f)
    }

    @Test
    fun fiveDestinationsAndTheActionFitANarrowPane() = runComposeUiTest {
        val five = (1..5).map { NavigationItemSpec("n$it", "N$it", StapelIconIds.Info, testTag = "tab.n$it") }
        island({ "n5" }, {}, action = IconButtonSpec(StapelIconIds.Plus, "Create", {}, testTag = "create", event = TestEvent), width = 350.dp, items = five)
        val create = bounds("create")
        assertEquals(GlassDefaults.BarHeight.value, (create.right - create.left).value, 0.5f, "the action keeps its size")
        assertTrue(bounds("bar").left >= (-0.5).dp && create.right <= 350.5.dp, "inside the pane ($create)")
        val tab = bounds("tab.n5")
        assertTrue(tab.right - tab.left >= 44.dp, "a destination stays a full touch target (${tab.right - tab.left})")
        assertEquals(tab.centreX(), bounds(HIGHLIGHT_TAG).centreX(), 0.6f)
    }

    @Test
    fun aSecondFingerDuringADragTapsNothing() = runComposeUiTest {
        var selected by mutableStateOf("home")
        val calls = mutableListOf<String>()
        island({ selected }, { selected = it; calls += it })
        val home = centreOf("home")
        val chat = centreOf("chat")
        val me = centreOf("me")
        onNodeWithTag("bar").performTouchInput { down(0, home); moveTo(0, chat) }
        waitForIdle()
        onNodeWithTag("bar").performTouchInput { down(1, me); up(1) }
        waitForIdle()
        assertEquals(emptyList(), calls, "the second finger selects nothing")
        assertEquals(bounds("tab.chat").centreX(), bounds(MAGNIFIER_TAG).centreX(), 1f, "the first finger keeps the magnifier")
        onNodeWithTag("bar").performTouchInput { up(0) }
        waitForIdle()
        assertEquals(listOf("chat"), calls)
    }

    @Test
    fun aDragReleasedOnTheSelectedMenuItemReportsIt() = runComposeUiTest {
        val calls = mutableListOf<String>()
        val withMenu = items + NavigationItemSpec("more", "More", StapelIconIds.More, testTag = "tab.more", opensMenu = true)
        island({ "more" }, { calls += it }, items = withMenu)
        val home = centreOf("home")
        val more = centreOf("more")
        onNodeWithTag("bar").performTouchInput { down(more); moveTo(home); moveTo(more); up() }
        waitForIdle()
        assertEquals(listOf("more"), calls)
    }

    @Test
    fun aDragReleasedAwayFromTheIslandSelectsNothing() = runComposeUiTest {
        val calls = mutableListOf<String>()
        island({ "home" }, { calls += it })
        val home = centreOf("home")
        val me = centreOf("me")
        val height = with(density) { GlassDefaults.BarHeight.toPx() }
        // The row is the island's height: its top is 0.
        for (y in listOf(-height - 4f, 2 * height + 4f)) {
            onNodeWithTag("bar").performTouchInput { down(home); moveTo(me); moveTo(Offset(me.x, y)); up() }
            waitForIdle()
            assertEquals(emptyList(), calls, "released at y=$y")
            assertTrue(!magnifierShown())
        }
        onNodeWithTag("bar").performTouchInput { down(home); moveTo(me); moveTo(Offset(me.x, -height + 4f)); up() }
        waitForIdle()
        assertEquals(listOf("me"), calls, "within one island height it still selects")
    }

    private fun ComposeUiTest.releaseOverTheAction(direction: LayoutDirection) {
        val calls = mutableListOf<String>()
        var created = 0
        val action = IconButtonSpec(StapelIconIds.Plus, "Create", { created++ }, testTag = "create", event = TestEvent)
        island({ "home" }, { calls += it }, action = action, direction = direction)
        val home = centreOf("home")
        // Each drag starts on the row and only then leaves it.
        val centreOfLast = centreOf("me")
        val create = with(density) { Offset((bounds("create").centreX().dp - bounds("bar").left).toPx(), home.y) }
        onNodeWithTag("bar").performTouchInput { down(home); moveTo(centreOfLast); moveTo(create); up() }
        waitForIdle()
        assertEquals(emptyList(), calls, "nothing is selected over the action")
        assertEquals(0, created, "and the action is not triggered")
        // Past the end, short of the action: the end destination.
        val towardsEnd = if (direction == LayoutDirection.Rtl) -1 else 1
        val past = centreOf("me") + Offset(towardsEnd * with(density) { 36.dp.toPx() }, 0f)
        onNodeWithTag("bar").performTouchInput { down(home); moveTo(centreOfLast); moveTo(past); up() }
        waitForIdle()
        assertEquals(listOf("me"), calls)
    }

    @Test
    fun aDragReleasedOverTheActionSelectsNothing() = runComposeUiTest { releaseOverTheAction(LayoutDirection.Ltr) }

    @Test
    fun rightToLeftADragReleasedOverTheActionSelectsNothing() = runComposeUiTest { releaseOverTheAction(LayoutDirection.Rtl) }

    private fun ComposeUiTest.narrowOvals(width: Dp) {
        val five = (1..5).map { NavigationItemSpec("n$it", "N$it", StapelIconIds.Info, testTag = "tab.n$it") }
        val action = IconButtonSpec(StapelIconIds.Plus, "Create", {}, testTag = "create", event = TestEvent)
        island({ "n3" }, {}, action = action, width = width, items = five)
        fun DpRect.ratio() = (right - left) / (bottom - top)
        val highlight = bounds(HIGHLIGHT_TAG)
        assertEquals(GlassDefaults.HighlightWidth / GlassDefaults.HighlightHeight, highlight.ratio(), 0.05f, "highlight at $width: $highlight")
        val from = centreOf("n3")
        onNodeWithTag("bar").performTouchInput { down(from); moveBy(Offset(viewConfiguration.touchSlop + 2f, 0f)) }
        waitForIdle()
        val magnifier = bounds(MAGNIFIER_TAG)
        assertEquals(GlassDefaults.MagnifierWidth / GlassDefaults.MagnifierHeight, magnifier.ratio(), 0.05f, "magnifier at $width: $magnifier")
    }

    @Test
    fun theOvalsKeepTheirShapeAt320Dp() = runComposeUiTest { narrowOvals(320.dp) }

    @Test
    fun theOvalsKeepTheirShapeAt360Dp() = runComposeUiTest { narrowOvals(360.dp) }

    @Test
    fun aTapRidesTheMagnifierToTheTappedDestination() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it }, reduceMotion = false)
        waitForIdle()
        val from = bounds("tab.home").centreX()
        val to = bounds("tab.me").centreX()
        mainClock.autoAdvance = false
        onNodeWithTag("tab.me").performClick()
        val path = mutableListOf<Float>()
        for (frame in 1..600) {
            mainClock.advanceTimeByFrame()
            if (magnifierShown()) path += bounds(MAGNIFIER_TAG).centreX() else if (path.isNotEmpty()) break
        }
        assertEquals("me", selected)
        assertTrue(path.any { it > from + 5f && it < to - 5f }, "it travels between the two ($path)")
        assertEquals(to, path.last(), 2f, "it ends on the tapped destination ($path)")
        assertTrue(!magnifierShown(), "and is gone")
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
        setContent {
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
        setContent {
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
        setContent {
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
        setContent {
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
