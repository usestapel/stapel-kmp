package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals

class StapelSuppressionReasonTest {
    private val rule get() = StapelSuppressionReason(config())

    @Test
    fun `reports a Stapel suppression without a reason`() {
        val findings = rule.lintAt(
            """
            @Suppress("StapelRawColor")
            val a = 1

            @Suppress("UNUSED", "StapelHardcodedText")
            fun f() = Unit
            """,
        )
        assertEquals(listOf("@Suppress(StapelRawColor)", "@Suppress(StapelHardcodedText)"), subjects(findings))
    }

    @Test
    fun `a reason on the line or above, or a non-Stapel suppression, passes`() {
        val findings = rule.lintAt(
            """
            @Suppress("StapelRawColor") // the brand mark's own colour, fixed by the brand book
            val a = 1

            // The swipe only reveals actions; each action tap is tracked.
            @Suppress("StapelUntrackedInteraction")
            fun f() = Unit

            @Suppress("UNUSED")
            fun g() = Unit
            """,
        )
        assertEquals(emptyList(), findings)
    }
}
