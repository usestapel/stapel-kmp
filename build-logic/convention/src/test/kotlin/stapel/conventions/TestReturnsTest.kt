package stapel.conventions

import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class TestReturnsTest {
    private fun hits(vararg files: Pair<String, String>) =
        testReturnFindings(files.toMap()).flatMap { (path, found) -> found.map { "$path:${it.line}" } }

    private fun lines(code: String) = testReturnFindings(mapOf("A.kt" to code)).values.flatten().map { it.line }

    @Test
    fun `a dropped run is found`() {
        listOf(
            "@Test fun a() { runTest { f() } }",
            "@Test fun a() { runComposeUiTest { f() } }",
            "@Test fun a() { for (x in xs) runTest { f(x) } }",
            "@Test fun a() { runSkikoComposeUiTest(size = Size(1f, 1f)) { f() } }",
            "@Test fun a() { TestScope().runTest { f() } }",
            "@Test fun a(): Unit = runTest { f() }",
            "@Test fun a() = xs.forEach { runTest { f(it) } }",
            "@Test fun a() = runTest { runTest { f() } }",
            "@Test fun a() = server.use { runTest { f() } }",
            "@Test fun a() = with(x) { runTest { f() } }",
            "@Test fun a(): TestResult { val r = runTest { f() }; return r }",
            "@Test fun a() { TestScope(D()).runTest { f() }; return }",
            "@Test fun a() = f(runTest { g() })",
            "@Test fun `a name`() { kotlinx.coroutines.test.runTest { f() } }",
        ).forEach { assertEquals(listOf(1), lines(it), it) }
    }

    @Test
    fun `a returned run passes`() {
        listOf(
            "@Test fun a() = runTest { f() }",
            "@Test fun a(): TestResult = runTest(timeout = 3.seconds) { f() }",
            "@Test fun a() =\n    runComposeUiTest { f() }\n\n@Test fun b() { f() }",
            "@Test fun a() = kotlinx.coroutines.test.runTest { for (x in xs) f(x) }",
            "@Test fun a(): TestResult { val x = f(); return runTest { g(x) } }",
            "@Test fun a() = scope.runTest { f() }",
            "@Test fun a() = TestScope(d).runTest { f() }",
            "@Test fun a() = TestScope(StandardTestDispatcher(s(1))).runTest { f() }",
            "@Test fun a() = TestScope(StandardTestDispatcher())\n    .runTest { f() }",
            "@Test fun a(): TestResult { return TestScope(StandardTestDispatcher())\n    .runTest { f() } }",
            "// fun a() { runTest { } }\nval s = \"fun a() { runTest { } }\"",
            "@Test fun a() { f() }",
        ).forEach { assertEquals(emptyList(), lines(it), it) }
    }

    @Test
    fun `helpers are followed`() {
        assertEquals(listOf(1), lines("fun each(t: T) { for (x in xs) runTest { t(x) } }\n@Test fun a() = each { f() }"))
        val returning = "private fun rig(b: B) = runTest { b() }\n"
        assertEquals(emptyList(), lines(returning + "@Test fun a() = rig { f() }"))
        assertEquals(listOf(2), lines(returning + "@Test fun a() { rig { f() } }"))
        assertEquals(listOf(3), lines(returning + "fun outer(b: B) = rig(b)\n@Test fun a() { outer { f() } }"))
    }

    @Test
    fun `helpers of the companion and calls on this are followed`() {
        val companion = "class A {\n%s\ncompanion object {\nprivate fun rig(b: B) = runTest { b() }\n}\n}\nclass C {\n@Test fun c() { rig { f() } }\n}"
        val member = "class A {\n%s\nprivate fun rig(b: B) = runTest { b() }\n}"
        assertEquals(listOf(2), lines(companion.format("@Test fun a() { rig { f() } }")))
        assertEquals(emptyList(), lines(companion.format("@Test fun a() = rig { f() }")))
        assertEquals(listOf(2), lines(member.format("@Test fun a() { this.rig { f() } }")))
        assertEquals(listOf(2), lines(member.format("@Test fun a() { this@A.rig { f() } }")))
        assertEquals(emptyList(), lines(member.format("@Test fun a() = this.rig { f() }")))
    }

    @Test
    fun `a helper is found in its package and by import, and is private to its file`() {
        val helper = "H.kt" to "package p\nfun rig(b: B) = runTest { b() }"
        val drop = "@Test fun a() { rig { f() } }"
        assertEquals(listOf("A.kt:2"), hits(helper, "A.kt" to "package p\n$drop"))
        assertEquals(listOf("A.kt:3"), hits(helper, "A.kt" to "package q\nimport p.rig\n$drop"))
        assertEquals(emptyList(), hits(helper, "A.kt" to "package q\n$drop"))
        assertEquals(emptyList(), hits("H.kt" to helper.second.replace("fun rig", "private fun rig"), "A.kt" to "package p\n$drop"))
    }

    @Test
    fun `the same name elsewhere is another function`() {
        val runs = "class A {\n    private fun rig(b: B) = runTest { b() }\n    @Test fun a() = rig { f() }\n}\n"
        assertEquals(emptyList(), lines(runs + "class C {\n    private fun rig(b: B) { b() }\n    @Test fun a() { rig { f() } }\n}"))
        assertEquals(emptyList(), lines(runs + "class C {\n    @Test fun a() { rig { f() } }\n}"))
        assertEquals(emptyList(), lines("fun close() = runTest { }\n@Test fun a() = runTest { r.close(); r.close() }"))
    }

    @Test
    fun `a test named like the suspend function it calls is told apart by the arguments`() {
        val shared = "S.kt" to "package p\nsuspend fun lost(b: B) { b() }"
        assertEquals(emptyList(), hits(shared, "A.kt" to "package p\nclass A {\n@Test fun lost() = runTest { lost { f() } }\n}"))
        assertEquals(listOf("A.kt:4"), hits("A.kt" to "package p\nclass A {\nfun lost() = runTest { }\n@Test fun a() { lost() }\n}"))
    }

    @Test
    fun `the finding names the function and what is wrong`() {
        val finding = testReturnFindings(mapOf("A.kt" to "@Test fun a() { runTest { } }")).getValue("A.kt").single()
        assertEquals("G-T2", finding.rule)
        assertContains(finding.what, "a drops the run it starts")
    }
}
