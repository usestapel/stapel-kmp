package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals

class StapelMixedScriptWordTest {
    private val rule get() = StapelMixedScriptWord(config())

    @Test
    fun `reports a word mixing scripts inside a literal`() {
        // "miттudei": Latin m, i, u, d, e, i with Cyrillic т, т.
        val findings = rule.lintAt("val a = \"open miттudei now\"\nval b = \"dataдата\"")
        assertEquals(listOf("miттudei", "dataдата"), subjects(findings))
    }

    @Test
    fun `one-script words, escapes, templates and short runs pass`() {
        val findings = rule.lintAt(
            """
            val a = "Отправить message"
            val b = "\nУточняющий"
            val c = "${'$'}{name}Привет"
            val d = "[a-zА-Я]"
            """,
        )
        assertEquals(emptyList(), findings)
    }
}
