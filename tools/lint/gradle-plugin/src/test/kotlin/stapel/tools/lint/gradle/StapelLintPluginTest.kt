package stapel.tools.lint.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TestKit: an app project gets `stapelLint` in `check`; a finding fails, the baseline holds it, a fix is stale. */
class StapelLintPluginTest {
    private val dir: File = Files.createTempDirectory("stapel-lint-plugin").toFile()
    private val rules = System.getProperty("stapel.lint.rulesClasspath").split(File.pathSeparator).filter { it.isNotBlank() }

    private fun runner(vararg args: String) = GradleRunner.create()
        .withProjectDir(dir)
        .withTestKitDir(File(System.getProperty("stapel.testkitHome")))
        .withPluginClasspath()
        // A test rewrites an input right after a build: file watching may miss it and call the task up to date.
        .withArguments(*args, "--stacktrace", "--no-watch-fs")

    private fun project(source: String) {
        File(dir, "settings.gradle.kts").writeText(
            "rootProject.name = \"app\"\ndependencyResolutionManagement { repositories { mavenCentral() } }\n",
        )
        val files = rules.joinToString(", ") { "\"${it.replace("\\", "\\\\")}\"" }
        File(dir, "build.gradle.kts").writeText(
            """
            plugins { base; id("io.github.usestapel.lint") }
            stapelLint { rulesClasspath.from($files) }
            """.trimIndent(),
        )
        File(dir, "src/commonMain/kotlin/app").mkdirs()
        File(dir, "src/commonMain/kotlin/app/Screen.kt").writeText(source)
    }

    @Test
    fun `a finding fails check naming rule and file, the baseline holds it, a fix makes it stale`() {
        project("package app\n\nfun s() { Text(\"Sign in to continue\") }\n")
        val red = runner("check").buildAndFail()
        assertContains(red.output, "[StapelHardcodedText]")
        assertContains(red.output, "Screen.kt:3")

        runner("stapelLintBaseline").build()
        assertTrue(File(dir, "lint-baseline.txt").readText().contains("StapelHardcodedText\tsrc/commonMain/kotlin/app/Screen.kt\t1\tSign in to continue"))
        assertEquals(TaskOutcome.SUCCESS, runner("check").build().task(":stapelLint")?.outcome)

        File(dir, "src/commonMain/kotlin/app/Screen.kt").writeText("package app\n\nfun s() { Text(strings.signIn) }\n")
        assertContains(runner("check").buildAndFail().output, "no longer occur")
    }
}
