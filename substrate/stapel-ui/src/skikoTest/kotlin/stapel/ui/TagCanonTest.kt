package stapel.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.foundation.combinedClickable
import stapel.ui.skin.armed
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventType
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.runtime.Analytics
import stapel.runtime.CanonViolations
import stapel.runtime.Prop
import stapel.runtime.EventCatalog
import stapel.runtime.Mark
import stapel.runtime.StapelEvent
import stapel.runtime.Untracked
import stapel.runtime.UntrackedReason
import stapel.tokens.ThemeMode
import stapel.ui.interaction.interaction
import stapel.ui.interaction.ITEM_BUCKETS
import stapel.ui.interaction.interactionDrag
import stapel.ui.interaction.interactionScroll
import stapel.ui.interaction.interactionTag
import stapel.ui.interaction.interactionToggle
import stapel.ui.skin.AvatarSpec
import stapel.ui.skin.BadgeSpec
import stapel.ui.skin.BannerSpec
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ChipGroupSpec
import stapel.ui.skin.ChipKind
import stapel.ui.skin.ChipSpec
import stapel.ui.skin.CodeFieldSpec
import stapel.ui.skin.DialogSpec
import stapel.ui.skin.FoundationSkin
import stapel.ui.skin.IconButtonSpec
import stapel.ui.skin.ListItemMedia
import stapel.ui.skin.ListItemSpec
import stapel.ui.skin.ListStatusKind
import stapel.ui.skin.ListStatusSpec
import stapel.ui.skin.MenuItemSpec
import stapel.ui.skin.MenuSpec
import stapel.ui.skin.NavigationItemSpec
import stapel.ui.skin.NavigationSpec
import stapel.ui.skin.PagerIndicatorSpec
import stapel.ui.skin.ProgressKind
import stapel.ui.skin.ProgressSpec
import stapel.ui.skin.PullToRefreshSpec
import stapel.ui.skin.SelectSpec
import stapel.ui.skin.SnackbarSpec
import stapel.ui.skin.StapelSkin
import stapel.ui.skin.StepperSpec
import stapel.ui.skin.SurfaceSpec
import stapel.ui.skin.TabsSpec
import stapel.ui.skin.TextFieldSpec
import stapel.ui.skin.ToggleKind
import stapel.ui.skin.ToggleSpec
import stapel.ui.skin.TopBarSpec
import stapel.ui.skin.optionalTestTag
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

private object TagEvents : EventCatalog("tag") {
    val Button: StapelEvent = event("tag.slot.button.pressed", "Button")
    val IconButton: StapelEvent = event("tag.slot.icon_button.pressed", "Icon button")
    val Field: StapelEvent = event("tag.slot.field.edited", "Text field")
    val FieldAction: StapelEvent = event("tag.slot.field.cleared", "A field's trailing action")
    val DialogAction: StapelEvent = event("tag.slot.dialog.confirmed", "A dialog's action")
    val BannerAction: StapelEvent = event("tag.slot.banner.fixed", "A banner's action")
    val Surface: StapelEvent = event("tag.slot.surface.opened", "Surface")
    val Row: StapelEvent = event("tag.slot.row.opened", "List row")
    val RowAvatar: StapelEvent = event("tag.slot.row_avatar.opened", "A row's avatar")
    val BarBack: StapelEvent = event("tag.slot.bar.back_pressed", "Top bar navigation")
    val BarAction: StapelEvent = event("tag.slot.bar.searched", "Top bar action")
    val BarAvatar: StapelEvent = event("tag.slot.bar_avatar.opened", "Top bar avatar")
    val Snackbar: StapelEvent = event("tag.slot.snackbar.undone", "Snackbar action")
    val Toggle: StapelEvent = event("tag.slot.toggle.switched", "Toggle", "checked" to Prop.boolean("The new state"))
    val Tabs: StapelEvent = event("tag.slot.tabs.picked", "Tabs", "index" to Prop.number("The picked tab"))
    val Chip: StapelEvent = event("tag.slot.chip.picked", "Chip")
    val GroupChip: StapelEvent = event("tag.slot.group_chip.picked", "A chip of a group")
    val Avatar: StapelEvent = event("tag.slot.avatar.opened", "Avatar")
    val Navigation: StapelEvent = event("tag.slot.nav.selected", "Navigation bar", "destination" to Prop.qualifiedId("The destination"))
    val NavAction: StapelEvent = event("tag.slot.nav.composed", "Navigation action")
    val Rail: StapelEvent = event("tag.slot.rail.selected", "Navigation rail", "destination" to Prop.qualifiedId("The destination"))
    val Refresh: StapelEvent = event("tag.slot.feed.refreshed", "Pull to refresh")
    val Select: StapelEvent = event("tag.slot.select.opened", "Select")
    val Pager: StapelEvent = event("tag.slot.pager.paged", "Pager indicator", "index" to Prop.number("The picked page"))
    val MenuItem: StapelEvent = event("tag.slot.menu.replied", "Menu item")
    val Stepper: StapelEvent = event("tag.slot.stepper.changed", "Stepper", "value" to Prop.number("The new value"))
    val Status: StapelEvent = event("tag.slot.list.retried", "List status action")
    val Tapped: StapelEvent = event("tag.raw.box.tapped", "A raw clickable")
    val Toggled: StapelEvent = event("tag.raw.switch.toggled", "A raw toggle", "checked" to Prop.boolean("The new state"))
    val Dragged: StapelEvent = event("tag.raw.handle.dragged", "A raw drag")
    val Scrolled: StapelEvent = event(
        "tag.raw.list.scrolled", "A scrolled container",
        "depth" to Prop.number("The bucket reached"), "reached_end" to Prop.boolean("Nothing more to scroll"),
    )
    val Edited: StapelEvent = event("tag.form.name.edited", "The name field was changed")
    val Total: Mark = mark("tag.cart.total", "The cart total")
    val Draft: Mark = mark("tag.form.draft.field", "A draft field")
}

