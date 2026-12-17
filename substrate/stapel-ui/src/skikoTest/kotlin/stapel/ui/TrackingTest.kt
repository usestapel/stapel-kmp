package stapel.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.runtime.Analytics
import stapel.runtime.EventCatalog
import stapel.runtime.Prop
import stapel.runtime.StapelEvent
import stapel.runtime.Untracked
import stapel.tokens.ThemeMode
import stapel.ui.skin.FoundationSkin
import stapel.ui.skin.StapelSkin
import stapel.ui.skin.ToggleKind
import kotlin.test.Test
import kotlin.test.assertEquals

private object TestEvents : EventCatalog("test") {
    val Saved: StapelEvent = event("test.item.saved", "Saved", "where" to Prop.qualifiedId("Where"))
    val Opened: StapelEvent = event("test.row.opened", "A row was opened")
    val Acted: StapelEvent = event("test.row.acted", "The row's button was pressed")
    val Switched: StapelEvent = event("test.option.switched", "A switch", "checked" to Prop.boolean("New state"))
    val Picked: StapelEvent = event("test.tab.picked", "A tab", "index" to Prop.number("Picked tab"))
    val Sent: StapelEvent = event("test.form.sent", "A handler wrapped by tracked", "size" to Prop.number("Size"))
    val Whole: StapelEvent = event("test.surface.swiped", "A whole-surface gesture")
}

/** Spec events record through LocalStapelAnalytics once per interaction, before the handler, under any skin (a custom one too). */
@OptIn(ExperimentalTestApi::class)
class TrackingTest {
    private class Recorder : Analytics {
        val tracked = mutableListOf<Pair<String, Map<String, String>>>()
        override fun track(event: String, props: Map<String, String>) {
            tracked += event to props
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    private fun ComposeUiTest.themed(recorder: Analytics?, skin: StapelSkin = FoundationSkin, content: @Composable () -> Unit) {
        setStapelContent {
            StapelTheme(skin = skin, mode = ThemeMode.Light) {
                if (recorder != null) CompositionLocalProvider(LocalStapelAnalytics provides recorder) { content() } else content()
            }
        }
    }

    @Test
    fun aSpecEventIsRecordedOnceBeforeItsHandler() {
        for (skin in listOf<StapelSkin>(FoundationSkin, object : StapelSkin by FoundationSkin {})) runComposeUiTest {
            val r = Recorder()
            val order = mutableListOf<String>()
            themed(r, skin) {
                StapelButton("Save", { order += "handler:${r.tracked.size}" }, testTag = "save", event = TestEvents.Saved.with("where" to "form"))
            }
            onNodeWithTag("save").performClick()
            assertEquals(listOf("test.item.saved" to mapOf("where" to "form", "kind" to "click")), r.tracked, "$skin")
            assertEquals(listOf("handler:1"), order, "$skin: the event is recorded before the handler runs")
        }
    }

    @Test
    fun aToggleAndTabsAddTheValueTheInteractionCommitted() = runComposeUiTest {
        val r = Recorder()
        themed(r) {
            var on by remember { mutableStateOf(false) }
            var tab by remember { mutableStateOf(0) }
            Column {
                StapelToggle(ToggleKind.Switch, on, { on = it }, "Option", testTag = "switch", event = TestEvents.Switched)
                StapelTabs(listOf("One", "Two"), tab, { tab = it }, event = TestEvents.Picked)
            }
        }
        onNodeWithTag("switch").performClick()
        onNodeWithText("Two").performClick()
        assertEquals(
            listOf("test.option.switched" to mapOf("checked" to "true", "kind" to "toggle"), "test.tab.picked" to mapOf("index" to "1", "kind" to "select")),
            r.tracked,
        )
    }

    /** A release build: tags off. The records do not depend on them (an element found by its text records). */
    @Test
    fun withTagsOffAnElementFoundByItsTextStillRecords() = runComposeUiTest {
        val r = Recorder()
        themed(r) {
            CompositionLocalProvider(LocalStapelTestTags provides false) {
                var on by remember { mutableStateOf(false) }
                var tab by remember { mutableStateOf(0) }
                Column {
                    StapelButton("Save", {}, event = TestEvents.Saved.with("where" to "form"))
                    StapelToggle(ToggleKind.Switch, on, { on = it }, "Option", event = TestEvents.Switched)
                    StapelTabs(listOf("One", "Two"), tab, { tab = it }, event = TestEvents.Picked)
                }
            }
        }
        onNodeWithText("Save").performClick()
        onNodeWithText("Option").performClick()
        onNodeWithText("Two").performClick()
        assertEquals(
            listOf(
                "test.item.saved" to mapOf("where" to "form", "kind" to "click"),
                "test.option.switched" to mapOf("checked" to "true", "kind" to "toggle"),
                "test.tab.picked" to mapOf("index" to "1", "kind" to "select"),
            ),
            r.tracked,
        )
        assertEquals(0, onAllNodes(hasTestTag(TestEvents.Saved.name)).fetchSemanticsNodes().size, "no tag was written")
    }

    @Test
    fun aButtonInsideATrackedRowRecordsOnlyItself() = runComposeUiTest {
        val r = Recorder()
        themed(r) {
            StapelListItem(
                "Row", testTag = "row", onClick = {}, event = TestEvents.Opened,
                trailing = { StapelButton("Act", {}, testTag = "act", event = TestEvents.Acted) },
            )
        }
        onNodeWithTag("act").performClick()
        assertEquals(listOf("test.row.acted"), r.tracked.map { it.first })
        onNodeWithTag("row").performClick()
        assertEquals(listOf("test.row.acted", "test.row.opened"), r.tracked.map { it.first })
    }

    @Test
    fun trackedWrapsAHandlerAndUntrackedRecordsNothing() = runComposeUiTest {
        val r = Recorder()
        var got: Int? = null
        themed(r) {
            val send = tracked(TestEvents.Sent, { n: Int -> mapOf("size" to "$n") }) { got = it }
            val track = rememberTrack()
            Column {
                StapelButton("Send", { send(3) }, testTag = "send", event = @Suppress("DEPRECATION") Untracked("the wrapped handler records"))
                StapelButton("Whole", { track(TestEvents.Whole) }, testTag = "whole", event = @Suppress("DEPRECATION") Untracked("the emitter records"))
            }
        }
        onNodeWithTag("send").performClick()
        onNodeWithTag("whole").performClick()
        assertEquals(3, got)
        assertEquals(listOf("test.form.sent" to mapOf("size" to "3"), "test.surface.swiped" to emptyMap()), r.tracked)
    }

    @Test
    fun scrollingRecordsNothing() = runComposeUiTest {
        val r = Recorder()
        themed(r) {
            Column(Modifier.height(200.dp).verticalScroll(rememberScrollState()).testTag("list")) {
                for (i in 1..30) StapelListItem("Row $i", onClick = {}, event = TestEvents.Opened)
            }
        }
        onNodeWithTag("list").performTouchInput { swipeUp() }
        waitForIdle()
        assertEquals(emptyList(), r.tracked)
    }

    @Test
    fun withoutABoundAnalyticsTheHandlerStillRuns() = runComposeUiTest {
        var ran = false
        themed(null) { StapelButton("Save", { ran = true }, testTag = "save", event = TestEvents.Saved) }
        onNodeWithTag("save").performClick()
        assertEquals(true, ran)
    }
}
