package stapel.tools.web.gradle

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import stapel.tools.web.gradle.pwa.installStapelPwa
import java.io.File

/** Environment variable naming the Chrome / Chromium binary the browser tests launch headless. */
public const val CHROME_BIN: String = "CHROME_BIN"

/**
 * `io.github.usestapel.web`: what an app's Kotlin/Wasm web build gets from Stapel.
 *
 * Every browser test task (`wasmJsBrowserTest`, `jsBrowserTest`) of the project fails before it starts when
 * [CHROME_BIN] is unset or does not name an executable, with the sentence the library conventions give.
 * Without it Karma cannot start a browser and Gradle reports "did not discover any tests", which reads as a
 * test problem instead of a missing browser.
 *
 * `stapelPwa { enabled = true; name = "…" }` makes the production distribution an installable web app
 * ([stapel.tools.web.gradle.pwa.StapelPwaExtension]).
 */
public class StapelWebPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.installStapelPwa()
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") { project.requireChromeForBrowserTests() }
    }
}

/** What is wrong with [bin] as the browser of a test run, or null when it names an executable file. */
internal fun chromeProblem(bin: String?, isExecutable: (String) -> Boolean = { File(it).canExecute() }): String? = when {
    bin.isNullOrBlank() -> "$CHROME_BIN is not set"
    !isExecutable(bin) -> "$CHROME_BIN=$bin is not an executable file"
    else -> null
}

/** The failure for the test task at [taskPath] whose browser has [problem]. */
internal fun chromeFailure(taskPath: String, problem: String): String =
    "$taskPath runs the wasmJs tests in a headless Chrome and $problem. Install one " +
        "(`npx playwright install chromium-headless-shell`, or any Chrome/Chromium 119+) and export " +
        "$CHROME_BIN=<path to its binary>. The browser is always started headless with its own profile."

private fun Project.requireChromeForBrowserTests() {
    val chrome = providers.environmentVariable(CHROME_BIN)
    tasks.withType(KotlinJsTest::class.java).matching { it.name.endsWith("BrowserTest") }.configureEach { task ->
        val label = task.path
        task.doFirst("requireChrome") {
            chromeProblem(chrome.orNull)?.let { throw GradleException(chromeFailure(label, it)) }
        }
    }
}
