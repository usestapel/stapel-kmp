package stapel.tools.web.gradle

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The browser-test guard on a real Kotlin multiplatform project with a wasmJs browser target: the plugin
 * puts its check first on `wasmJsBrowserTest`, and running that check without a Chrome fails with the fix
 * named (the fixture executes the task's first action, so no compilation or Node download is needed).
 */
class StapelWebPluginTest {
    private val dir: File = Files.createTempDirectory("stapel-web").toFile()

    private fun project() {
        File(dir, "settings.gradle.kts").writeText("rootProject.name = \"app\"\n")
        File(dir, "gradle.properties").writeText("kotlin.native.ignoreDisabledTargets=true\n")
        File(dir, "build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
                id("io.github.usestapel.web")
            }
            kotlin {
                @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
                wasmJs { browser() }
            }
            tasks.register("probe") {
                notCompatibleWithConfigurationCache("reads another task's actions")
                doLast {
                    val test = tasks.getByName("wasmJsBrowserTest")
                    try {
                        test.actions.first().execute(test)
                        println("guard: passed")
                    } catch (e: GradleException) {
                        println("guard: " + e.message)
                    }
                }
            }
            """.trimIndent(),
        )
    }

    private fun run(env: Map<String, String>): String = GradleRunner.create()
        .withProjectDir(dir)
        .withTestKitDir(File(System.getProperty("stapel.testkitHome")))
        .withPluginClasspath()
        .withEnvironment(env + mapOf("PATH" to System.getenv("PATH").orEmpty(), "HOME" to System.getProperty("user.home")))
        .withArguments("probe", "--stacktrace")
        .build().output

    @Test
    fun `a missing or broken CHROME_BIN fails the browser test with the fix, an executable passes`() {
        project()
        val unset = run(emptyMap())
        assertContains(unset, "guard: :wasmJsBrowserTest runs the wasmJs tests in a headless Chrome and CHROME_BIN is not set")
        assertContains(unset, "npx playwright install chromium-headless-shell")

        val broken = run(mapOf("CHROME_BIN" to File(dir, "no-such-chrome").path))
        assertContains(broken, "CHROME_BIN=${File(dir, "no-such-chrome").path} is not an executable file")

        val fake = File(dir, "chrome").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        assertContains(run(mapOf("CHROME_BIN" to fake.path)), "guard: passed")
    }

    @Test
    fun `the problem sentence`() {
        assertEquals("CHROME_BIN is not set", chromeProblem(null) { true })
        assertEquals("CHROME_BIN is not set", chromeProblem(" ") { true })
        assertEquals("CHROME_BIN=/x is not an executable file", chromeProblem("/x") { false })
        assertNull(chromeProblem("/x") { true })
    }
}
