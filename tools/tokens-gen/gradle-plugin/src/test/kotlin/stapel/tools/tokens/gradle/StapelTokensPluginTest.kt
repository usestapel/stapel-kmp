package stapel.tools.tokens.gradle

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** TestKit: a preset theme becomes a value in the requested package; a failing-contrast theme fails `check`. */
class StapelTokensPluginTest {
    private val repo = File(System.getProperty("stapel.repoRoot"))
    private val dir: File = Files.createTempDirectory("stapel-tokens-plugin").toFile()

    private fun runner(vararg args: String) = GradleRunner.create()
        .withProjectDir(dir)
        .withTestKitDir(File(System.getProperty("stapel.testkitHome")))
        .withPluginClasspath()
        // A test rewrites an input right after a build: file watching may miss it and call the task up to date.
        .withArguments(*args, "--stacktrace", "--no-watch-fs")

    private fun project(themeCase: String) {
        File(dir, "settings.gradle.kts").writeText("rootProject.name = \"consumer\"\n")
        File(dir, "build.gradle.kts").writeText(
            """
            plugins { base; id("io.github.usestapel.tokens") }
            stapelTokens { packageName.set("shop.theme"); objectName.set("AppTokens") }
            """.trimIndent(),
        )
        File(repo, "tokens-source/conformance/cases/$themeCase.theme.json").copyTo(File(dir, "stapel.theme.json"))
    }

    @Test
    fun `a preset theme generates the app value and passes the check`() {
        project("preset-ocean")
        runner("generateStapelTokens", "check").build()
        val f = File(dir, "build/generated/stapelTokens/shop/theme/AppTokens.kt")
        assertTrue(f.isFile)
        assertContains(f.readText(), "internal val AppTokens: StapelTokens")
    }

    @Test
    fun `check alone on a fresh checkout generates first and passes`() {
        // No build/ yet (a CI checkout): the check must not call never-generated tokens stale.
        project("preset-ocean")
        val r = runner("checkStapelTokens").build()
        assertContains(r.output, ":generateStapelTokens")
        assertTrue(File(dir, "build/generated/stapelTokens/shop/theme/AppTokens.kt").isFile)
    }

    private val generated get() = File(dir, "build/generated/stapelTokens/shop/theme/AppTokens.kt")

    /** A project with no theme file of its own, [theme] being the `stapelTokens { }` line that names one. */
    private fun bare(theme: String) {
        listOf("build", ".gradle").forEach { File(dir, it).deleteRecursively() }
        File(dir, "settings.gradle.kts").writeText("rootProject.name = \"consumer\"\n")
        File(repo, "tokens-source/conformance/cases/preset-ocean.theme.json").copyTo(File(dir, "source.json"), overwrite = true)
        File(dir, "build.gradle.kts").writeText(
            """
            import org.gradle.api.DefaultTask
            import org.gradle.api.file.RegularFileProperty
            import org.gradle.api.tasks.*

            plugins { base; id("io.github.usestapel.tokens") }
            abstract class WriteTheme : DefaultTask() {
                @get:InputFile abstract val source: RegularFileProperty
                @get:OutputFile abstract val themeFile: RegularFileProperty
                @TaskAction fun run() { source.get().asFile.copyTo(themeFile.get().asFile, overwrite = true) }
            }
            val writeTheme = tasks.register<WriteTheme>("writeTheme") {
                source.set(layout.projectDirectory.file("source.json"))
                themeFile.set(layout.buildDirectory.file("theme/app.theme.json"))
            }
            stapelTokens { packageName.set("shop.theme"); objectName.set("AppTokens") }
            $theme
            """.trimIndent(),
        )
    }

    /** What the theme every case below names generates, and what an app that names none gets. */
    private fun expectedAndDefault(): Pair<String, String> {
        bare("stapelTokens { theme.set(layout.projectDirectory.file(\"source.json\")) }")
        runner("generateStapelTokens").build()
        val ocean = generated.readText()
        bare("")
        runner("generateStapelTokens", "checkStapelTokens").build()
        val default = generated.readText()
        assertNotEquals(ocean, default)
        return ocean to default
    }

    /** The first build of a clean project whose theme [theme] names and `writeTheme` produces. */
    private fun firstBuildUsesTheTheme(theme: String, cache: String) {
        val (ocean, _) = expectedAndDefault()
        bare(theme)
        val r = runner("generateStapelTokens", cache).build()
        assertContains(r.output, ":writeTheme")
        assertEquals(ocean, generated.readText())
    }

    private val byOutput = "stapelTokens { theme.set(writeTheme.flatMap { it.themeFile }) }"

    /** Named by path, the producing task wired by the app. */
    private val byPath = "stapelTokens { theme.set(layout.buildDirectory.file(\"theme/app.theme.json\")) }\n" +
        "tasks.named(\"generateStapelTokens\") { dependsOn(writeTheme) }"

    @Test
    fun `the first build uses a theme named by the output of the task that writes it`() =
        firstBuildUsesTheTheme(byOutput, "--no-configuration-cache")

    @Test
    fun `the first build uses a theme named by its task's output with the configuration cache`() =
        firstBuildUsesTheTheme(byOutput, "--configuration-cache")

    @Test
    fun `the first build uses a generated theme named by path`() =
        firstBuildUsesTheTheme(byPath, "--no-configuration-cache")

    @Test
    fun `the first build uses a generated theme named by path with the configuration cache`() =
        firstBuildUsesTheTheme(byPath, "--configuration-cache")

    @Test
    fun `the check runs after the task that writes the theme`() {
        bare(byOutput)
        assertContains(runner("checkStapelTokens").build().output, ":writeTheme")
    }

    @Test
    fun `a named theme that does not exist fails and generates nothing`() {
        for (name in listOf("missing.theme.json", "stapel.theme.json")) {
            bare("stapelTokens { theme.set(layout.projectDirectory.file(\"$name\")) }")
            val r = runner("generateStapelTokens").buildAndFail()
            assertContains(r.output, "/$name, which does not exist, and a named theme is never replaced")
            assertFalse(generated.isFile, name)
        }
    }

    @Test
    fun `a theme failing contrast fails the check with the problem named`() {
        project("failing-contrast")
        val r = runner("check").buildAndFail()
        assertContains(r.output, "stapel.theme.json is not a valid theme")
    }
}
