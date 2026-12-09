package stapel.conventions

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * `scripts/verify-artifacts.sh` against a staging repository of each artifact kind (KMP library,
 * BOM, version catalog, Gradle plugin, plugin marker, the lint rule set): a complete repository passes, and a missing
 * expected file of every kind fails the script and is named.
 */
class VerifyArtifactsScriptTest {
    private val root = File(System.getProperty("stapel.repoRoot"))
    private val props = File(root, "gradle.properties").readLines()
    private val group = props.first { it.startsWith("stapel.group=") }.substringAfter("=")
    private val version = props.first { it.startsWith("VERSION_NAME=") }.substringAfter("=")
    private val pom = """
        <project><name>n</name><description>d</description><url>u</url><licenses></licenses><developers></developers><scm></scm></project>
    """.trimIndent()

    @TempDir
    lateinit var repo: File

    private val g get() = File(repo, group.replace('.', '/'))

    private fun put(path: String, text: String = "x"): String {
        File(g, path).apply { parentFile.mkdirs(); writeText(text) }
        return path
    }

    /** The files of one complete repository, by kind; returns the path of each kind's code/data file. */
    private fun complete(): Map<String, String> {
        val v = version
        put("stapel-lib/$v/stapel-lib-$v.pom", pom)
        put("stapel-lib/$v/stapel-lib-$v.module")
        put("stapel-lib/$v/stapel-lib-$v-sources.jar")
        put("stapel-lib/$v/stapel-lib-$v-javadoc.jar")
        put("stapel-lib-jvm/$v/stapel-lib-jvm-$v.jar")
        put("stapel-lib-android/$v/stapel-lib-android-$v.aar")
        put("stapel-lib-iosarm64/$v/stapel-lib-iosarm64-$v.klib")
        val klib = put("stapel-lib-iossimulatorarm64/$v/stapel-lib-iossimulatorarm64-$v.klib")
        val wasm = put("stapel-lib-wasm-js/$v/stapel-lib-wasm-js-$v.klib")
        val bom = put("stapel-bom/$v/stapel-bom-$v.pom", pom)
        put("stapel-catalog/$v/stapel-catalog-$v.pom", pom)
        put("stapel-catalog/$v/stapel-catalog-$v.module")
        val toml = put("stapel-catalog/$v/stapel-catalog-$v.toml")
        put("stapel-demo-gradle-plugin/$v/stapel-demo-gradle-plugin-$v.pom", pom)
        put("stapel-demo-gradle-plugin/$v/stapel-demo-gradle-plugin-$v.module")
        put("stapel-demo-gradle-plugin/$v/stapel-demo-gradle-plugin-$v-sources.jar")
        put("stapel-demo-gradle-plugin/$v/stapel-demo-gradle-plugin-$v-javadoc.jar")
        val jar = put("stapel-demo-gradle-plugin/$v/stapel-demo-gradle-plugin-$v.jar")
        val marker = "$group.demo.gradle.plugin"
        val markerPom = put("demo/$marker/$v/$marker-$v.pom", pom)
        put("stapel-lint-rules/$v/stapel-lint-rules-$v.pom", pom)
        put("stapel-lint-rules/$v/stapel-lint-rules-$v.module")
        put("stapel-lint-rules/$v/stapel-lint-rules-$v-sources.jar")
        put("stapel-lint-rules/$v/stapel-lint-rules-$v-javadoc.jar")
        val rules = put("stapel-lint-rules/$v/stapel-lint-rules-$v.jar")
        return mapOf(
            "klib" to klib, "wasm" to wasm, "bom" to bom, "toml" to toml, "jar" to jar, "marker" to markerPom, "rules" to rules,
        )
    }

    private fun run(): Pair<Int, String> {
        val p = ProcessBuilder("sh", File(root, "scripts/verify-artifacts.sh").path, repo.path)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor(60, TimeUnit.SECONDS))
        return p.exitValue() to out
    }

    @Test
    fun `a complete repository of every kind passes`() {
        complete()
        val (code, out) = run()
        assertEquals(0, code, out)
        assertTrue("verify-artifacts: ok" in out, out)
    }

    @Test
    fun `a missing file of each kind fails and is named`() {
        for (kind in listOf("klib", "wasm", "bom", "toml", "jar", "marker", "rules")) {
            repo.listFiles()!!.forEach { it.deleteRecursively() }
            val path = complete().getValue(kind)
            File(g, path).delete()
            val (code, out) = run()
            assertNotEquals(0, code, "$kind: $out")
            assertTrue("MISSING" in out && path.substringAfterLast('/') in out, "$kind: $out")
        }
    }

    @Test
    fun `a module opted out of wasmJs needs no wasm klib and may not publish one`() {
        val v = version
        val optedOut = "stapel-cache-room"
        complete()
        put("$optedOut/$v/$optedOut-$v.pom", pom)
        for (suffix in listOf("", "-sources", "-javadoc")) put("$optedOut/$v/$optedOut-$v$suffix.${if (suffix.isEmpty()) "module" else "jar"}")
        put("$optedOut-jvm/$v/$optedOut-jvm-$v.jar")
        put("$optedOut-android/$v/$optedOut-android-$v.aar")
        put("$optedOut-iosarm64/$v/$optedOut-iosarm64-$v.klib")
        put("$optedOut-iossimulatorarm64/$v/$optedOut-iossimulatorarm64-$v.klib")
        assertEquals(0, run().first, run().second)
        put("$optedOut-wasm-js/$v/$optedOut-wasm-js-$v.klib")
        val (code, out) = run()
        assertNotEquals(0, code, out)
        assertTrue("opted out of wasmJs but publishes" in out, out)
    }

    @Test
    fun `a plugin marker without a gradle plugin's fields fails`() {
        val marker = complete().getValue("marker")
        File(g, marker).writeText("<project><name>n</name></project>")
        val (code, out) = run()
        assertNotEquals(0, code, out)
        assertTrue("lacks <scm>" in out, out)
    }

    @Test
    fun `a gradle plugin and the lint rules are not held to KMP targets and a catalog is not held to jars`() {
        complete()
        val (_, out) = run()
        assertTrue("stapel-demo-gradle-plugin-jvm" !in out && "stapel-catalog-jvm" !in out && "stapel-catalog-$version-sources" !in out, out)
        assertTrue("stapel-lint-rules-jvm" !in out && "stapel-lint-rules-wasm-js" !in out, out)
    }
}
