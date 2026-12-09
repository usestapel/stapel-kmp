package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StapelRawColorTest {
    private val rule get() = StapelRawColor(config())

    @Test
    fun `reports literal colours in every form`() {
        val findings = rule.lintAt(
            """
            val a = Color(0xFF112233)
            val b = Color(0.1f, 0.2f, 0.3f)
            val c = Color(red = 12, green = 34, blue = 56, alpha = 255)
            val d = Color.Red
            val e = "#A1B2C3"
            val f = Argb(0xFFFFFFFFu)
            val g = Color.hsv(120f, 0.5f, 0.5f)
            """,
        )
        assertEquals(
            listOf("Color(0xFF112233)", "Color(0.1f, 0.2f, 0.3f)", "Color(red = 12, green = 34, blue = 56, alpha = 255)", "Color.Red", "\"#A1B2C3\"", "Argb(0xFFFFFFFFu)", "Color.hsv(120f, 0.5f, 0.5f)"),
            subjects(findings),
        )
    }

    @Test
    fun `leaves roles, conversions and relationships alone`() {
        val findings = rule.lintAt(
            """
            val a = StapelTheme.colors.surface
            val b = Color(value.toInt())
            val c = Color.Transparent
            val d = Color.Unspecified
            val e = "#123"
            val f = "issue #1234567"
            val g = colors.text.copy(alpha = 0.5f)
            """,
        )
        assertEquals(emptyList(), findings)
    }

    @Test
    fun `test sources are exempt, a project overlay adds token modules`() {
        val code = "val a = Color(0xFF112233)"
        assertTrue(rule.lintAt(code, "/repo/substrate/x/src/skikoTest/kotlin/A.kt").isEmpty())
        val overlay = StapelRawColor(config("extraExemptPaths" to listOf("**/substrate/stapel-tokens/**")))
        assertTrue(overlay.lintAt(code, "/repo/substrate/stapel-tokens/src/commonMain/kotlin/T.kt").isEmpty())
        assertEquals(1, overlay.lintAt(code).size)
    }
}
