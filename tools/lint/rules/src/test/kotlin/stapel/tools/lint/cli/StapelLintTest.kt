package stapel.tools.lint.cli

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The runner end to end: detekt in-process loads the rule set and its configuration, then the ratchet. */
class StapelLintTest {
    private fun module(): File = createTempDirectory("stapel-lint").toFile().also { dir ->
        File(dir, "src/commonMain/kotlin/a").mkdirs()
        File(dir, "src/commonMain/kotlin/a/Screen.kt").writeText(
            "package a\n\nval brand = Color(0xFF112233)\n",
        )
    }

    private fun run(dir: File, vararg extra: String): Pair<Int, String> {
        val out = StringBuilder()
        val err = StringBuilder()
        val args = listOf(
            "--module-dir", dir.path, "--input", File(dir, "src/commonMain/kotlin").path,
            "--baseline", File(dir, "lint-baseline.txt").path, "--report", File(dir, "build/findings.txt").path,
        ) + extra
        val code = StapelLint.run(args, out, err)
        return code to (out.toString() + err.toString())
    }

    @Test
    fun `a new finding fails naming rule and file, the baseline holds it, a fix makes it stale`() {
        val dir = module()
        val (red, text) = run(dir)
        assertEquals(1, red, text)
        assertTrue("[StapelRawColor]" in text && "Screen.kt:3" in text, text)

        assertEquals(0, run(dir, "--update-baseline").first)
        assertTrue("StapelRawColor\tsrc/commonMain/kotlin/a/Screen.kt\t1\tColor(0xFF112233)" in File(dir, "lint-baseline.txt").readText())
        assertEquals(0, run(dir).first)

        File(dir, "src/commonMain/kotlin/a/Screen.kt").writeText("package a\n\nval brand = colors.accent\n")
        val (stale, staleText) = run(dir)
        assertEquals(1, stale, staleText)
        assertTrue("no longer occur" in staleText, staleText)
    }

    @Test
    fun `an overlay exempts a path`() {
        val dir = module()
        val overlay = File(dir, "overlay.yml").apply {
            writeText("stapel:\n  StapelRawColor:\n    extraExemptPaths:\n      - '**/kotlin/a/**'\n")
        }
        val (code, text) = run(dir, "--config", overlay.path)
        assertEquals(0, code, text)
    }
}
