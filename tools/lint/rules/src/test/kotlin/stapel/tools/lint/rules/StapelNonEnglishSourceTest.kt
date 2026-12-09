package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals

class StapelNonEnglishSourceTest {
    private val rule get() = StapelNonEnglishSource(config())

    @Test
    fun `reports non-Latin letters in comments and identifiers, tests included`() {
        val findings = rule.lintAt(
            """
            // Отправка сообщения
            /** 呼叫 summary. */
            fun `проверка входа`() = Unit
            val счёт = 1
            """,
            "/repo/substrate/x/src/commonTest/kotlin/A.kt",
        )
        assertEquals(listOf("Отправка", "сообщения", "呼叫", "проверка входа", "счёт"), subjects(findings))
    }

    @Test
    fun `string literals, symbols and English loanwords pass`() {
        val findings = rule.lintAt(
            """
            // width × height → 4 dp, ≥ 2 · n; the façade's Bézier curve, a café résumé
            val label = "Отправить"
            val ok = "café"
            """,
        )
        assertEquals(emptyList(), findings)
    }
}
