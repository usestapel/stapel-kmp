package stapel.session

import kotlinx.coroutines.test.runTest
import stapel.runtime.defaultDispatchers
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DirectoryStoreTest {
    private val dir = Files.createTempDirectory("stapel-marks").resolve("new")

    @Test
    fun aMarkOutlivesTheStoreThatWroteItAndIsDeletedWhole() = runTest {
        fun store() = DirectoryStore(dir, defaultDispatchers())
        assertNull(store().read("signed-out"))
        store().write("signed-out", null)
        store().write("signed-out", "1\na:b")
        store().write("signed-out", "1\nc:d")
        assertEquals("1\nc:d", store().read("signed-out"))
        assertEquals(1L, Files.list(dir).use { it.count() }, "no temporary file stays")
        store().write("signed-out", null)
        assertNull(store().read("signed-out"))
    }

    @Test
    fun aMarkThatCannotBeWrittenOrReadIsAnError() = runTest {
        val blocked = Files.createTempFile("stapel-marks", "").resolve("inside")
        assertFailsWith<java.io.IOException> { DirectoryStore(blocked, defaultDispatchers()).write("signed-out", "1\na:b") }
        Files.createDirectories(dir.resolve("signed-out"))
        assertFailsWith<java.io.IOException> { DirectoryStore(dir, defaultDispatchers()).read("signed-out") }
    }
}
