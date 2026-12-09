package stapel.tools.lint.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BaselineTest {
    private fun f(rule: String, file: String, subject: String, line: Int) = Finding(FindingKey(rule, file, subject), line, "`$subject` m")

    @Test
    fun `held findings pass, a new one and a second occurrence fail, a fixed one is stale`() {
        val baseline = mapOf(
            FindingKey("StapelRawColor", "src/A.kt", "Color.Red") to 1,
            FindingKey("StapelRawColor", "src/A.kt", "Color.Blue") to 1,
        )
        val now = listOf(
            f("StapelRawColor", "src/A.kt", "Color.Red", 10),
            f("StapelRawColor", "src/A.kt", "Color.Red", 30),
            f("StapelHardcodedText", "src/B.kt", "Send", 4),
        )
        val v = Baseline.compare(now, baseline)
        assertEquals(listOf(30, 4), v.new.map { it.line })
        assertEquals(mapOf(FindingKey("StapelRawColor", "src/A.kt", "Color.Blue") to 1), v.stale)
    }

    @Test
    fun `render and read round-trip, lines moving do not matter`() {
        val now = listOf(f("R", "src/A.kt", "x y", 3), f("R", "src/A.kt", "x y", 9))
        val file = kotlin.io.path.createTempFile().toFile()
        file.writeText(Baseline.render(now))
        val moved = listOf(f("R", "src/A.kt", "x y", 100), f("R", "src/A.kt", "x y", 200))
        assertTrue(Baseline.compare(moved, Baseline.read(file)).green)
    }

    @Test
    fun `subject is the backticked head`() {
        assertEquals("Color.Red", StapelLint.subjectOf("`Color.Red` is a raw colour"))
    }
}
