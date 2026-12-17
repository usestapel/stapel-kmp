package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals

class StapelRawTestTagTest {
    private val rule get() = StapelRawTestTag(config())

    @Test
    fun `reports a raw testTag call and the semantics property form`() {
        val findings = rule.lintAt(
            """
            fun s() {
                Box(Modifier.testTag("cart.total"))
                Box(Modifier.padding(4.dp).testTag(tag))
                Box(Modifier.semantics { contentDescription = label; testTag = "cart.row" })
                Box(Modifier.clearAndSetSemantics { testTag = id })
            }
            """,
        )
        assertEquals(listOf("testTag(", "testTag(", "semantics { testTag = }", "semantics { testTag = }"), subjects(findings))
    }

    @Test
    fun `the seam, a spec's named argument and a local assignment pass`() {
        val findings = rule.lintAt(
            """
            fun s() {
                Box(Modifier.stapelTestTag("cart.total"))
                Box(Modifier.stapelTestTag(ChatTestTags.ROW, id))
                StapelButton("Go", onClick, testTag = "shop.go", event = ShopEvents.Go)
                ButtonSpec("Go", onClick, testTag = tag, event = ShopEvents.Go)
                var testTag = "x"
                run { testTag = "y" }
            }
            """,
        )
        assertEquals(emptyList(), subjects(findings))
    }

    @Test
    fun `tests are exempt and a project exempts the seam's file`() {
        val code = "fun s() { Box(Modifier.testTag(\"t\")) }"
        assertEquals(emptyList(), rule.lintAt(code, "/repo/bricks/chat/ui/src/commonTest/kotlin/stapel/chat/ui/ScreenTest.kt"))
        val seam = "/repo/substrate/stapel-ui/src/commonMain/kotlin/stapel/ui/TestTags.kt"
        assertEquals(1, rule.lintAt(code, seam).size)
        val overlay = StapelRawTestTag(config("extraExemptPaths" to listOf("**/substrate/stapel-ui/src/commonMain/kotlin/stapel/ui/TestTags.kt")))
        assertEquals(emptyList(), overlay.lintAt(code, seam))
    }
}
