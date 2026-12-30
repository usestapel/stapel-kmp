package stapel.listings.ui.seller

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The seller's side is built on the listings library, and the library knows nothing of it: an app without it carries none of it. */
class OneWayDependencyTest {
    private val roots = listOf(File("src/commonMain/kotlin"), File("../domain/src/commonMain/kotlin"))
    private val files = roots.flatMap { root -> root.walk().filter { it.extension == "kt" } }
    private val sellers = files.filter { "seller" in it.invariantSeparatorsPath.split('/') }.toSet()

    private fun mentions(among: Collection<File>, what: Regex): List<String> = among.flatMap { file ->
        file.readLines().withIndex().filter { (_, line) -> what in line }.map { (at, line) -> "$file:${at + 1}: ${line.trim()}" }
    }

    @Test
    fun theLibraryNamesNothingOfTheSellersSide() {
        assertTrue(sellers.size > 10 && files.size > sellers.size + 10, "${sellers.size} of ${files.size}: looked in the wrong place")
        assertEquals(emptyList(), mentions(files - sellers, Regex("""stapel\.listings\.(\w+\.)*seller\b""")))
    }

    @Test
    fun theSellersSideTakesNothingInternalOfTheLibrary() {
        assertEquals(emptyList(), mentions(sellers, Regex("""stapel\.listings\.(ui\.)?internal\b""")))
    }
}
