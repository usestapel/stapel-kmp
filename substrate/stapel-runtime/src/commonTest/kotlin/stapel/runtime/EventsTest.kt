package stapel.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EventsTest {
    private object Demo : EventCatalog("demo") {
        val Opened = event("demo.item.opened", "An item was opened", "id" to "The item id")
        val Closed = event("demo.item.closed", "An item was closed")
    }

    private class Recorder : Analytics {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        override fun track(event: String, props: Map<String, String>) {
            calls += event to props
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    @Test
    fun aCatalogueListsItsEventsAndRegistryInDeclarationOrder() {
        assertEquals(listOf("demo.item.opened", "demo.item.closed"), Demo.events.map { it.name })
        assertEquals(setOf("demo.item.opened", "demo.item.closed"), Demo.registry)
        assertEquals(mapOf("id" to "The item id"), Demo.Opened.props)
    }

    @Test
    fun eachOutcomeRecordsWhatItSays() {
        val r = Recorder()
        r.track(Demo.Closed)
        r.track(Demo.Opened.with("id" to "7"), mapOf("checked" to "true"))
        r.track(FlowStep("checkout"))
        r.track(Untracked("a dismissal"))
        assertEquals(listOf("demo.item.closed" to emptyMap(), "demo.item.opened" to mapOf("id" to "7", "checked" to "true")), r.calls)
    }

    @Test
    fun undeclaredPropsAreNamed() {
        assertEquals(setOf("name"), Demo.Opened.undeclared(mapOf("id" to "1", "name" to "x")))
        assertTrue(Demo.Opened.undeclared(mapOf("id" to "1")).isEmpty())
    }

    @Test
    fun malformedDeclarationsFailOnFirstUse() {
        class TwoSegments : EventCatalog("demo") { val e = event("demo.opened", "x") }
        class OtherArea : EventCatalog("demo") { val e = event("shop.item.opened", "x") }
        class Upper : EventCatalog("demo") { val e = event("demo.Item.opened", "x") }
        class NoDescription : EventCatalog("demo") { val e = event("demo.item.opened", " ") }
        class Twice : EventCatalog("demo") {
            val a = event("demo.item.opened", "x")
            val b = event("demo.item.opened", "y")
        }
        class BlankProp : EventCatalog("demo") { val e = event("demo.item.opened", "x", "id" to "") }
        for (make in listOf(::TwoSegments, ::OtherArea, ::Upper, ::NoDescription, ::Twice, ::BlankProp)) {
            assertFailsWith<IllegalArgumentException> { make() }
        }
    }

    @Test
    fun aFlowStepAndAnOptOutNeedTheirReason() {
        assertFailsWith<IllegalArgumentException> { FlowStep(" ") }
        assertFailsWith<IllegalArgumentException> { Untracked("") }
    }
}
