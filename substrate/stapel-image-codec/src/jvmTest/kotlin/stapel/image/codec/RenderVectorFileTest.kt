package stapel.image.codec

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The render vectors the codec runs are stapel-image's file, verbatim. */
class RenderVectorFileTest {
    @Test
    fun theConstantIsTheFile() {
        val file = File("../stapel-image/src/commonTest/resources/image-edit/render.json")
        assertEquals(file.readText(), RenderVectors.RENDER, "RenderVectors.RENDER differs from ${file.path}: paste the file into RenderVectors.kt")
    }
}
