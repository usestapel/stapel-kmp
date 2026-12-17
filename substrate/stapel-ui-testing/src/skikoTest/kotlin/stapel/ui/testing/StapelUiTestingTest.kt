package stapel.ui.testing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import stapel.runtime.EventCatalog
import stapel.runtime.FlowStep
import stapel.runtime.Mark
import stapel.runtime.Prop
import stapel.runtime.StapelEvent
import stapel.runtime.Untracked
import stapel.runtime.UntrackedReason
import stapel.runtime.track
import stapel.ui.LocalStapelAnalytics
import stapel.ui.StapelButton
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.interaction.interaction
import stapel.ui.interaction.interactionTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private object KitEvents : EventCatalog("kit") {
    val Saved: StapelEvent = event("kit.order.saved", "Saved")
    val Opened: StapelEvent = event("kit.order.opened", "An order row was opened")
    val Twice: StapelEvent = event("kit.order.doubled", "Recorded twice by a broken handler")
    val Noted: StapelEvent = event("kit.order.noted", "Carries a declared prop", "via" to Prop.oneOf("How", "menu", "swipe"))
    val Later: StapelEvent = event("kit.order.settled", "Recorded after a delay, as a scroll's settle is")
    val Total: Mark = mark("kit.order.total", "The total")
    val Draft: Mark = mark("kit.order.draft", "A draft field")
    val Step: Mark = mark("kit.order.next", "The checkout's next button")
}

@OptIn(ExperimentalTestApi::class)
class StapelUiTestingTest {
    @Test
    fun actFindsByIdentityPerformsAndAssertsOneRecordFromThatElement() = runComposeUiTest {
        var saved = 0
        val ui = setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) {
                Column {
                    StapelButton("Save", { saved++ }, event = KitEvents.Saved)
                    for (id in listOf("a1", "b2")) StapelButton(id, {}, event = KitEvents.Opened.at(id))
                    StapelText("9.99", Modifier.interactionTag(KitEvents.Total))
                }
            }
        }
        ui.scenario("orders.save", "phone") {
            act(KitEvents.Saved)
            act(KitEvents.Opened, key = "b2")
            see(KitEvents.Total)
        }
        assertEquals(1, saved)
        assertEquals(listOf("kit.order.saved", "kit.order.opened"), ui.analytics.tracked)
        assertEquals(listOf("kit.order.saved", "kit.order.opened#b2"), ui.records.map { it.id })
        assertEquals(
            listOf(
                """{"scenario":"orders.save","variant":"phone","id":"kit.order.saved","kind":"event"}""",
                """{"scenario":"orders.save","variant":"phone","id":"kit.order.opened#b2","kind":"event"}""",
                """{"scenario":"orders.save","variant":"phone","id":"kit.order.total","kind":"mark"}""",
            ),
            ui.scenarioLines,
        )
    }

    @Test
    fun aRecordFromAnotherRowFails() = runComposeUiTest {
        val ui = setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) {
                Column {
                    // A broken list: row b2's tap target records row a1's event.
                    Box(Modifier.size(48.dp).interactionTag(KitEvents.Opened.at("b2"))) {
                        Box(Modifier.fillMaxSize().interaction(KitEvents.Opened.at("a1")) {})
                    }
                }
            }
        }
        val e = assertFailsWith<IllegalStateException> { ui.act(KitEvents.Opened, key = "b2") }
        assertTrue("came from kit.order.opened#a1" in e.message.orEmpty(), e.message)
    }

    @Test
    fun aMarkAFlowStepAndAnOptOutMustRecordNothing() = runComposeUiTest {
        var leak by mutableStateOf(false)
        val ui = setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) {
                val analytics = LocalStapelAnalytics.current
                Column {
                    StapelText("draft", Modifier.size(48.dp).interactionTag(Untracked(KitEvents.Draft, UntrackedReason.Typing)))
                    StapelButton("Next", { if (leak) analytics.track(KitEvents.Saved) }, event = FlowStep("checkout", KitEvents.Step))
                }
            }
        }
        ui.act(Untracked(KitEvents.Draft, UntrackedReason.Typing))
        ui.act(FlowStep("checkout", KitEvents.Step))
        leak = true
        waitForIdle()
        val e = assertFailsWith<IllegalStateException> { ui.act(FlowStep("checkout", KitEvents.Step)) }
        assertTrue("records nothing" in e.message.orEmpty(), e.message)
    }

    @Test
    fun actWaitsForARecordThatArrivesAfterTheAction() = runComposeUiTest {
        var tapped by mutableStateOf(0)
        val ui = setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) {
                val analytics = LocalStapelAnalytics.current
                LaunchedEffect(tapped) {
                    if (tapped > 0) {
                        delay(200)
                        analytics.track(KitEvents.Later)
                    }
                }
                // The tap itself records nothing; the record arrives 200 ms later, as a scroll's settle does.
                StapelText("later", Modifier.size(48.dp).interactionTag(KitEvents.Later).clickable { tapped++ })
            }
        }
        ui.act(KitEvents.Later)
        assertEquals(listOf("kit.order.settled"), ui.records.map { it.id })
    }

    @Test
    fun eachTestHasItsOwnRecords() = runComposeUiTest {
        val first = StapelUi(this)
        val second = StapelUi(this)
        setContent { StapelTestContent(first) { StapelTheme(skin = stapel.ui.skin.FoundationSkin) { StapelButton("Save", {}, event = KitEvents.Saved) } } }
        first.act(KitEvents.Saved)
        assertEquals(1, first.records.size)
        assertEquals(0, second.records.size, "no state is shared between kit instances")
    }

    @Test
    fun aKeylessTagOnTwoElementsFailsWithBothPaths() = runComposeUiTest {
        val ui = setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) { Column {
                StapelText("1", Modifier.interactionTag(KitEvents.Total))
                StapelText("2", Modifier.interactionTag(KitEvents.Total))
            } }
        }
        val e = assertFailsWith<IllegalStateException> { ui.see(KitEvents.Total) }
        assertTrue("2 elements" in e.message.orEmpty() && e.message.orEmpty().count { it == '|' } == 1, e.message)
    }

    @Test
    fun actFailsWhenTheInteractionRecordsOtherThanOnce() = runComposeUiTest {
        val ui = setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) { Column {
                val analytics = LocalStapelAnalytics.current
                StapelText("silent", Modifier.interactionTag(KitEvents.Saved))
                StapelText("double", Modifier.interaction(KitEvents.Twice) { analytics.track(KitEvents.Twice) })
            } }
        }
        assertFailsWith<IllegalStateException> { ui.act(KitEvents.Saved) }
        assertFailsWith<IllegalStateException> { ui.act(KitEvents.Twice) }
    }

    @Test
    fun underTheKitAValueOutsideItsDeclaredSetThrows() = runComposeUiTest {
        var failure: Throwable? = null
        setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) {
                Box(Modifier.size(48.dp).interaction(KitEvents.Noted.with("via" to "free text")) {})
            }
        }
        try {
            onNode(hasInteraction(KitEvents.Noted), useUnmergedTree = true).performClick()
        } catch (t: IllegalArgumentException) {
            failure = t
        }
        assertTrue(failure?.message.orEmpty().startsWith("stapel.canon kit.order.noted"), "$failure")
    }
}
