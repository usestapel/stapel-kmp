package stapel.image.edit

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The vector files a web port reads and the constants the Kotlin tests run must be the same text. */
class VectorFilesTest {
    @Test
    fun everyVectorFileEqualsItsConstant() {
        val dir = File("src/commonTest/resources/image-edit")
        assertTrue(dir.isDirectory, "run from the module directory: ${dir.absolutePath}")
        val files = dir.listFiles().orEmpty().filter { it.extension == "json" }.map { it.name }.toSet()
        assertEquals(EditVectors.ALL.keys, files, "every vector file has a constant and every constant a file")
        for ((name, text) in EditVectors.ALL) {
            assertEquals(File(dir, name).readText(), text, "EditVectors constant of $name differs from the file: paste the file into EditVectors.kt")
        }
    }
}
