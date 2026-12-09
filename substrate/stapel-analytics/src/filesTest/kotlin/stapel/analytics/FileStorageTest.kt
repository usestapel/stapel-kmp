package stapel.analytics

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class FileStorageTest {
    @Test
    fun fileStorageRoundTripsReplacesAndDeletes() = runTest {
        // A directory of its own: the jvm, Android host and iOS test tasks run this at the same time on one machine.
        val dir = Path(SystemTemporaryDirectory, "stapel-analytics-test-${kotlin.random.Random.nextLong().toULong()}")
        val storage = FileAnalyticsStorage(dir.toString(), StandardTestDispatcher(testScheduler))
        assertNull(storage.read("queue"))
        storage.write("queue", "{\"v\":1}")
        storage.write("queue", "{\"v\":2}")
        assertEquals("{\"v\":2}", FileAnalyticsStorage(dir.toString(), StandardTestDispatcher(testScheduler)).read("queue"))
        assertFalse(SystemFileSystem.exists(Path(dir, "queue.tmp")), "the temporary file is moved into place")
        storage.write("queue", null)
        assertNull(storage.read("queue"))
        SystemFileSystem.list(dir).forEach { SystemFileSystem.delete(it) }
        SystemFileSystem.delete(dir)
    }
}
