package stapel.ui.testing

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.runtime.EventCatalog
import stapel.runtime.Mark
import stapel.runtime.StapelEvent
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
    val Total: Mark = mark("kit.order.total", "The total")
}

@OptIn(ExperimentalTestApi::class)
class StapelUiTestingTest {
    @Test
    fun actFindsByIdentityPerformsAndAssertsOneRecord() = runComposeUiTest {
        var saved = 0
        setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) {
                Column {
                    StapelButton("Save", { saved++ }, event = KitEvents.Saved)
                    for (id in listOf("a1", "b2")) StapelButton(id, {}, event = KitEvents.Opened.at(id))
                    StapelText("9.99", Modifier.interactionTag(KitEvents.Total))
                }
            }
        }
        runScenario("orders.save", "phone") {
            act(KitEvents.Saved)
            act(KitEvents.Opened, key = "b2")
            see(KitEvents.Total)
        }
        assertEquals(1, saved)
        assertEquals(listOf("kit.order.saved", "kit.order.opened"), recordedAnalytics.tracked)
        assertEquals(
            listOf(
                """{"scenario":"orders.save","variant":"phone","id":"kit.order.saved","kind":"event"}""",
                """{"scenario":"orders.save","variant":"phone","id":"kit.order.opened#b2","kind":"event"}""",
                """{"scenario":"orders.save","variant":"phone","id":"kit.order.total","kind":"mark"}""",
            ),
            scenarioLines.takeLast(3),
        )
    }

    @Test
    fun aKeylessTagOnTwoElementsFailsWithBothPaths() = runComposeUiTest {
        setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) { Column {
                StapelText("1", Modifier.interactionTag(KitEvents.Total))
                StapelText("2", Modifier.interactionTag(KitEvents.Total))
            } }
        }
        val e = assertFailsWith<IllegalStateException> { see(KitEvents.Total) }
        assertTrue("2 elements" in e.message.orEmpty() && e.message.orEmpty().count { it == '|' } == 1, e.message)
    }

    @Test
    fun actFailsWhenTheInteractionRecordsOtherThanOnce() = runComposeUiTest {
        setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) { Column {
                StapelText("silent", Modifier.interactionTag(KitEvents.Saved))
                StapelText("double", Modifier.interaction(KitEvents.Twice) { recordedAnalytics.track("kit.order.doubled", emptyMap()) })
            } }
        }
        assertFailsWith<IllegalStateException> { act(KitEvents.Saved) }
        assertFailsWith<IllegalStateException> { act(KitEvents.Twice) }
    }

    @Test
    fun actFailsOnAPropThatHoldsText() = runComposeUiTest {
        setStapelContent {
            StapelTheme(skin = stapel.ui.skin.FoundationSkin) { StapelText("x", Modifier.interaction(KitEvents.Saved.with("note" to "free text")) {}) }
        }
        val e = assertFailsWith<IllegalStateException> { act(KitEvents.Saved) }
        assertTrue("pii rejected" in e.message.orEmpty(), e.message)
    }
}
