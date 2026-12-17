package stapel.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EventsTest {
    private object Demo : EventCatalog("demo") {
        val Opened = event("demo.item.opened", "An item was opened", "id" to "The item id")
        val Closed = event("demo.item.closed", "An item was closed")
        val Status = mark("demo.item.status", "The status chip of an item")
        val Reply = mark("demo.reply.field", "The reply draft field")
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
        r.track(FlowStep("checkout", Demo.Status))
        r.track(Untracked(Demo.Reply, UntrackedReason.Typing))
        r.track(Demo.Status)
        r.track(Demo.Closed.at("a-1"), kind = InteractionKind.LongPress)
        assertEquals(
            listOf(
                "demo.item.closed" to emptyMap(),
                "demo.item.opened" to mapOf("id" to "7", "checked" to "true"),
                "demo.item.closed" to mapOf("kind" to "long_press"),
            ),
            r.calls,
        )
    }

    @Test
    fun theIdentityIsTheDeclarationNameOrNameHashKey() {
        assertEquals("demo.item.closed", Demo.Closed.id)
        assertEquals("demo.item.opened", Demo.Opened.with("id" to "7").id)
        assertEquals("demo.item.opened#ord_42-B", Demo.Opened.at("ord_42-B").id)
        assertEquals("demo.item.opened#7", Demo.Opened.with("id" to "7").at("7").id)
        assertEquals(mapOf("id" to "7"), Demo.Opened.with("id" to "7").at("7").props)
        assertEquals("demo.item.status#paid", Demo.Status.at("paid").id)
        assertEquals("demo.item.status", FlowStep("checkout", Demo.Status).id)
        assertEquals("demo.reply.field", Untracked(Demo.Reply, UntrackedReason.Typing).id)
        assertEquals("typing", Untracked(Demo.Reply, UntrackedReason.Typing).note)
        assertEquals(listOf("demo.item.status", "demo.reply.field"), Demo.marks.map { it.name })
        assertEquals(setOf("demo.item.opened", "demo.item.closed"), Demo.registry)
    }

    @Test
    fun aMalformedKeyThrows() {
        for (bad in listOf("", "a b", "x/y", "ключ", "a".repeat(65), "a#b")) {
            assertFailsWith<IllegalArgumentException>(bad) { Demo.Opened.at(bad) }
            assertFailsWith<IllegalArgumentException>(bad) { Demo.Status.at(bad) }
        }
        assertEquals("demo.item.opened#${"a".repeat(64)}", Demo.Opened.at("a".repeat(64)).id)
    }

    @Suppress("DEPRECATION") // the deprecated unmarked forms stay until every caller declares a mark
    @Test
    fun theDeprecatedFormsHaveNoIdentity() {
        assertEquals(null, FlowStep("checkout").id)
        assertEquals(null, Untracked("a dismissal").id)
        assertEquals("a dismissal", Untracked("a dismissal").note)
        assertEquals(null, Untracked("a dismissal").reason)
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
        class SevenSegments : EventCatalog("demo") { val e = event("demo.a.b.c.d.e.opened", "x") }
        class MarkTwice : EventCatalog("demo") {
            val a = event("demo.item.opened", "x")
            val b = mark("demo.item.opened", "y")
        }
        class BadMark : EventCatalog("demo") { val m = mark("demo.status", "x") }
        class MarkNoDescription : EventCatalog("demo") { val m = mark("demo.item.status", "") }
        class ReservedProp : EventCatalog("demo") { val e = event("demo.item.opened", "x", "kind" to "direct or group") }
        class SixSegments : EventCatalog("demo") { val e = event("demo.a.b.c.d.opened", "x") }
        SixSegments()
        for (make in listOf(::TwoSegments, ::OtherArea, ::Upper, ::NoDescription, ::Twice, ::BlankProp, ::SevenSegments, ::MarkTwice, ::BadMark, ::MarkNoDescription, ::ReservedProp)) {
            assertFailsWith<IllegalArgumentException> { make() }
        }
    }

    @Suppress("DEPRECATION") // the deprecated unmarked forms stay until every caller declares a mark
    @Test
    fun aFlowStepAndAnOptOutNeedTheirReason() {
        assertFailsWith<IllegalArgumentException> { FlowStep(" ") }
        assertFailsWith<IllegalArgumentException> { Untracked("") }
    }
}