/**
 * The tag canon: one identity per element, derived tags, the off switch. Each test fails without the
 * change it covers (tags off by default; derivation in the theme; the seam modifiers; scroll sampling; the
 * text field's edit).
 */
@OptIn(ExperimentalTestApi::class)
class TagCanonTest {
    @BeforeTest
    fun strict() {
        CanonViolations.strict = true
    }

    @AfterTest
    fun lenient() {
        CanonViolations.strict = false
        CanonViolations.clear()
    }

    private class Recorder : Analytics {
        val tracked = mutableListOf<Pair<String, Map<String, String>>>()
        override fun track(event: String, props: Map<String, String>) {
            tracked += event to props
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    private val tagged = SemanticsMatcher.keyIsDefined(SemanticsProperties.TestTag)

    private fun ComposeUiTest.render(tags: Boolean?, recorder: Analytics = Recorder(), skin: StapelSkin = FoundationSkin, content: @Composable () -> Unit) {
        setContent {
            StapelTheme(skin = skin, mode = ThemeMode.Light) {
                CompositionLocalProvider(LocalStapelAnalytics provides recorder) {
                    if (tags == null) content() else CompositionLocalProvider(LocalStapelTestTags provides tags, content = content)
                }
            }
        }
    }

    /** Every slot of the skin, each spec carrying an event and no explicit tag, plus explicit tags and raw seam modifiers. */
    @Composable
    private fun EverySlot() {
        val s = StapelTheme.skin
        val field = remember { TextFieldState("x") }
        val code = remember { TextFieldState() }
        Column(Modifier.verticalScroll(rememberScrollState())) {
            s.Button(ButtonSpec("Go", {}, event = TagEvents.Button), Modifier)
            s.Button(ButtonSpec("Explicit", {}, testTag = "explicit.button", event = TagEvents.Button.at("explicit")), Modifier)
            s.IconButton(IconButtonSpec(StapelIconIds.Settings, "Settings", {}, event = TagEvents.IconButton), Modifier)
            s.TextField(
                TextFieldSpec(
                    field, "Name", trailingAction = IconButtonSpec(StapelIconIds.Close, "Clear", {}, event = TagEvents.FieldAction),
                    event = TagEvents.Field,
                ),
                Modifier,
            )
            s.CodeField(CodeFieldSpec(code, 4, "Code", testTag = "explicit.code"), Modifier)
            s.Banner(BannerSpec(StapelTone.Warning, "Banner", action = ButtonSpec("Fix", {}, event = TagEvents.BannerAction), testTag = "explicit.banner"), Modifier)
            s.Progress(ProgressSpec(ProgressKind.Spinner, testTag = "explicit.progress"), Modifier)
            s.Surface(SurfaceSpec(onClick = {}, event = TagEvents.Surface), Modifier) { StapelText("Surface") }
            s.ListItem(
                ListItemSpec("Row", onClick = {}, media = ListItemMedia.Avatar(AvatarSpec("AL", "Ada", onClick = {}, event = TagEvents.RowAvatar)), event = TagEvents.Row),
                Modifier,
            )
            s.TopBar(
                TopBarSpec(
                    "Title", navigation = IconButtonSpec(StapelIconIds.ArrowBack, "Back", {}, event = TagEvents.BarBack),
                    actions = listOf(IconButtonSpec(StapelIconIds.Search, "Search", {}, event = TagEvents.BarAction)),
                    avatar = AvatarSpec("AL", "Ada", onClick = {}, event = TagEvents.BarAvatar),
                ),
                Modifier,
            )
            s.Divider(Modifier)
            s.Snackbar(SnackbarSpec("Deleted", actionLabel = "Undo", onAction = {}, event = TagEvents.Snackbar), Modifier)
            s.Toggle(ToggleSpec(ToggleKind.Switch, false, {}, "Switch", event = TagEvents.Toggle), Modifier)
            s.Tabs(TabsSpec(listOf("One", "Two"), 0, {}, event = TagEvents.Tabs), Modifier)
            s.Chip(ChipSpec("Chip", ChipKind.Filter, onClick = {}, event = TagEvents.Chip), Modifier)
            s.ChipGroup(
                ChipGroupSpec(
                    listOf(
                        ChipSpec("New", onClick = {}, event = TagEvents.GroupChip.at("new")),
                        ChipSpec("Sale", onClick = {}, event = TagEvents.GroupChip.at("sale")),
                    ),
                    "Filters",
                ),
                Modifier,
            )
            s.Avatar(AvatarSpec("AL", "Ada", onClick = {}, event = TagEvents.Avatar), Modifier)
            s.Badge(BadgeSpec(3, "Three", testTag = "explicit.badge"), Modifier) { StapelText("Inbox") }
            val items = listOf(NavigationItemSpec("home", "Home", StapelIconIds.Home), NavigationItemSpec("inbox", "Inbox", StapelIconIds.Bell))
            s.NavigationBar(NavigationSpec(items, "home", {}, action = IconButtonSpec(StapelIconIds.Plus, "Compose", {}, event = TagEvents.NavAction), event = TagEvents.Navigation), Modifier)
            Box(Modifier.height(240.dp)) { s.NavigationRail(NavigationSpec(items, "home", {}, event = TagEvents.Rail), Modifier) }
            Box(Modifier.height(80.dp)) { s.PullToRefresh(PullToRefreshSpec(false, {}, "Refresh", event = TagEvents.Refresh), Modifier) { StapelText("Feed") } }
            s.Select(SelectSpec("Country", null, {}, event = TagEvents.Select), Modifier)
            s.PagerIndicator(PagerIndicatorSpec(3, 0, "Page 1 of 3", {}, event = TagEvents.Pager), Modifier)
            s.Menu(MenuSpec(true, {}, listOf(MenuItemSpec("Reply", {}, event = TagEvents.MenuItem)), "Actions", testTag = "explicit.menu"), Modifier) { StapelText("Anchor") }
            s.Stepper(StepperSpec(1, {}, "Count", "Less", "More", event = TagEvents.Stepper), Modifier)
            s.ListStatus(ListStatusSpec(ListStatusKind.AppendFailed, "Failed", "Retry", {}, event = TagEvents.Status), Modifier)
            Box(Modifier.size(48.dp).interaction(TagEvents.Tapped) {})
            Box(Modifier.size(48.dp).interactionToggle(TagEvents.Toggled, false) {})
            Box(Modifier.size(48.dp).interactionDrag(TagEvents.Dragged, rememberDraggableState {}, Orientation.Horizontal) {})
            StapelText("12.00", Modifier.interactionTag(TagEvents.Total.at("eur")))
            Box(Modifier.size(48.dp).interactionTag(Untracked(TagEvents.Draft, UntrackedReason.Typing)))
            Box(Modifier.size(48.dp).optionalTestTag("explicit.raw"))
            StapelScreenTitle("Screen", testTag = "explicit.title")
        }
        s.Dialog(DialogSpec({}, DialogSurface.Modal, title = "Dialog", dismissLabel = "Close", testTag = "explicit.dialog", actions = listOf(ButtonSpec("OK", {}, event = TagEvents.DialogAction)))) {
            StapelText("Body")
        }
    }

    private val derived = listOf(
        "tag.slot.button.pressed", "explicit.button", "tag.slot.icon_button.pressed",
        "tag.slot.field.edited", "tag.slot.field.cleared", "tag.slot.dialog.confirmed", "tag.slot.banner.fixed", "tag.slot.surface.opened",
        "tag.slot.row.opened", "tag.slot.row_avatar.opened", "tag.slot.bar.back_pressed", "tag.slot.bar.searched", "tag.slot.bar_avatar.opened",
        "tag.slot.snackbar.undone", "tag.slot.toggle.switched", "tag.slot.tabs.picked", "tag.slot.chip.picked", "tag.slot.group_chip.picked#new",
        "tag.slot.group_chip.picked#sale", "tag.slot.avatar.opened", "tag.slot.nav.selected", "tag.slot.nav.composed", "tag.slot.rail.selected",
        "tag.slot.feed.refreshed", "tag.slot.select.opened", "tag.slot.pager.paged", "tag.slot.menu.replied", "tag.slot.stepper.changed",
        "tag.slot.list.retried", "tag.raw.box.tapped", "tag.raw.switch.toggled", "tag.raw.handle.dragged", "tag.cart.total#eur",
        "tag.form.draft.field", "explicit.code", "explicit.banner", "explicit.progress", "explicit.badge", "explicit.menu", "explicit.raw",
        "explicit.title", "explicit.dialog",
    )

    @Test
    fun withTagsOffByDefaultNoNodeOfAnySlotCarriesATag() = runComposeUiTest {
        render(tags = null) { EverySlot() }
        assertTrue(onAllNodesWithTag("tag.slot.button.pressed").fetchSemanticsNodes().isEmpty())
        assertEquals(0, onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes().size, "the default must emit no tag")
    }

    @Test
    fun withTagsOffExplicitlyNoNodeCarriesATag() = runComposeUiTest {
        render(tags = false, skin = object : StapelSkin by FoundationSkin {}) { EverySlot() }
        assertEquals(0, onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun withTagsOnEverySpecWithAnEventIsTaggedByItsIdentity() = runComposeUiTest {
        render(tags = true) { EverySlot() }
        val missing = derived.filter { onAllNodesWithTag(it, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        assertEquals(emptyList(), missing)
    }

    @Test
    fun aKeyedTagIsNameHashKeyAndABadKeyThrows() = runComposeUiTest {
        render(tags = true) {
            Column {
                for (id in listOf("a1", "b2")) StapelButton(id, {}, event = TagEvents.Button.at(id))
            }
        }
        onNodeWithTag("tag.slot.button.pressed#a1", useUnmergedTree = true).assertExists()
        onNodeWithTag("tag.slot.button.pressed#b2", useUnmergedTree = true).assertExists()
        assertFailsWith<IllegalArgumentException> { TagEvents.Button.at("a b") }
        assertFailsWith<IllegalArgumentException> { TagEvents.Total.at("x".repeat(65)) }
    }

    @Test
    fun theRawInteractionRecordsOnceWithItsKindAndTags() = runComposeUiTest {
        val r = Recorder()
        var taps = 0
        var longs = 0
        var on by mutableStateOf(false)
        render(tags = true, recorder = r) {
            Column {
                Box(Modifier.size(48.dp).interaction(TagEvents.Tapped.with(), onLongClick = { longs++ }) { taps++ })
                Box(Modifier.size(48.dp).interactionToggle(TagEvents.Toggled, on) { on = it })
            }
        }
        onNodeWithTag("tag.raw.box.tapped").performClick()
        assertEquals(1, taps)
        assertEquals(listOf("tag.raw.box.tapped" to mapOf("kind" to "click")), r.tracked)
        onNodeWithTag("tag.raw.box.tapped").performTouchInput { longClick() }
        assertEquals(1, longs)
        assertEquals("tag.raw.box.tapped" to mapOf("kind" to "long_press"), r.tracked.last())
        onNodeWithTag("tag.raw.switch.toggled").performClick()
        assertEquals("tag.raw.switch.toggled" to mapOf("checked" to "true", "kind" to "toggle"), r.tracked.last())
        assertEquals(3, r.tracked.size)
    }

    @Test
    fun withTagsOffTheSeamAddsNoModifierElement() = runComposeUiTest {
        val chains = mutableMapOf<String, Modifier>()
        val base = Modifier.size(4.dp)
        render(tags = false) {
            chains["seam"] = Modifier.interaction(TagEvents.Tapped, indication = null) {}
            chains["plain"] = Modifier.combinedClickable(interactionSource = null, indication = null) {}
            chains["tag"] = base.interactionTag(TagEvents.Total)
            chains["optional"] = base.optionalTestTag("x")
        }
        waitForIdle()
        assertSame(base, chains["tag"], "interactionTag returns its receiver")
        assertSame(base, chains["optional"], "optionalTestTag returns its receiver")
        assertEquals(chains.getValue("plain").elementNames(), chains.getValue("seam").elementNames(), "the seam's chain equals the bare clickable's")
    }

    @Test
    fun withTagsOnTheSeamAddsExactlyTheTag() = runComposeUiTest {
        val chains = mutableMapOf<String, Modifier>()
        render(tags = true) {
            chains["seam"] = Modifier.interaction(TagEvents.Tapped, indication = null) {}
            chains["plain"] = Modifier.combinedClickable(interactionSource = null, indication = null) {}
        }
        waitForIdle()
        val seam = chains.getValue("seam").elementNames()
        assertEquals(chains.getValue("plain").elementNames() + seam.last(), seam)
        assertTrue("TestTag" in seam.last(), seam.last())
    }

    private fun Modifier.elementNames(): List<String> = foldIn(emptyList()) { acc, e -> acc + (e::class.simpleName ?: "?") }

    @Test
    fun aScrollRecordsOnSettleOnlyForADeeperBucketAndAtMostFiveTimes() = runComposeUiTest {
        val r = Recorder()
        render(tags = true, recorder = r) {
            val state = rememberScrollState()
            Column(Modifier.height(200.dp).verticalScroll(state).interactionScroll(TagEvents.Scrolled, state)) {
                for (i in 1..60) StapelText("Line $i", Modifier.height(40.dp))
            }
        }
        mainClock.advanceTimeBy(500)
        assertEquals(emptyList(), r.tracked, "appearing is not scrolling")
        repeat(12) { onNodeWithTag("tag.raw.list.scrolled").performTouchInput { swipeUp() } }
        mainClock.advanceTimeBy(500)
        val first = r.tracked.toList()
        assertTrue(first.size in 1..4, "a fling through 100 % records at most four: $first")
        assertTrue(first.all { it.first == "tag.raw.list.scrolled" && it.second["kind"] == "scroll" })
        assertEquals(mapOf("depth" to "100", "reached_end" to "true", "kind" to "scroll"), first.last().second)
        repeat(12) { onNodeWithTag("tag.raw.list.scrolled").performTouchInput { swipeDown() } }
        mainClock.advanceTimeBy(500)
        repeat(12) { onNodeWithTag("tag.raw.list.scrolled").performTouchInput { swipeUp() } }
        mainClock.advanceTimeBy(500)
        assertEquals(first, r.tracked, "a second pass records nothing")
    }

    @Test
    fun aLazyListRecordsItemBucketsAndTheEnd() = runComposeUiTest {
        val r = Recorder()
        render(tags = true, recorder = r) {
            val state = rememberLazyListState()
            LazyColumn(Modifier.height(200.dp).interactionScroll(TagEvents.Scrolled, state), state) {
                items(300) { StapelText("Item $it", Modifier.height(40.dp)) }
            }
        }
        mainClock.advanceTimeBy(500)
        repeat(200) { onNodeWithTag("tag.raw.list.scrolled").performTouchInput { swipeUp() } }
        mainClock.advanceTimeBy(500)
        val records = r.tracked.map { it.second - "kind" }
        assertTrue(records.isNotEmpty(), "scrolling to the end records")
        assertTrue(records.size <= 5, "at most five per appearance: $records")
        assertEquals("250", records.last().getValue("depth"), "$records")
        val depths = records.map { it.getValue("depth").toInt() }
        assertEquals(depths.sorted(), depths, "each record is deeper")
        assertTrue(depths.all { it in ITEM_BUCKETS }, "$depths")
    }

    @Test
    fun aTextFieldRecordsOneEditOnBlurAfterAChangeAndNeverTheText() = runComposeUiTest {
        val r = Recorder()
        var focus: FocusManager? = null
        render(tags = true, recorder = r) {
            focus = LocalFocusManager.current
            val name = remember { TextFieldState("Ada") }
            StapelTextField(name, "Name", event = TagEvents.Edited)
        }
        // Focus leaves through the focus manager: a tap on another field does not move focus under the iOS test input.
        fun blur() {
            runOnIdle { focus!!.clearFocus(force = true) }
            waitForIdle()
        }
        onNodeWithTag("tag.form.name.edited").performClick()
        onNodeWithTag("tag.form.name.edited").assertIsFocused()
        blur()
        assertEquals(emptyList(), r.tracked, "focus without a change records nothing")
        onNodeWithTag("tag.form.name.edited").performClick()
        onNodeWithTag("tag.form.name.edited").performTextInput(" Lovelace secret")
        assertEquals(emptyList(), r.tracked, "never per keystroke")
        blur()
        assertEquals(listOf("tag.form.name.edited" to mapOf("kind" to "edit")), r.tracked)
        assertTrue(r.tracked.none { (_, props) -> props.values.any { "Lovelace" in it || "Ada" in it } })
    }

    @Test
    fun aProgrammaticScrollIsNotRecorded() = runComposeUiTest {
        val r = Recorder()
        var scope: CoroutineScope? = null
        val state = ScrollState(0)
        render(tags = true, recorder = r) {
            scope = rememberCoroutineScope()
            Column(Modifier.height(200.dp).verticalScroll(state).interactionScroll(TagEvents.Scrolled, state)) {
                for (i in 1..60) StapelText("Line $i", Modifier.height(40.dp))
            }
        }
        mainClock.advanceTimeBy(500)
        runOnIdle { scope!!.launch { state.animateScrollTo(state.maxValue) } }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        assertEquals(state.maxValue, state.value, "the animation ran")
        assertEquals(emptyList(), r.tracked, "the app's animateScrollTo is not the person's scroll")
        runOnIdle { scope!!.launch { state.scrollTo(0) } }
        mainClock.advanceTimeBy(500)
        repeat(12) { onNodeWithTag("tag.raw.list.scrolled").performTouchInput { swipeUp() } }
        mainClock.advanceTimeBy(500)
        assertEquals(emptyList(), r.tracked, "depths the app already scrolled to are the baseline, not a record")
    }

    @Test
    fun aLazyScrollToItemIsNotRecordedButADragIs() = runComposeUiTest {
        val r = Recorder()
        var scope: CoroutineScope? = null
        val state = LazyListState()
        render(tags = true, recorder = r) {
            scope = rememberCoroutineScope()
            LazyColumn(Modifier.height(200.dp).interactionScroll(TagEvents.Scrolled, state), state) {
                items(300) { StapelText("Item $it", Modifier.height(40.dp)) }
            }
        }
        mainClock.advanceTimeBy(500)
        runOnIdle { scope!!.launch { state.scrollToItem(30) } }
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertEquals(30, state.firstVisibleItemIndex)
        assertEquals(emptyList(), r.tracked, "a chat jumping to its newest message is not a scroll")
        repeat(30) { onNodeWithTag("tag.raw.list.scrolled").performTouchInput { swipeUp() } }
        mainClock.advanceTimeBy(500)
        assertTrue(r.tracked.isNotEmpty(), "the person's drag past the baseline records")
        assertTrue(r.tracked.all { it.second.getValue("depth").toInt() >= 50 }, "${r.tracked}")
    }

    @Test
    fun contentShrinkingUnderAFixedOffsetIsNotRecorded() = runComposeUiTest {
        val r = Recorder()
        var scope: CoroutineScope? = null
        var lines by mutableStateOf(60)
        val state = ScrollState(0)
        render(tags = true, recorder = r) {
            scope = rememberCoroutineScope()
            Column(Modifier.height(200.dp).verticalScroll(state).interactionScroll(TagEvents.Scrolled, state)) {
                for (i in 1..lines) StapelText("Line $i", Modifier.height(40.dp))
            }
        }
        mainClock.advanceTimeBy(500)
        runOnIdle { scope!!.launch { state.scrollTo(400) } }
        mainClock.advanceTimeBy(500)
        lines = 16
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertTrue(state.value > 0 && state.value * 100 >= 75 * state.maxValue, "the offset is now deep in a shorter range: ${state.value}/${state.maxValue}")
        assertEquals(emptyList(), r.tracked, "the range shrank under the offset; nobody scrolled")
    }

    @Test
    fun aCancelledDragRecordsNothingAndACommittedOneRecordsOnce() = runComposeUiTest {
        val r = Recorder()
        var commits = 0
        var cancels = 0
        var stealing by mutableStateOf(true)
        render(tags = true, recorder = r) {
            Box(
                Modifier.size(200.dp).interactionDrag(TagEvents.Dragged, rememberDraggableState {}, Orientation.Horizontal, onCancel = { cancels++ }) { commits++ },
            ) {
                // A child that takes the gesture over mid-drag: the parent's drag is cancelled.
                Box(
                    Modifier.size(200.dp).pointerInput(stealing) {
                        awaitPointerEventScope {
                            var moves = 0
                            while (true) {
                                val e = awaitPointerEvent()
                                if (stealing && e.type == PointerEventType.Move && ++moves > 3) e.changes.forEach { it.consume() }
                            }
                        }
                    },
                )
            }
        }
        onNodeWithTag("tag.raw.handle.dragged").performTouchInput { swipeRight(startX = 10f, endX = 190f, durationMillis = 400) }
        waitForIdle()
        assertEquals(1, cancels, "the drag was taken over")
        assertEquals(0, commits)
        assertEquals(emptyList(), r.tracked, "a cancelled drag is not a commit")
        stealing = false
        waitForIdle()
        onNodeWithTag("tag.raw.handle.dragged").performTouchInput { swipeRight(startX = 10f, endX = 190f, durationMillis = 400) }
        waitForIdle()
        assertEquals(1, commits)
        assertEquals(listOf("tag.raw.handle.dragged" to mapOf("kind" to "drag")), r.tracked)
    }

    @Test
    fun aDragsDiscreteEquivalentIsAnAccessibilityActionThatRecords() = runComposeUiTest {
        val r = Recorder()
        var stepped = 0
        render(tags = true, recorder = r) {
            Box(
                Modifier.size(48.dp).interactionDrag(
                    TagEvents.Dragged, rememberDraggableState {}, Orientation.Horizontal,
                    accessibilityActionLabel = "Move right", onAccessibilityAction = { stepped++ },
                ) {},
            )
        }
        onNodeWithTag("tag.raw.handle.dragged").performCustomAccessibilityActionWithLabel("Move right")
        assertEquals(1, stepped)
        assertEquals(listOf("tag.raw.handle.dragged" to mapOf("kind" to "drag")), r.tracked)
    }

    @Test
    fun aDoubleTapRecordsOneClickAndRunsItsHandler() = runComposeUiTest {
        val r = Recorder()
        var taps = 0
        var doubles = 0
        render(tags = true, recorder = r) {
            Box(Modifier.size(48.dp).interaction(TagEvents.Tapped, onDoubleClick = { doubles++ }) { taps++ })
        }
        onNodeWithTag("tag.raw.box.tapped").performTouchInput { doubleClick() }
        waitForIdle()
        assertEquals(1, doubles)
        assertEquals(0, taps)
        assertEquals(listOf("tag.raw.box.tapped" to mapOf("kind" to "click")), r.tracked)
    }

    @Test
    fun withTagsOffASpecWhoseEventRecordsNothingIsPassedThroughUncopied() {
        val spec = ButtonSpec("Total", {}, event = TagEvents.Total)
        assertSame(spec, spec.armed(Recorder(), tags = false), "no derived tag, no copy")
        assertEquals("tag.cart.total", spec.armed(Recorder(), tags = true).testTag)
        val recording = ButtonSpec("Go", {}, event = TagEvents.Button)
        assertTrue(recording.armed(Recorder(), tags = false) !== recording, "a recording spec carries its wrapped handler")
        assertEquals(null, recording.armed(Recorder(), tags = false).testTag, "with tags off nothing is derived")
    }

    @Test
    fun pageDownScrollingIsThePersonsScroll() = runComposeUiTest {
        val r = Recorder()
        val state = ScrollState(0)
        val first = FocusRequester()
        render(tags = true, recorder = r) {
            Column(Modifier.height(200.dp).verticalScroll(state).interactionScroll(TagEvents.Scrolled, state)) {
                Box(Modifier.size(40.dp).focusRequester(first).focusable().stapelTestTag("focus.first"))
                for (i in 1..60) StapelText("Line $i", Modifier.height(40.dp))
            }
        }
        mainClock.advanceTimeBy(500)
        runOnIdle { first.requestFocus() }
        repeat(20) { onNodeWithTag("focus.first").performKeyInput { pressKey(Key.PageDown) } }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertTrue(state.value > 0, "page down scrolled the container: ${state.value}")
        assertTrue(r.tracked.isNotEmpty(), "a keyboard scroll records")
        assertTrue(r.tracked.all { it.first == "tag.raw.list.scrolled" && it.second["kind"] == "scroll" }, "${r.tracked}")
        assertEquals("100", r.tracked.last().second["depth"], "${r.tracked}")
    }

    @Test
    fun arrowKeyScrollingIsThePersonsScroll() = runComposeUiTest {
        val r = Recorder()
        val state = ScrollState(0)
        val first = FocusRequester()
        render(tags = true, recorder = r) {
            val scope = rememberCoroutineScope()
            Column(Modifier.height(200.dp).verticalScroll(state).interactionScroll(TagEvents.Scrolled, state)) {
                // A roving-focus list: the focused element handles the arrow and scrolls by code, after the
                // container has seen the key (the seam observes keys in the preview pass, before any handler).
                Box(
                    Modifier.size(40.dp).focusRequester(first).focusable().stapelTestTag("focus.first").onKeyEvent {
                        if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionDown) {
                            scope.launch { state.scrollBy(400f) }
                            true
                        } else {
                            false
                        }
                    },
                )
                for (i in 1..60) StapelText("Line $i", Modifier.height(40.dp))
            }
        }
        mainClock.advanceTimeBy(500)
        runOnIdle { first.requestFocus() }
        repeat(8) {
            onNodeWithTag("focus.first").performKeyInput { pressKey(Key.DirectionDown) }
            mainClock.advanceTimeBy(300)
        }
        waitForIdle()
        assertTrue(state.value > 0, "the arrow scrolled the container: ${state.value}")
        assertTrue(r.tracked.isNotEmpty(), "an arrow-key scroll records")
        assertTrue(r.tracked.all { it.second["kind"] == "scroll" }, "${r.tracked}")
        val depths = r.tracked.map { it.second.getValue("depth").toInt() }
        assertEquals(depths.sorted(), depths, "each record is deeper: $depths")
    }

    @Test
    fun aSidewaysDragDoesNotMakeTheNextDepthChangeThePersons() = runComposeUiTest {
        val r = Recorder()
        var scope: CoroutineScope? = null
        val state = ScrollState(0)
        render(tags = true, recorder = r) {
            scope = rememberCoroutineScope()
            Column(Modifier.height(200.dp).verticalScroll(state).interactionScroll(TagEvents.Scrolled, state)) {
                for (i in 1..60) StapelText("Line $i", Modifier.height(40.dp))
            }
        }
        mainClock.advanceTimeBy(500)
        onNodeWithTag("tag.raw.list.scrolled").performTouchInput { swipeRight() }
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertEquals(0, state.value, "a sideways drag does not scroll a vertical container")
        runOnIdle { scope!!.launch { state.scrollTo(state.maxValue) } }
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertEquals(state.maxValue, state.value)
        assertEquals(emptyList(), r.tracked, "the app's scroll after a sideways drag is not the person's")
        runOnIdle { scope!!.launch { state.scrollTo(0) } }
        mainClock.advanceTimeBy(500)
        repeat(12) { onNodeWithTag("tag.raw.list.scrolled").performTouchInput { swipeUp() } }
        mainClock.advanceTimeBy(500)
        assertEquals(emptyList(), r.tracked, "depths the app reached stay the baseline")
    }

    @Test
    fun aDragAlongAHorizontalContainerIsItsScroll() = runComposeUiTest {
        val r = Recorder()
        val state = ScrollState(0)
        render(tags = true, recorder = r) {
            Row(Modifier.width(200.dp).horizontalScroll(state).interactionScroll(TagEvents.Scrolled, state, Orientation.Horizontal)) {
                for (i in 1..60) StapelText("Cell $i", Modifier.width(40.dp))
            }
        }
        mainClock.advanceTimeBy(500)
        onNodeWithTag("tag.raw.list.scrolled").performTouchInput { swipeUp() }
        mainClock.advanceTimeBy(500)
        assertEquals(emptyList(), r.tracked, "a vertical drag is not a horizontal container's scroll")
        repeat(12) { onNodeWithTag("tag.raw.list.scrolled").performTouchInput { swipeLeft() } }
        mainClock.advanceTimeBy(500)
        assertTrue(r.tracked.isNotEmpty(), "a drag along the axis records")
    }
}
