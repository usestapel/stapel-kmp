package stapel.runtime

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EventsTest {
    @BeforeTest
    fun strict() {
        CanonViolations.strict = true
    }

    @AfterTest
    fun lenient() {
        CanonViolations.strict = false
        CanonViolations.clear()
    }

    private object Demo : EventCatalog("demo") {
        val Opened = event("demo.item.opened", "An item was opened", "id" to Prop.id("The item id"), "checked" to Prop.boolean("The new state"))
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
        assertEquals(mapOf("id" to "The item id", "checked" to "The new state"), Demo.Opened.props)
        assertEquals(PropType.Boolean, Demo.Opened.propSpecs.getValue("checked").type)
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
        class BlankProp : EventCatalog("demo") { val e = event("demo.item.opened", "x", "id" to Prop.id("")) }
        class SevenSegments : EventCatalog("demo") { val e = event("demo.a.b.c.d.e.opened", "x") }
        class MarkTwice : EventCatalog("demo") {
            val a = event("demo.item.opened", "x")
            val b = mark("demo.item.opened", "y")
        }
        class BadMark : EventCatalog("demo") { val m = mark("demo.status", "x") }
        class MarkNoDescription : EventCatalog("demo") { val m = mark("demo.item.status", "") }
        class ReservedProp : EventCatalog("demo") { val e = event("demo.item.opened", "x", "kind" to Prop.oneOf("direct or group", "direct", "group")) }
        class BadOption : EventCatalog("demo") { val e = event("demo.item.opened", "x", "via" to Prop.oneOf("how", "a b")) }
        class NoOption : EventCatalog("demo") { val e = event("demo.item.opened", "x", "via" to Prop.oneOf("how")) }
        @Suppress("DEPRECATION_ERROR") // the refused free-text form, on purpose (an error to call)
        class FreeText : EventCatalog("demo") { val e = event("demo.item.opened", "x", "query" to "What was typed") }
        class SixSegments : EventCatalog("demo") { val e = event("demo.a.b.c.d.opened", "x") }
        SixSegments()
        for (make in listOf(::TwoSegments, ::OtherArea, ::Upper, ::NoDescription, ::Twice, ::BlankProp, ::SevenSegments, ::MarkTwice, ::BadMark, ::MarkNoDescription, ::ReservedProp, ::BadOption, ::NoOption, ::FreeText)) {
            assertFailsWith<IllegalArgumentException> { make() }
        }
    }

    @Suppress("DEPRECATION") // the deprecated unmarked forms stay until every caller declares a mark
    @Test
    fun aFlowStepAndAnOptOutNeedTheirReason() {
        assertFailsWith<IllegalArgumentException> { FlowStep(" ") }
        assertFailsWith<IllegalArgumentException> { Untracked("") }
    }

    @Test
    fun outsideATestKitABadDeclarationIsReportedAndTheEventKept() {
        CanonViolations.strict = false
        val logger = Lines()
        val previous = CanonViolations.logger
        CanonViolations.logger = logger
        try {
            class Reserved : EventCatalog("demo") {
                val e = event("demo.item.opened", "x", "kind" to Prop.oneOf("k", "direct"), "via" to Prop.oneOf("how", "menu"))
            }
            val catalog = Reserved()
            assertEquals(setOf("via"), catalog.e.props.keys, "the reserved prop is dropped, the rest kept")
            assertEquals(1, logger.lines.size, "${logger.lines}")
            assertTrue(logger.lines.single().startsWith("ERROR stapel.canon stapel.canon demo.item.opened: the prop \"kind\" is reserved"), logger.lines.single())
            Reserved()
            assertEquals(1, logger.lines.size, "a repeat is not logged again")
            val r = Recorder()
            r.track(catalog.e.with("via" to "menu", "kind" to "x", "extra" to "1"), kind = InteractionKind.Click)
            r.track(catalog.e.with("via" to "free text here"))
            assertEquals(listOf("demo.item.opened" to mapOf("via" to "menu", "kind" to "click"), "demo.item.opened" to emptyMap()), r.calls)
            assertTrue(logger.lines.none { "free text here" in it }, "a report never carries a value: ${logger.lines}")
            val keyed = catalog.e.at("session id 42")
            assertEquals("demo.item.opened#${stableKey("session id 42")}", keyed.id)
            assertTrue(logger.lines.none { "session id 42" in it }, "a report never carries a key: ${logger.lines}")
        } finally {
            CanonViolations.logger = previous
        }
    }

    @Test
    fun pastTheCapReportsAreCountedAndOneSuppressionLineIsLogged() {
        CanonViolations.strict = false
        CanonViolations.clear()
        val logger = Lines()
        val previous = CanonViolations.logger
        CanonViolations.logger = logger
        try {
            repeat(200) { CanonViolations.report("demo.item.opened", "violation $it") }
            assertEquals(200, logger.lines.size)
            assertEquals(200, CanonViolations.reported.size)
            repeat(1_000) { CanonViolations.report("demo.item.opened", "late violation $it") }
            CanonViolations.report("demo.item.opened", "violation 7")
            assertEquals(201, logger.lines.size, "one line for everything past the cap: ${logger.lines.drop(200)}")
            assertTrue(logger.lines.last().contains("further violations suppressed"), logger.lines.last())
            assertEquals(1_000, CanonViolations.suppressed, "counted silently (a repeat of a kept line is not)")
            assertEquals(200, CanonViolations.reported.size)
            CanonViolations.clear()
            assertEquals(0, CanonViolations.suppressed)
        } finally {
            CanonViolations.logger = previous
        }
    }

    @Test
    fun underATestKitAValueOutsideItsSetThrows() {
        assertFailsWith<IllegalArgumentException> { Recorder().track(Demo.Opened.with("checked" to "maybe")) }
        assertFailsWith<IllegalArgumentException> { Recorder().track(Demo.Opened.with("name" to "x")) }
        assertFailsWith<IllegalArgumentException> { Recorder().track(Demo.Opened.with("id" to "a b")) }
    }

    @Test
    fun propTypesAcceptOnlyTheirSet() {
        assertTrue(Prop.number("n").accepts("1.5") && Prop.number("n").accepts("-3") && !Prop.number("n").accepts("1e9") && !Prop.number("n").accepts("NaN"))
        val dotted = Prop.qualifiedId("d")
        for (ok in listOf("chat.list", "profiles.settings", "more", "a_b-c.d2", "x".repeat(64))) assertTrue(dotted.accepts(ok), ok)
        for (refused in listOf(
            "chat list", "Chat.List", "https:example.com:8080", "john@example.com", "10.0.0.1", "12:30", "1st.place",
            ".chat", "chat.", "chat..list", "", "x".repeat(65),
        )) assertTrue(!dotted.accepts(refused), refused)
        assertTrue(Prop.id("i").accepts("ord_42-B") && !Prop.id("i").accepts("a.b"))
        assertTrue(Prop.id("i").accepts("79991234567"), "an id's shape does not tell a phone number (documented)")
        val language = Prop.languageTag("l")
        for (ok in listOf("en", "pt-BR", "zh-Hant-TW", "sr-Latn-RS", "fil")) assertTrue(language.accepts(ok), ok)
        for (refused in listOf(
            "device", "79991234567", "en_US", "e", "en-", "-en", "en--US", "ada@example.com", "pt BR",
            "en-" + "a".repeat(9), "en-abcdefgh-abcdefgh-abcdefgh-abcdef",
        )) assertTrue(!language.accepts(refused), refused)
        assertTrue(Prop.oneOf("o", "1", "1.5").accepts("1.5") && !Prop.oneOf("o", "1").accepts("2"))
    }

    @Test
    fun aStableKeyIsKeyShapedAndTheSameOnEveryPlatform() {
        assertEquals("cbf29ce484222325", stableKey(""))
        assertEquals("af63dc4c8601ec8c", stableKey("a"))
        assertTrue(isInstanceKey(stableKey("m:42#1")))
    }

    @Test
    fun aLowEntropyInputToAStableKeyIsAContractBreak() {
        val lowEntropy = listOf("42", "0001234", "+7 (999) 123-45-67", "8-800-555-35-35", "ada@example.com")
        CanonViolations.strict = true
        try {
            for (raw in lowEntropy) assertFailsWith<IllegalArgumentException>(raw) { stableKey(raw) }
            for (ok in listOf("", "a", "sess_9f3c2a7e-41b0-4c55-9d0e-7a1f6b2c8e10", "m:42#1", "2026-12-17T10:00")) stableKey(ok)
        } finally {
            CanonViolations.strict = false
        }
        val logger = Lines()
        val previous = CanonViolations.logger
        CanonViolations.logger = logger
        CanonViolations.clear()
        try {
            assertEquals(stableKey("x"), fnv1a64("x"))
            val key = stableKey("+7 (999) 123-45-67")
            assertTrue(isInstanceKey(key), "an app still gets a key")
            assertEquals(1, logger.lines.size, "${logger.lines}")
            assertTrue("a phone number" in logger.lines.single() && "999" !in logger.lines.single(), logger.lines.single())
        } finally {
            CanonViolations.logger = previous
        }
    }

    private class Lines : StapelLogger {
        val lines = mutableListOf<String>()
        override fun isEnabled(level: LogLevel, tag: String): Boolean = true
        override fun log(level: LogLevel, tag: String, message: String, error: Throwable?, fields: Map<String, String>) {
            lines += "${level.name.uppercase()} $tag $message"
        }
    }
}
