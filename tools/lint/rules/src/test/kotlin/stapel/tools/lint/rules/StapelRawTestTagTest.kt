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
    fun `an import alias of either Compose testTag is still a raw tag`() {
        val findings = rule.lintAt(
            """
            import androidx.compose.ui.platform.testTag as tag
            import androidx.compose.ui.semantics.testTag as label
            fun s() {
                Box(Modifier.tag("cart.total"))
                Box(Modifier.semantics { label = "cart.row" })
            }
            """,
        )
        assertEquals(listOf("testTag(", "semantics { testTag = }"), subjects(findings))
        // Inversion: the same names without the aliasing imports are someone else's functions.
        val plain = rule.lintAt(
            """
            fun s() {
                Box(Modifier.tag("cart.total"))
                Box(Modifier.semantics { label = "cart.row" })
            }
            """,
        )
        assertEquals(emptyList(), subjects(plain))
    }

    @Test
    fun `SemanticsProperties TestTag is reported wherever it is named`() {
        val findings = rule.lintAt(
            """
            fun s() {
                Box(Modifier.semantics { set(SemanticsProperties.TestTag, "cart.row") })
                val t = config[androidx.compose.ui.semantics.SemanticsProperties.TestTag]
            }
            """,
        )
        assertEquals(listOf("SemanticsProperties.TestTag", "SemanticsProperties.TestTag"), subjects(findings))
        val imported = rule.lintAt(
            """
            import androidx.compose.ui.semantics.SemanticsProperties.TestTag
            fun s() { Box(Modifier.semantics { set(TestTag, "cart.row") }) }
            """,
        )
        assertEquals(listOf("SemanticsProperties.TestTag"), subjects(imported))
        // Inversion: another property of the same object passes.
        assertEquals(emptyList(), subjects(rule.lintAt("fun s() { set(SemanticsProperties.ContentDescription, x) }")))
    }

    @Test
    fun `a receiver-qualified assignment in a semantics block is the property form`() {
        val findings = rule.lintAt(
            """
            fun s() {
                Box(Modifier.semantics { this.testTag = "cart.row" })
                Box(Modifier.semantics { this@semantics.testTag = id })
            }
            """,
        )
        assertEquals(listOf("semantics { testTag = }", "semantics { testTag = }"), subjects(findings))
        // Inversion: a qualified assignment outside any semantics scope passes.
        assertEquals(emptyList(), subjects(rule.lintAt("fun s() { run { this.testTag = \"x\" } }")))
    }

    @Test
    fun `a semantics receiver lambda held in a variable is reported at the assignment`() {
        val findings = rule.lintAt(
            """
            val tagIt: SemanticsPropertyReceiver.() -> Unit = { testTag = "cart.row" }
            fun SemanticsPropertyReceiver.tagged() { testTag = "cart.total" }
            fun s() { Box(Modifier.semantics(properties = tagIt)) }
            """,
        )
        assertEquals(listOf("semantics { testTag = }", "semantics { testTag = }"), subjects(findings))
        // Inversion: the same lambda typed with another receiver passes.
        assertEquals(emptyList(), subjects(rule.lintAt("val tagIt: Holder.() -> Unit = { testTag = \"cart.row\" }")))
    }

    @Test
    fun `tests are exempt and a project exempts the seam's file`() {
        val code = "fun s() { Box(Modifier.testTag(\"t\")) }"
        assertEquals(emptyList(), rule.lintAt(code, "/repo/bricks/chat/ui/src/commonTest/kotlin/stapel/chat/ui/ScreenTest.kt"))
        assertEquals(emptyList(), rule.lintAt(code, "/repo/bricks/chat/ui/src/testFixtures/kotlin/stapel/chat/ui/Fixtures.kt"))
        assertEquals(1, rule.lintAt(code, "/repo/bricks/chat/ui/src/main/kotlin/stapel/chat/ui/Fixtures.kt").size)
        val seam = "/repo/substrate/stapel-ui/src/commonMain/kotlin/stapel/ui/TestTags.kt"
        assertEquals(1, rule.lintAt(code, seam).size)
        val overlay = StapelRawTestTag(config("extraExemptPaths" to listOf("**/substrate/stapel-ui/src/commonMain/kotlin/stapel/ui/TestTags.kt")))
        assertEquals(emptyList(), overlay.lintAt(code, seam))
    }
}
