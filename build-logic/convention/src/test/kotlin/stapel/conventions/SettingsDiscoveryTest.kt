package stapel.conventions

import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Module discovery in `settings.gradle.kts` lists directories only through calls the script makes itself.
 * The configuration cache records the file-system reads of the script's own code and none made inside a
 * library: with `walkTopDown()` a module added under `tools/` (a new Gradle plugin) reused the cached
 * configuration, and the staging publish shipped a catalog without that plugin's alias.
 */
class SettingsDiscoveryTest {
    private val settings = File(System.getProperty("stapel.repoRoot"), "settings.gradle.kts").readText()

    @Test
    fun `the settings discover modules without a library directory walker`() {
        assertEquals(emptyList(), untrackedListings(settings))
        assertTrue("listFiles()" in settings, "discovery must list directories itself")
    }

    @Test
    fun `the walker the discovery replaced is caught`() {
        val replaced = """
            fun includeTree(root: File, prefix: String) {
                root.walkTopDown()
                    .onEnter { it == root || it.name !in skipNames }
                    .filter { it != root && isProjectDir(it) }
                    .forEach { includeAt(":${'$'}prefix", it) }
            }
        """.trimIndent()
        assertEquals(listOf("walkTopDown("), untrackedListings(replaced))
        assertEquals(listOf("Files.walk(", "walkBottomUp("), untrackedListings("Files.walk(p); d.walkBottomUp()"))
    }

    @Test
    fun `comments naming the walker are not findings`() {
        assertEquals(emptyList(), untrackedListings("// never through `walkTopDown`\n * a walker (`walkTopDown`)"))
    }

    private fun untrackedListings(script: String): List<String> {
        val code = script.lines().filterNot { it.trimStart().let { l -> l.startsWith("//") || l.startsWith("*") } }
            .joinToString("\n")
        return UNTRACKED.filter { it in code }
    }

    private companion object {
        /** Library calls that list directories where the configuration cache cannot see them. */
        val UNTRACKED = listOf("Files.walk(", "Files.list(", "Files.newDirectoryStream(", "walkBottomUp(", "walkTopDown(", ".walk()")
    }
}
